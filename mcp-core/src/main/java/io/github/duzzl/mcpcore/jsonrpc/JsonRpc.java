package io.github.duzzl.mcpcore.jsonrpc;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;
import com.google.gson.Strictness;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.IOException;
import java.io.StringReader;

/**
 * Minimal JSON-RPC 2.0 support: parsing a single message and building responses.
 */
public final class JsonRpc {
	public static final int PARSE_ERROR = -32700;
	public static final int INVALID_REQUEST = -32600;
	public static final int METHOD_NOT_FOUND = -32601;
	public static final int INVALID_PARAMS = -32602;
	public static final int INTERNAL_ERROR = -32603;
	// MCP-defined codes (2026-07-28)
	public static final int HEADER_MISMATCH = -32020;
	public static final int UNSUPPORTED_PROTOCOL_VERSION = -32022;

	public static final Gson GSON = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();
	private static final TypeAdapter<JsonElement> ELEMENT_ADAPTER = GSON.getAdapter(JsonElement.class);

	private JsonRpc() {
	}

	/**
	 * A parsed request or notification. {@code id} is null for notifications.
	 */
	public record Message(JsonElement id, String method, JsonObject params) {
		public boolean isNotification() {
			return id == null;
		}
	}

	/** Parses one JSON-RPC message. Batches and responses are rejected. */
	public static Message parse(String body) throws JsonRpcException {
		JsonElement tree;
		try {
			tree = parseStrict(body);
		} catch (IOException | JsonParseException | IllegalStateException e) {
			throw new JsonRpcException(PARSE_ERROR, "Parse error: body is not valid JSON");
		}
		if (tree.isJsonArray()) {
			throw new JsonRpcException(INVALID_REQUEST, "Invalid request: JSON-RPC batches are not supported, send one message per POST");
		}
		if (!tree.isJsonObject()) {
			throw new JsonRpcException(INVALID_REQUEST, "Invalid request: message must be a JSON object");
		}
		JsonObject object = tree.getAsJsonObject();
		JsonElement version = object.get("jsonrpc");
		if (version == null || !version.isJsonPrimitive() || !"2.0".equals(version.getAsString())) {
			throw new JsonRpcException(INVALID_REQUEST, "Invalid request: \"jsonrpc\" must be \"2.0\"");
		}

		JsonElement id = object.get("id");
		if (id != null && !isValidId(id)) {
			throw new JsonRpcException(INVALID_REQUEST, "Invalid request: \"id\" must be a string or an integer");
		}
		if (object.has("result") || object.has("error")) {
			throw new JsonRpcException(INVALID_REQUEST, "Invalid request: this server does not accept JSON-RPC responses", id);
		}
		JsonElement method = object.get("method");
		if (method == null || !method.isJsonPrimitive() || !method.getAsJsonPrimitive().isString() || method.getAsString().isEmpty()) {
			throw new JsonRpcException(INVALID_REQUEST, "Invalid request: \"method\" must be a non-empty string", id);
		}
		JsonElement params = object.get("params");
		JsonObject paramsObject;
		if (params == null || params.isJsonNull()) {
			paramsObject = new JsonObject();
		} else if (params.isJsonObject()) {
			paramsObject = params.getAsJsonObject();
		} else {
			throw new JsonRpcException(INVALID_PARAMS, "Invalid params: \"params\" must be an object", id);
		}
		return new Message(id, method.getAsString(), paramsObject);
	}

	/** RFC 8259 parsing: no comments, single quotes, unquoted names or trailing data. */
	static JsonElement parseStrict(String text) throws IOException {
		JsonReader reader = new JsonReader(new StringReader(text));
		reader.setStrictness(Strictness.STRICT);
		JsonElement element = ELEMENT_ADAPTER.read(reader);
		if (reader.peek() != JsonToken.END_DOCUMENT) {
			throw new JsonParseException("trailing data after JSON value");
		}
		return element;
	}

	private static boolean isValidId(JsonElement id) {
		if (!id.isJsonPrimitive()) {
			return false;
		}
		JsonPrimitive primitive = id.getAsJsonPrimitive();
		if (primitive.isString()) {
			return true;
		}
		if (primitive.isNumber()) {
			double value = primitive.getAsDouble();
			return value == Math.rint(value) && !Double.isInfinite(value);
		}
		return false;
	}

	public static JsonObject result(JsonElement id, JsonObject result) {
		JsonObject response = new JsonObject();
		response.addProperty("jsonrpc", "2.0");
		response.add("id", id);
		response.add("result", result);
		return response;
	}

	/** Error response; {@code id} may be null when the request id could not be read. */
	public static JsonObject error(JsonElement id, int code, String message, JsonElement data) {
		JsonObject error = new JsonObject();
		error.addProperty("code", code);
		error.addProperty("message", message);
		if (data != null) {
			error.add("data", data);
		}
		JsonObject response = new JsonObject();
		response.addProperty("jsonrpc", "2.0");
		if (id != null) {
			response.add("id", id);
		}
		response.add("error", error);
		return response;
	}
}
