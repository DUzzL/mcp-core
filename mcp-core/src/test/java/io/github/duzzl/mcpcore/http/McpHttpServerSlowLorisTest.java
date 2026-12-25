package io.github.duzzl.mcpcore.http;

import io.github.duzzl.mcpcore.McpDispatcher;
import io.github.duzzl.mcpcore.McpRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Slow-loris and stalled-header regression tests for McpHttpServer. */
class McpHttpServerSlowLorisTest {
	private McpHttpServer server;
	private int port;
	private final HttpClient client = HttpClient.newBuilder()
			.version(HttpClient.Version.HTTP_1_1)
			.connectTimeout(Duration.ofSeconds(5))
			.build();

	@BeforeEach
	void start() throws IOException {
		McpRegistry registry = new McpRegistry();
		McpDispatcher dispatcher = new McpDispatcher(registry,
				new McpDispatcher.ServerInfo("test-mcp", "Test MCP", "0.1.0-test", "test"));
		server = new McpHttpServer(new McpHttpServer.Options("Test MCP", 0, List.of(), 4096, "testmcp.json", ""), dispatcher,
				Duration.ofMillis(350), Duration.ofMillis(350), 32);
		server.start();
		port = server.port();
	}

	@AfterEach
	void stop() {
		if (server != null) {
			server.stop();
		}
	}

	@Test
	void stalledHeaderConnectionsDoNotBlockNormalRequestsAndTimeOut() throws Exception {
		List<Socket> stalled = new ArrayList<>();
		try {
			for (int i = 0; i < 16; i++) {
				Socket s = new Socket(InetAddress.getByName("127.0.0.1"), port);
				s.setSoTimeout(3000);
				OutputStream out = s.getOutputStream();
				out.write(("POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:" + port).getBytes(StandardCharsets.ISO_8859_1));
				out.flush();
				stalled.add(s);
			}

			// Normal request must succeed immediately even with 16 stalled peers (more than the 8 handler slots).
			long startNs = System.nanoTime();
			HttpResponse<String> response = client.send(
					HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
							.timeout(Duration.ofSeconds(3))
							.header("Content-Type", "application/json")
							.POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"))
							.build(),
					HttpResponse.BodyHandlers.ofString());
			long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
			assertEquals(200, response.statusCode());
			assertTrue(elapsedMs < 1500, "normal request waited " + elapsedMs + " ms");

			// Every stalled connection must be closed by the server after the head deadline.
			for (Socket s : stalled) {
				assertEquals(-1, s.getInputStream().read(), "stalled peer should reach EOF");
			}
		} finally {
			for (Socket s : stalled) {
				try {
					s.close();
				} catch (IOException ignored) {
				}
			}
		}
	}

	@Test
	void trickleSlowLorisHitsMonotonicHeadDeadline() throws Exception {
		try (Socket s = new Socket(InetAddress.getByName("127.0.0.1"), port)) {
			s.setSoTimeout(3000);
			OutputStream out = s.getOutputStream();
			long startNs = System.nanoTime();
			boolean closed = false;
			for (int i = 0; i < 30; i++) {
				try {
					out.write('X');
					out.flush();
				} catch (IOException e) {
					closed = true;
					break;
				}
				Thread.sleep(60);
			}
			if (!closed) {
				closed = s.getInputStream().read() == -1;
			}
			long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
			assertTrue(closed, "trickle slow-loris must be disconnected");
			assertTrue(elapsedMs < 2000, "trickle peer stayed open for " + elapsedMs + " ms");
		}
	}

	@Test
	void rejectsBareCrAndUnterminatedLinesAtEof() throws Exception {
		String[] payloads = {
				"POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\n\r",
				"POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:" + port,
				"POST /mcp HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\nContent-Type: application/json\r\n"
						+ "Transfer-Encoding: chunked\r\n\r\n0\r\n\r"
		};
		for (String payload : payloads) {
			try (Socket s = new Socket(InetAddress.getByName("127.0.0.1"), port)) {
				s.setSoTimeout(3000);
				OutputStream out = s.getOutputStream();
				out.write(payload.getBytes(StandardCharsets.ISO_8859_1));
				out.flush();
				s.shutdownOutput();
				String reply = new String(s.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
				assertTrue(reply.startsWith("HTTP/1.1 400"), "expected 400 for truncated line, got: " + reply);
			}
		}
	}

	@Test
	void writeWatchdogTracksNoLeakedDeadlinesAfterRequestsAndStop() throws Exception {
		HttpResponse<String> response = client.send(
				HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
						.timeout(Duration.ofSeconds(3))
						.header("Content-Type", "application/json")
						.POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"))
						.build(),
				HttpResponse.BodyHandlers.ofString());
		assertEquals(200, response.statusCode());
		assertEquals(0, server.activeWriteDeadlines());
		server.stop();
		assertEquals(0, server.activeWriteDeadlines());
	}
}
