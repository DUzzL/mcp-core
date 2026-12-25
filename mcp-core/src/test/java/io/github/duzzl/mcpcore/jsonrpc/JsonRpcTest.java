package io.github.duzzl.mcpcore.jsonrpc;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonRpcTest {
	@Test
	void parsesRequestAndNotification() throws JsonRpcException {
		JsonRpc.Message request = JsonRpc.parse("{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/list\",\"params\":{\"a\":1}}");
		assertFalse(request.isNotification());
		assertEquals(7, request.id().getAsInt());
		assertEquals("tools/list", request.method());
		assertEquals(1, request.params().get("a").getAsInt());

		JsonRpc.Message notification = JsonRpc.parse("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
		assertTrue(notification.isNotification());
		assertTrue(notification.params().isEmpty());
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"{",
			"{'jsonrpc':'2.0','id':1,'method':'x'}",
			"{jsonrpc:\"2.0\",\"id\":1,\"method\":\"x\"}",
			"{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"x\"} trailing",
			"{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"x\"} // comment",
			"",
	})
	void rejectsInvalidOrLenientJsonAsParseError(String body) {
		JsonRpcException e = assertThrows(JsonRpcException.class, () -> JsonRpc.parse(body));
		assertEquals(JsonRpc.PARSE_ERROR, e.code());
		assertEquals(400, e.httpStatus());
	}

	@Test
	void deepNestingIsAParseErrorNotAStackOverflow() {
		String deep = "[".repeat(100_000) + "]".repeat(100_000);
		JsonRpcException e = assertThrows(JsonRpcException.class, () -> JsonRpc.parse(deep));
		assertEquals(JsonRpc.PARSE_ERROR, e.code());
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"[{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"x\"}]",
			"\"just a string\"",
			"{\"jsonrpc\":\"1.0\",\"id\":1,\"method\":\"x\"}",
			"{\"id\":1,\"method\":\"x\"}",
			"{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"x\"}",
			"{\"jsonrpc\":\"2.0\",\"id\":1.5,\"method\":\"x\"}",
			"{\"jsonrpc\":\"2.0\",\"id\":{},\"method\":\"x\"}",
			"{\"jsonrpc\":\"2.0\",\"id\":1}",
			"{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"\"}",
			"{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}",
	})
	void rejectsInvalidRequests(String body) {
		JsonRpcException e = assertThrows(JsonRpcException.class, () -> JsonRpc.parse(body));
		assertEquals(JsonRpc.INVALID_REQUEST, e.code());
	}

	@Test
	void rejectsNonObjectParams() {
		JsonRpcException e = assertThrows(JsonRpcException.class,
				() -> JsonRpc.parse("{\"jsonrpc\":\"2.0\",\"id\":\"a\",\"method\":\"x\",\"params\":[1]}"));
		assertEquals(JsonRpc.INVALID_PARAMS, e.code());
		assertEquals("a", e.id().getAsString());
	}

	@Test
	void errorWithoutIdOmitsIdField() {
		assertFalse(JsonRpc.error(null, JsonRpc.PARSE_ERROR, "x", null).has("id"));
	}
}
