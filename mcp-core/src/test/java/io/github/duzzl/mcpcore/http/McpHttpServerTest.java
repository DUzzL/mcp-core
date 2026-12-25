package io.github.duzzl.mcpcore.http;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.duzzl.mcpcore.CoreTools;
import io.github.duzzl.mcpcore.McpDispatcher;
import io.github.duzzl.mcpcore.McpRegistry;
import io.github.duzzl.mcpcore.jobs.JobManager;
import io.github.duzzl.mcpcore.tools.Schema;
import io.github.duzzl.mcpcore.tools.Tool;
import io.github.duzzl.mcpcore.tools.ToolResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.BindException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end tests against a real server bound to 127.0.0.1 on a free port.
 */
class McpHttpServerTest {
	private static final String MODERN = "2026-07-28";

	private JobManager jobs;
	private McpHttpServer server;
	private int port;
	private final HttpClient client = HttpClient.newBuilder()
			.version(HttpClient.Version.HTTP_1_1)
			.connectTimeout(Duration.ofSeconds(5))
			.build();

	@BeforeEach
	void start() throws IOException {
		start(4096, true, false);
	}

	private void start(int maxRequestBytes, boolean fullProfile, boolean structuredContent) throws IOException {
		McpRegistry registry = new McpRegistry();
		jobs = new JobManager("Test MCP", 8, 50);
		CoreTools.register(registry, jobs, new CoreTools.Texts("testmcp", "Test server info.", " (tests)", ""), () -> {
			JsonObject info = new JsonObject();
			info.addProperty("endpoint", server.endpointUrl());
			return info;
		}, fullProfile);
		server = new McpHttpServer(
				new McpHttpServer.Options("Test MCP", 0, List.of("http://localhost:6274"), maxRequestBytes, "testmcp.json", "Send it in batches."),
				new McpDispatcher(registry, new McpDispatcher.ServerInfo("test-mcp", "Test MCP", "0.1.0-test", "test"), structuredContent));
		server.start();
		port = server.port();
	}

	@AfterEach
	void stop() {
		server.stop();
		jobs.close();
	}

	private HttpResponse<String> post(String body, String... headers) throws Exception {
		HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
				.timeout(Duration.ofSeconds(10))
				.header("Content-Type", "application/json")
				.header("Accept", "application/json, text/event-stream")
				.POST(HttpRequest.BodyPublishers.ofString(body));
		for (int i = 0; i < headers.length; i += 2) {
			builder.header(headers[i], headers[i + 1]);
		}
		return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
	}

	private static JsonObject json(HttpResponse<String> response) {
		return JsonParser.parseString(response.body()).getAsJsonObject();
	}

	/** The JSON a tool returned: the text block of its result (structuredContent is off by default). */
	private static JsonObject payload(HttpResponse<String> response) {
		JsonObject result = json(response).getAsJsonObject("result");
		assertFalse(result.has("structuredContent"), "results are sent once, as text");
		return JsonParser.parseString(result.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString()).getAsJsonObject();
	}

	private static void assertNoSessionOrCorsHeaders(HttpResponse<String> response) {
		assertTrue(response.headers().firstValue("Mcp-Session-Id").isEmpty());
		assertTrue(response.headers().map().keySet().stream().noneMatch(h -> h.toLowerCase().startsWith("access-control-")),
				() -> response.headers().map().toString());
	}

	/** Sends raw bytes so Host and framing can be forged; returns the status code. */
	private int raw(String head, byte[] body) throws IOException {
		try (Socket socket = new Socket(InetAddress.getByName("127.0.0.1"), port)) {
			socket.setSoTimeout(10_000);
			OutputStream out = socket.getOutputStream();
			out.write(head.getBytes(StandardCharsets.ISO_8859_1));
			if (body != null) {
				out.write(body);
			}
			out.flush();
			InputStream in = socket.getInputStream();
			StringBuilder statusLine = new StringBuilder();
			int c;
			while ((c = in.read()) != -1 && c != '\n') {
				statusLine.append((char) c);
			}
			String[] parts = statusLine.toString().split(" ");
			return Integer.parseInt(parts[1]);
		}
	}

	@Test
	void legacyClientFlow() throws Exception {
		HttpResponse<String> init = post("""
				{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},
				 "clientInfo":{"name":"test","version":"1"}}}""");
		assertEquals(200, init.statusCode());
		assertEquals("application/json", init.headers().firstValue("Content-Type").orElse(""));
		assertNoSessionOrCorsHeaders(init);
		assertEquals("2025-06-18", json(init).getAsJsonObject("result").get("protocolVersion").getAsString());

		HttpResponse<String> initialized = post("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}",
				"MCP-Protocol-Version", "2025-06-18");
		assertEquals(202, initialized.statusCode());
		assertEquals("", initialized.body());

		HttpResponse<String> tools = post("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}", "MCP-Protocol-Version", "2025-06-18");
		String names = json(tools).getAsJsonObject("result").getAsJsonArray("tools").toString();
		for (String tool : List.of("server_info", "list_jobs", "job_status", "cancel_job", "test_job")) {
			assertTrue(names.contains("\"" + tool + "\""), tool);
		}

		HttpResponse<String> info = post("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"server_info\"}}",
				"MCP-Protocol-Version", "2025-06-18");
		JsonObject structured = payload(info);
		assertEquals("http://127.0.0.1:" + port + "/mcp", structured.get("endpoint").getAsString());

		HttpResponse<String> started = post("{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\",\"params\":{\"name\":\"test_job\",\"arguments\":{\"seconds\":0.2}}}",
				"MCP-Protocol-Version", "2025-06-18");
		JsonObject start = payload(started);
		String jobId = start.get("job_id").getAsString();
		assertFalse(start.has("created_at"));
		assertFalse(start.has("note"));

		// One call that waits replaces a polling loop.
		HttpResponse<String> status = post("{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"tools/call\",\"params\":{\"name\":\"job_status\",\"arguments\":{\"job_id\":\"" + jobId + "\",\"wait_seconds\":10}}}",
				"MCP-Protocol-Version", "2025-06-18");
		assertEquals("succeeded", payload(status).get("state").getAsString());

		HttpResponse<String> waited = post("{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"tools/call\",\"params\":{\"name\":\"test_job\",\"arguments\":{\"seconds\":0.1,\"wait_seconds\":10}}}",
				"MCP-Protocol-Version", "2025-06-18");
		assertEquals("succeeded", payload(waited).get("state").getAsString());
	}

	@Test
	void standardProfileHidesDiagnosticTools() throws Exception {
		stop();
		start(4096, false, false);
		HttpResponse<String> tools = post("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}", "MCP-Protocol-Version", "2025-06-18");
		String names = json(tools).getAsJsonObject("result").getAsJsonArray("tools").toString();
		assertTrue(names.contains("\"job_status\""));
		assertFalse(names.contains("\"test_job\""));
	}

	@Test
	void structuredContentIsDecidedPerServer() throws Exception {
		McpHttpServer plain = server;
		JobManager plainJobs = jobs;
		int plainPort = port;
		try {
			start(4096, true, true);
			String call = "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"server_info\"}}";
			JsonObject result = json(post(call)).getAsJsonObject("result");
			assertEquals("http://127.0.0.1:" + port + "/mcp", result.getAsJsonObject("structuredContent").get("endpoint").getAsString());
			port = plainPort;
			payload(post(call));
		} finally {
			plain.stop();
			plainJobs.close();
		}
	}

	@Test
	void modernClientFlowWithLowercaseHeaders() throws Exception {
		String meta = "\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"" + MODERN + "\",\"io.modelcontextprotocol/clientCapabilities\":{}}";
		HttpResponse<String> discover = post("{\"jsonrpc\":\"2.0\",\"id\":\"d\",\"method\":\"server/discover\",\"params\":{" + meta + "}}",
				"mcp-protocol-version", MODERN, "mcp-method", "server/discover");
		assertEquals(200, discover.statusCode());
		assertNoSessionOrCorsHeaders(discover);
		assertEquals("complete", json(discover).getAsJsonObject("result").get("resultType").getAsString());

		HttpResponse<String> call = post("{\"jsonrpc\":\"2.0\",\"id\":\"c\",\"method\":\"tools/call\",\"params\":{\"name\":\"list_jobs\"," + meta + "}}",
				"mcp-protocol-version", MODERN, "mcp-method", "tools/call", "mcp-name", "list_jobs");
		assertEquals(200, call.statusCode());

		HttpResponse<String> mismatch = post("{\"jsonrpc\":\"2.0\",\"id\":\"m\",\"method\":\"tools/call\",\"params\":{\"name\":\"list_jobs\"," + meta + "}}",
				"mcp-protocol-version", MODERN, "mcp-method", "tools/call", "mcp-name", "cancel_job");
		assertEquals(400, mismatch.statusCode());
		assertEquals(-32020, json(mismatch).getAsJsonObject("error").get("code").getAsInt());

		HttpResponse<String> unknown = post("{\"jsonrpc\":\"2.0\",\"id\":\"u\",\"method\":\"nope\",\"params\":{" + meta + "}}",
				"mcp-protocol-version", MODERN, "mcp-method", "nope");
		assertEquals(404, unknown.statusCode());
		assertEquals(-32601, json(unknown).getAsJsonObject("error").get("code").getAsInt());
	}

	@Test
	void largeBodiesAreReadCompletelyAsTheBufferGrows() throws Exception {
		// The Content-Length body buffer starts small and grows as bytes arrive
		stop();
		start(1 << 20, true, false);
		String pad = "x".repeat(200_000);
		HttpResponse<String> response = post("{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/list\",\"params\":{\"_meta\":{\"pad\":\""
				+ pad + "\"}}}", "MCP-Protocol-Version", "2025-06-18");
		assertEquals(200, response.statusCode(), response::body);
		assertEquals(7, json(response).get("id").getAsInt());
		assertTrue(json(response).getAsJsonObject("result").getAsJsonArray("tools").size() > 0);
	}

	@Test
	void browserOriginsAreRejected() throws Exception {
		String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}";
		HttpResponse<String> evil = post(body, "Origin", "https://evil.example");
		assertEquals(403, evil.statusCode());
		assertFalse(json(evil).has("id"));
		assertNoSessionOrCorsHeaders(evil);
		assertEquals(200, post(body, "Origin", "http://localhost:6274").statusCode());
	}

	@Test
	void corsPreflightsAreRefusedEvenForAllowedOrigins() throws Exception {
		// allowedOrigins is for non-browser clients that send an Origin header; browser pages are not supported
		HttpRequest preflight = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
				.timeout(Duration.ofSeconds(10))
				.header("Origin", "http://localhost:6274")
				.header("Access-Control-Request-Method", "POST")
				.header("Access-Control-Request-Headers", "content-type")
				.method("OPTIONS", HttpRequest.BodyPublishers.noBody())
				.build();
		HttpResponse<String> response = client.send(preflight, HttpResponse.BodyHandlers.ofString());
		assertEquals(405, response.statusCode());
		assertNoSessionOrCorsHeaders(response);
		HttpResponse<String> allowed = post("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}", "Origin", "http://localhost:6274");
		assertEquals(200, allowed.statusCode());
		assertNoSessionOrCorsHeaders(allowed);
	}

	@Test
	void forgedHostHeadersAreRejected() throws Exception {
		byte[] body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}".getBytes(StandardCharsets.UTF_8);
		String common = "Content-Type: application/json\r\nContent-Length: " + body.length + "\r\nConnection: close\r\n\r\n";
		assertEquals(200, raw("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\n" + common, body));
		assertEquals(403, raw("POST /mcp HTTP/1.1\r\nHost: attacker.example:" + port + "\r\n" + common, body), "DNS rebinding");
		assertEquals(403, raw("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:1\r\n" + common, body), "wrong port");
		assertEquals(403, raw("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\nHost: evil\r\n" + common, body), "duplicate host");
		assertEquals(403, raw("POST /mcp HTTP/1.0\r\n" + common, body), "missing host");
	}

	@Test
	void methodsPathsAndContentTypes() throws Exception {
		HttpResponse<String> get = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp")).GET().build(),
				HttpResponse.BodyHandlers.ofString());
		assertEquals(405, get.statusCode());
		assertEquals("POST", get.headers().firstValue("Allow").orElse(""));

		HttpResponse<String> delete = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp")).DELETE().build(),
				HttpResponse.BodyHandlers.ofString());
		assertEquals(405, delete.statusCode());

		HttpResponse<String> otherPath = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/sse"))
				.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
		assertEquals(404, otherPath.statusCode());

		HttpResponse<String> text = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
				.header("Content-Type", "text/plain").POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
		assertEquals(415, text.statusCode());
	}

	@Test
	void oversizedAndMalformedBodies() throws Exception {
		String big = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"x\",\"params\":{\"pad\":\"" + "a".repeat(5000) + "\"}}";
		assertEquals(413, post(big).statusCode(), "declared Content-Length over limit");

		byte[] chunk = "a".repeat(5000).getBytes(StandardCharsets.US_ASCII);
		String chunkedHead = "POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\nContent-Type: application/json\r\n"
				+ "Transfer-Encoding: chunked\r\nConnection: close\r\n\r\n" + Integer.toHexString(chunk.length) + "\r\n";
		byte[] tail = "\r\n0\r\n\r\n".getBytes(StandardCharsets.US_ASCII);
		byte[] bodyBytes = new byte[chunk.length + tail.length];
		System.arraycopy(chunk, 0, bodyBytes, 0, chunk.length);
		System.arraycopy(tail, 0, bodyBytes, chunk.length, tail.length);
		assertEquals(413, raw(chunkedHead, bodyBytes), "chunked body without Content-Length over limit");

		HttpResponse<String> malformed = post("{\"jsonrpc\":\"2.0\",\"id\":1,");
		assertEquals(400, malformed.statusCode());
		assertEquals(-32700, json(malformed).getAsJsonObject("error").get("code").getAsInt());

		HttpResponse<String> batch = post("[{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}]");
		assertEquals(400, batch.statusCode());
		assertEquals(-32600, json(batch).getAsJsonObject("error").get("code").getAsInt());

		HttpResponse<String> deep = post("[".repeat(2000) + "]".repeat(2000));
		assertEquals(400, deep.statusCode());

		byte[] invalidUtf8 = {'{', '"', (byte) 0xC3, (byte) 0x28, '"', '}'};
		String head = "POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\nContent-Type: application/json\r\nContent-Length: "
				+ invalidUtf8.length + "\r\nConnection: close\r\n\r\n";
		assertEquals(400, raw(head, invalidUtf8));
	}

	@Test
	void largeOversizedBodiesGetAReadable413InsteadOfAReset() throws Exception {
		// The answer is sent before the body is read; the server must take the rest of the body so the client can
		// finish writing and read the answer (several MB do not fit into the socket buffers).
		String big = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"pad\":\"" + "a".repeat(6_000_000) + "\"}}";
		for (int attempt = 0; attempt < 3; attempt++) {
			HttpResponse<String> response = post(big);
			assertEquals(413, response.statusCode());
			String message = json(response).getAsJsonObject("error").get("message").getAsString();
			assertTrue(message.contains("maxRequestBytes") && message.contains("4096"), message);
			assertTrue(message.contains("config/testmcp.json") && message.endsWith("Send it in batches."), message);
			assertTrue(message.contains("the request has " + big.length() + " bytes"), message);
		}

		byte[] chunk = "a".repeat(6_000_000).getBytes(StandardCharsets.US_ASCII);
		String chunkedHead = "POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\nContent-Type: application/json\r\n"
				+ "Transfer-Encoding: chunked\r\nConnection: close\r\n\r\n" + Integer.toHexString(chunk.length) + "\r\n";
		byte[] tail = "\r\n0\r\n\r\n".getBytes(StandardCharsets.US_ASCII);
		byte[] bodyBytes = new byte[chunk.length + tail.length];
		System.arraycopy(chunk, 0, bodyBytes, 0, chunk.length);
		System.arraycopy(tail, 0, bodyBytes, chunk.length, tail.length);
		assertEquals(413, raw(chunkedHead, bodyBytes), "large chunked body over limit");

		// The server still works afterwards.
		assertEquals(200, post("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}").statusCode());
	}

	@Test
	void serverIsBoundToLoopbackOnly() {
		assertTrue(server.endpointUrl().startsWith("http://127.0.0.1:"));
	}

	@Test
	void largeRequestsAreLimitedTogetherWhileSmallOnesStillPass() throws Exception {
		stop();
		int max = 16 << 20;
		CountDownLatch entered = new CountDownLatch(2);
		CountDownLatch release = new CountDownLatch(1);
		McpRegistry registry = new McpRegistry();
		registry.tool(new Tool("block", "Block", "Blocks until released.", Schema.object().build(), true, args -> {
			entered.countDown();
			try {
				release.await();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			return ToolResult.json(new JsonObject());
		}));
		McpHttpServer limited = new McpHttpServer(
				new McpHttpServer.Options("Test MCP", 0, List.of(), max, "testmcp.json", ""),
				new McpDispatcher(registry, new McpDispatcher.ServerInfo("test-mcp", "Test MCP", "0.1.0-test", "test")),
				Duration.ofSeconds(5), Duration.ofSeconds(2), 16);
		limited.start();
		try {
			port = limited.port();
			String call = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"block\",\"arguments\":{}}}";
			String large = call + " ".repeat(max - call.length());
			List<CompletableFuture<Integer>> running = new ArrayList<>();
			for (int i = 0; i < 2; i++) {
				running.add(CompletableFuture.supplyAsync(() -> {
					try {
						return post(large).statusCode();
					} catch (Exception e) {
						throw new CompletionException(e);
					}
				}));
			}
			assertTrue(entered.await(10, TimeUnit.SECONDS));
			String list = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}";
			assertEquals(200, post(list).statusCode(), "small requests do not wait");
			assertEquals(503, post(list + " ".repeat(200_000)).statusCode(), "no memory left for another large request");
			release.countDown();
			for (CompletableFuture<Integer> response : running) {
				assertEquals(200, response.get(10, TimeUnit.SECONDS));
			}
			assertEquals(200, post(list + " ".repeat(200_000)).statusCode(), "the memory is given back");
		} finally {
			release.countDown();
			limited.stop();
		}
	}

	@Test
	void aRefusedRequestDoesNotHoldItsConnectionForLong() throws Exception {
		try (Socket socket = new Socket(InetAddress.getByName("127.0.0.1"), port)) {
			socket.setSoTimeout(10_000);
			socket.getOutputStream().write(("POST /mcp HTTP/1.1\r\nHost: evil.example\r\nContent-Type: application/json\r\n"
					+ "Content-Length: 4000\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
			assertTrue(new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8).startsWith("HTTP/1.1 403"));
			// The answer is complete, the body never comes: the server gives up after about a second.
			long start = System.nanoTime();
			boolean closed = false;
			while (!closed && System.nanoTime() - start < 5_000_000_000L) {
				try {
					socket.getOutputStream().write(' ');
					Thread.sleep(100);
				} catch (SocketException e) {
					closed = true;
				}
			}
			assertTrue(closed, "connection still open after 5 seconds");
		}
	}

	@Test
	void aPortInUseLeavesNoOpenSocketBehind() throws Exception {
		ServerSocket socket = new ServerSocket();
		McpHttpServer second = new McpHttpServer(
				new McpHttpServer.Options("Test MCP", port, List.of(), 4096, "testmcp.json", ""),
				new McpDispatcher(new McpRegistry(), new McpDispatcher.ServerInfo("test-mcp", "Test MCP", "0.1.0-test", "test")),
				Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(5), 8, () -> socket);
		assertThrows(BindException.class, second::start);
		assertTrue(socket.isClosed());
	}

	@Test
	void aFailedAcceptDoesNotEndTheServer() throws Exception {
		stop();
		AtomicInteger failures = new AtomicInteger(3);
		McpHttpServer flaky = new McpHttpServer(
				new McpHttpServer.Options("Test MCP", 0, List.of(), 4096, "testmcp.json", ""),
				new McpDispatcher(new McpRegistry(), new McpDispatcher.ServerInfo("test-mcp", "Test MCP", "0.1.0-test", "test")),
				Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(5), 8,
				() -> new ServerSocket() {
					@Override
					public Socket accept() throws IOException {
						if (failures.getAndDecrement() > 0) {
							throw new SocketException("Too many open files");
						}
						return super.accept();
					}
				});
		flaky.start();
		try {
			port = flaky.port();
			assertEquals(200, post("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}").statusCode());
			assertTrue(failures.get() < 0, "all simulated failures happened before the request was accepted");
		} finally {
			long start = System.nanoTime();
			flaky.stop();
			assertTrue(System.nanoTime() - start < 1_000_000_000L, "stopping must not wait for a retry pause");
		}
	}
}
