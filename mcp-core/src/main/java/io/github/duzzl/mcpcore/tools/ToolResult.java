package io.github.duzzl.mcpcore.tools;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.github.duzzl.mcpcore.jsonrpc.JsonRpc;

import java.util.Base64;

/**
 * Result of a tool call: content blocks (text, image), optional structured content and the error flag.
 */
public final class ToolResult {
	private final JsonArray content = new JsonArray();
	private JsonElement structuredContent;
	private boolean error;

	public static ToolResult text(String text) {
		return new ToolResult().addText(text);
	}

	/** Compact JSON as text; the value is also kept for {@link #toJson(boolean)}. */
	public static ToolResult json(JsonElement value) {
		ToolResult result = new ToolResult().addText(JsonRpc.GSON.toJson(value));
		result.structuredContent = value;
		return result;
	}

	/** A tool-level error the model can act on (invalid arguments, unknown ID, ...). */
	public static ToolResult error(String message) {
		ToolResult result = new ToolResult().addText(message);
		result.error = true;
		return result;
	}

	public ToolResult addText(String text) {
		JsonObject block = new JsonObject();
		block.addProperty("type", "text");
		block.addProperty("text", text);
		content.add(block);
		return this;
	}

	/** @param mimeType image/png or image/jpeg */
	public ToolResult addImage(byte[] data, String mimeType) {
		JsonObject block = new JsonObject();
		block.addProperty("type", "image");
		block.addProperty("data", Base64.getEncoder().encodeToString(data));
		block.addProperty("mimeType", mimeType);
		content.add(block);
		return this;
	}

	public boolean isError() {
		return error;
	}

	/** The result without structuredContent. */
	public JsonObject toJson() {
		return toJson(false);
	}

	/**
	 * @param structured also send the value of {@link #json} as structuredContent. Decided per server, not globally:
	 *                   several mods share this class in one game. Off by default there, because no tool declares an
	 *                   output schema and a client that hands both forms to its model pays for every result twice.
	 */
	public JsonObject toJson(boolean structured) {
		JsonObject result = new JsonObject();
		result.add("content", content.deepCopy());
		if (structured && structuredContent != null) {
			result.add("structuredContent", structuredContent.deepCopy());
		}
		result.addProperty("isError", error);
		return result;
	}
}
