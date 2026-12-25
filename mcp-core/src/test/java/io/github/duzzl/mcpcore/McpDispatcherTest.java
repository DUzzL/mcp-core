package io.github.duzzl.mcpcore;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.duzzl.mcpcore.jobs.Job;
import io.github.duzzl.mcpcore.jobs.JobManager;
import io.github.duzzl.mcpcore.tools.Schema;
import io.github.duzzl.mcpcore.tools.SchemaValidator;
import io.github.duzzl.mcpcore.tools.Tool;
import io.github.duzzl.mcpcore.tools.ToolException;
import io.github.duzzl.mcpcore.tools.ToolResult;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McpDispatcherTest {
	private static final String MODERN = "2026-07-28";

	private final McpRegistry registry = new McpRegistry()
			.tool(new Tool("echo", "Echo", "Echoes text.",
					Schema.object().property("text", Schema.string().maxLength(10)).property("opt", Schema.integer()).required("text").build(), true,
					args -> ToolResult.text(args.get("text").getAsString() + (args.has("opt") ? ":" + args.get("opt").getAsInt() : ""))))
			.tool(new Tool("fails", "Fails", "Always fails.", Schema.object().build(), true,
					args -> {
						throw new ToolException("Nope, try again with X");
					}))
			.tool(new Tool("crashes", "Crashes", "Throws.", Schema.object().build(), true,
					args -> {
						throw new IllegalStateException("boom");
					}))
			.tool(new Tool("unicode_target", "Unicode", "Target for a base64-encoded Mcp-Name header.", Schema.object().build(), true,
					args -> ToolResult.text("ok")))
			.resource(new Resource("testmcp://test", "test", "Test", "Test resource", "text/plain", () -> "hello"))
			.prompt(new Prompt("greet", "Greet", "Greets someone.", List.of(new Prompt.Argument("who", "Name", true)),
					args -> "Hello " + args.get("who")))
			.prompt(new Prompt("broken", "Broken", "Throws.", List.of(), args -> {
				throw new IllegalStateException("prompt bug");
			}));
	private final McpDispatcher dispatcher = new McpDispatcher(registry,
			new McpDispatcher.ServerInfo("test-mcp", "Test MCP", "0.1.0-test", "instructions"));

	/** Case-insensitive header map like HTTP. */
	private static McpDispatcher.Headers headers(String... pairs) {
		Map<String, String> map = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
		for (int i = 0; i < pairs.length; i += 2) {
			map.put(pairs[i], pairs[i + 1]);
		}
		return name -> map.get(name.toLowerCase(Locale.ROOT));
	}

	private static String request(String method, String paramsJson) {
		return "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"" + method + "\",\"params\":" + paramsJson + "}";
	}

	private static String modernParams(String extraFields) {
		String meta = "\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"" + MODERN + "\","
				+ "\"io.modelcontextprotocol/clientCapabilities\":{},"
				+ "\"io.modelcontextprotocol/clientInfo\":{\"name\":\"test\",\"version\":\"1\"}}";
		return "{" + meta + (extraFields.isEmpty() ? "" : "," + extraFields) + "}";
	}

	private McpDispatcher.Response modern(String method, String extraFields, String name) {
		McpDispatcher.Headers h = name == null
				? headers("mcp-protocol-version", MODERN, "mcp-method", method)
				: headers("mcp-protocol-version", MODERN, "mcp-method", method, "mcp-name", name);
		return dispatcher.handle(h, request(method, modernParams(extraFields)));
	}

	private McpDispatcher.Response legacy(String method, String paramsJson) {
		return dispatcher.handle(headers("MCP-Protocol-Version", "2025-06-18"), request(method, paramsJson));
	}

	private static JsonObject result(McpDispatcher.Response response) {
		return response.body().getAsJsonObject("result");
	}

	private static int errorCode(McpDispatcher.Response response) {
		return response.body().getAsJsonObject("error").get("code").getAsInt();
	}

	// ---- legacy era ----

	@Test
	void legacyInitializeNegotiatesVersion() {
		McpDispatcher.Response response = dispatcher.handle(headers(),
				request("initialize", "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},\"clientInfo\":{\"name\":\"c\",\"version\":\"1\"}}"));
		assertEquals(200, response.status());
		JsonObject result = result(response);
		assertEquals("2025-06-18", result.get("protocolVersion").getAsString());
		assertEquals("test-mcp", result.getAsJsonObject("serverInfo").get("name").getAsString());
		assertTrue(result.getAsJsonObject("capabilities").has("tools"));
		assertFalse(result.has("resultType"), "legacy results are not decorated");

		McpDispatcher.Response unknown = dispatcher.handle(headers(), request("initialize", "{\"protocolVersion\":\"2024-01-01\"}"));
		assertEquals("2025-11-25", result(unknown).get("protocolVersion").getAsString());

		McpDispatcher.Response modernAsked = dispatcher.handle(headers(), request("initialize", "{\"protocolVersion\":\"2026-07-28\"}"));
		assertEquals("2025-11-25", result(modernAsked).get("protocolVersion").getAsString(), "initialize is legacy-only");
	}

	@Test
	void notificationsGet202WithoutBody() {
		McpDispatcher.Response response = dispatcher.handle(headers(), "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
		assertEquals(202, response.status());
		assertNull(response.body());
	}

	@Test
	void legacyRequestsWorkWithAndWithoutVersionHeader() {
		assertEquals(4, result(legacy("tools/list", "{}")).getAsJsonArray("tools").size());
		McpDispatcher.Response noHeader = dispatcher.handle(headers(), request("tools/list", "{}"));
		assertEquals(200, noHeader.status(), "missing header is treated as 2025-03-26");
		assertTrue(result(legacy("ping", "{}")).isEmpty());
	}

	@Test
	void legacyUnsupportedHeaderVersionIsRejected() {
		McpDispatcher.Response response = dispatcher.handle(headers("MCP-Protocol-Version", "1999-01-01"), request("tools/list", "{}"));
		assertEquals(400, response.status());
		assertEquals(-32022, errorCode(response));
	}

	@Test
	void legacyUnknownMethodIs200WithError() {
		McpDispatcher.Response response = legacy("does/not/exist", "{}");
		assertEquals(200, response.status());
		assertEquals(-32601, errorCode(response));
	}

	@Test
	void legacyResourceNotFoundUsesOldCode() {
		assertEquals(-32002, errorCode(legacy("resources/read", "{\"uri\":\"testmcp://missing\"}")));
	}

	// ---- modern era ----

	@Test
	void modernDiscoverIsDecorated() {
		McpDispatcher.Response response = modern("server/discover", "", null);
		assertEquals(200, response.status());
		JsonObject result = result(response);
		assertEquals("complete", result.get("resultType").getAsString());
		assertTrue(result.getAsJsonArray("supportedVersions").toString().contains(MODERN));
		assertTrue(result.getAsJsonArray("supportedVersions").toString().contains("2025-11-25"));
		assertEquals("test-mcp", result.getAsJsonObject("_meta").getAsJsonObject("io.modelcontextprotocol/serverInfo").get("name").getAsString());
		assertTrue(result.has("ttlMs"));
		assertEquals("private", result.get("cacheScope").getAsString());
	}

	@Test
	void modernToolCallValidatesNameHeader() {
		McpDispatcher.Response ok = modern("tools/call", "\"name\":\"echo\",\"arguments\":{\"text\":\"hi\"}", "echo");
		assertEquals(200, ok.status());
		JsonObject result = result(ok);
		assertEquals("complete", result.get("resultType").getAsString());
		assertFalse(result.get("isError").getAsBoolean());
		assertEquals("hi", result.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString());
		assertFalse(result.has("ttlMs"), "tools/call is not cacheable");

		McpDispatcher.Response mismatch = modern("tools/call", "\"name\":\"echo\",\"arguments\":{\"text\":\"hi\"}", "fails");
		assertEquals(400, mismatch.status());
		assertEquals(-32020, errorCode(mismatch));

		McpDispatcher.Response missing = modern("tools/call", "\"name\":\"echo\",\"arguments\":{\"text\":\"hi\"}", null);
		assertEquals(400, missing.status());
		assertEquals(-32020, errorCode(missing));
	}

	@Test
	void modernBase64NameHeaderIsDecoded() {
		String encoded = "=?base64?" + Base64.getEncoder().encodeToString("unicode_target".getBytes(StandardCharsets.UTF_8)) + "?=";
		assertEquals(200, modern("tools/call", "\"name\":\"unicode_target\"", encoded).status());
		assertEquals("Hello, 世界", McpDispatcher.decodeHeaderValue("=?base64?SGVsbG8sIOS4lueVjA==?="));
		assertNull(McpDispatcher.decodeHeaderValue("=?base64?***?="));
	}

	@Test
	void modernHeaderMismatches() {
		String body = request("tools/list", modernParams(""));
		McpDispatcher.Response wrongMethod = dispatcher.handle(headers("MCP-Protocol-Version", MODERN, "Mcp-Method", "prompts/list"), body);
		assertEquals(400, wrongMethod.status());
		assertEquals(-32020, errorCode(wrongMethod));

		McpDispatcher.Response noVersionHeader = dispatcher.handle(headers("Mcp-Method", "tools/list"), body);
		assertEquals(400, noVersionHeader.status());
		assertEquals(-32020, errorCode(noVersionHeader));

		McpDispatcher.Response headerWithoutMeta = dispatcher.handle(headers("MCP-Protocol-Version", MODERN, "Mcp-Method", "tools/list"),
				request("tools/list", "{}"));
		assertEquals(400, headerWithoutMeta.status());
		assertEquals(-32020, errorCode(headerWithoutMeta));
	}

	@Test
	void modernMissingCapabilitiesIsInvalidParams() {
		String body = request("tools/list", "{\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"" + MODERN + "\"}}");
		McpDispatcher.Response response = dispatcher.handle(headers("MCP-Protocol-Version", MODERN, "Mcp-Method", "tools/list"), body);
		assertEquals(400, response.status());
		assertEquals(-32602, errorCode(response));
	}

	@Test
	void modernUnsupportedVersionListsModernVersions() {
		String body = request("tools/list", "{\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"2030-01-01\","
				+ "\"io.modelcontextprotocol/clientCapabilities\":{}}}");
		McpDispatcher.Response response = dispatcher.handle(headers("MCP-Protocol-Version", "2030-01-01", "Mcp-Method", "tools/list"), body);
		assertEquals(400, response.status());
		assertEquals(-32022, errorCode(response));
		JsonObject data = response.body().getAsJsonObject("error").getAsJsonObject("data");
		assertEquals("[\"" + MODERN + "\"]", data.getAsJsonArray("supported").toString());
		assertEquals("2030-01-01", data.get("requested").getAsString());
	}

	@Test
	void modernUnknownAndLegacyOnlyMethodsAre404() {
		assertEquals(404, modern("nope", "", null).status());
		assertEquals(-32601, errorCode(modern("initialize", "", null)));
		assertEquals(404, modern("ping", "", null).status());
	}

	@Test
	void modernResourcesAndPrompts() {
		JsonObject read = result(modern("resources/read", "\"uri\":\"testmcp://test\"", "testmcp://test"));
		assertEquals("hello", read.getAsJsonArray("contents").get(0).getAsJsonObject().get("text").getAsString());
		assertEquals(0, read.get("ttlMs").getAsLong());

		assertEquals(-32602, errorCode(modern("resources/read", "\"uri\":\"testmcp://missing\"", "testmcp://missing")));

		JsonObject prompt = result(modern("prompts/get", "\"name\":\"greet\",\"arguments\":{\"who\":\"Ada\"}", "greet"));
		assertEquals("Hello Ada", prompt.getAsJsonArray("messages").get(0).getAsJsonObject()
				.getAsJsonObject("content").get("text").getAsString());
		assertEquals(-32602, errorCode(modern("prompts/get", "\"name\":\"greet\"", "greet")), "required argument missing");
	}

	// ---- tool handling (era independent) ----

	@Test
	void invalidArgumentsBecomeToolErrors() {
		JsonObject result = result(legacy("tools/call", "{\"name\":\"echo\",\"arguments\":{\"text\":\"far too long text\",\"x\":1}}"));
		assertTrue(result.get("isError").getAsBoolean());
		String text = result.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString();
		assertTrue(text.contains("arguments.text: must be at most 10 characters"), text);
		assertTrue(text.contains("arguments.x: unknown field"), text);
	}

	@Test
	void toolExceptionsAndCrashesBecomeToolErrors() {
		JsonObject fails = result(legacy("tools/call", "{\"name\":\"fails\"}"));
		assertTrue(fails.get("isError").getAsBoolean());
		assertTrue(fails.toString().contains("Nope, try again with X"));

		JsonObject crashes = result(legacy("tools/call", "{\"name\":\"crashes\"}"));
		assertTrue(crashes.get("isError").getAsBoolean());
		assertTrue(crashes.toString().contains("Internal error in crashes"));
	}

	@Test
	void unknownToolListsAvailableTools() {
		McpDispatcher.Response response = legacy("tools/call", "{\"name\":\"nope\"}");
		assertEquals(-32602, errorCode(response));
		assertTrue(response.body().toString().contains("echo"));
	}

	@Test
	void unexpectedExceptionsBecomeInternalErrorWithId() {
		McpDispatcher.Response response = legacy("prompts/get", "{\"name\":\"broken\"}");
		assertEquals(500, response.status());
		assertEquals(-32603, errorCode(response));
		assertEquals(1, response.body().get("id").getAsInt());
	}

	@Test
	void parseErrorsHaveNoId() {
		McpDispatcher.Response response = dispatcher.handle(headers(), "{not json");
		assertEquals(400, response.status());
		assertEquals(-32700, errorCode(response));
		assertFalse(response.body().has("id"));
	}

	@Test
	void optionalNullPropertiesAreStrippedBeforeValidationAndHandler() {
		JsonObject call = result(legacy("tools/call", "{\"name\":\"echo\",\"arguments\":{\"text\":\"hi\",\"opt\":null}}"));
		assertFalse(call.has("isError") && call.get("isError").getAsBoolean());
		assertEquals("hi", call.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString());
	}

	@Test
	void waitSecondsAbove50IsClampedNotRejected() throws Exception {
		JsonObject schema = Schema.object().property("wait_seconds", JobReply.waitProperty()).build();
		assertTrue(SchemaValidator.validate(schema, JsonParser.parseString("{\"wait_seconds\":120}")).isEmpty());
		assertFalse(SchemaValidator.validate(schema, JsonParser.parseString("{\"wait_seconds\":-1}")).isEmpty());
		assertTrue(JobReply.waitProperty().build().get("description").getAsString().contains("50"));

		try (JobManager jobs = new JobManager("Test MCP", 2, 10)) {
			Job fast = jobs.submit("test", "fast", ctx -> new JsonObject());
			ToolResult clamped = JobReply.of(jobs, fast, JsonParser.parseString("{\"wait_seconds\":120}").getAsJsonObject(), null);
			JsonObject body = JsonParser.parseString(clamped.toJson().getAsJsonArray("content").get(0).getAsJsonObject()
					.get("text").getAsString()).getAsJsonObject();
			assertEquals(50, body.get("wait_clamped_to").getAsInt());

			Job fast2 = jobs.submit("test", "fast2", ctx -> new JsonObject());
			ToolResult normal = JobReply.of(jobs, fast2, JsonParser.parseString("{\"wait_seconds\":30}").getAsJsonObject(), null);
			JsonObject body2 = JsonParser.parseString(normal.toJson().getAsJsonArray("content").get(0).getAsJsonObject()
					.get("text").getAsString()).getAsJsonObject();
			assertFalse(body2.has("wait_clamped_to"));
		}
	}
}
