package io.github.duzzl.mcpcore.jsonrpc;

import com.google.gson.JsonElement;

/**
 * A protocol-level failure that becomes a JSON-RPC error response with the given HTTP status.
 */
public final class JsonRpcException extends Exception {
	private final int code;
	private final JsonElement id;
	private final JsonElement data;
	private final int httpStatus;

	public JsonRpcException(int code, String message) {
		this(code, message, null, null, defaultStatus(code));
	}

	public JsonRpcException(int code, String message, JsonElement id) {
		this(code, message, id, null, defaultStatus(code));
	}

	public JsonRpcException(int code, String message, JsonElement id, JsonElement data, int httpStatus) {
		super(message);
		this.code = code;
		this.id = id;
		this.data = data;
		this.httpStatus = httpStatus;
	}

	private static int defaultStatus(int code) {
		return switch (code) {
			case JsonRpc.PARSE_ERROR, JsonRpc.INVALID_REQUEST -> 400;
			case JsonRpc.INTERNAL_ERROR -> 500;
			default -> 200;
		};
	}

	public int code() {
		return code;
	}

	public JsonElement id() {
		return id;
	}

	public JsonElement data() {
		return data;
	}

	public int httpStatus() {
		return httpStatus;
	}

	public JsonRpcException withId(JsonElement newId) {
		return new JsonRpcException(code, getMessage(), newId, data, httpStatus);
	}
}
