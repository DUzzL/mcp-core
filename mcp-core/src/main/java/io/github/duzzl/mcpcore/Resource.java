package io.github.duzzl.mcpcore;

import com.google.gson.JsonObject;

import java.util.function.Supplier;

/**
 * A static MCP resource whose content is produced on read.
 *
 * @param uri    e.g. {@code flashbackmcp://jobs}
 * @param reader produces the current content; called on an HTTP worker thread
 */
public record Resource(String uri, String name, String title, String description, String mimeType, Supplier<String> reader) {
	public JsonObject toJson() {
		JsonObject json = new JsonObject();
		json.addProperty("uri", uri);
		json.addProperty("name", name);
		json.addProperty("title", title);
		json.addProperty("description", description);
		json.addProperty("mimeType", mimeType);
		return json;
	}
}
