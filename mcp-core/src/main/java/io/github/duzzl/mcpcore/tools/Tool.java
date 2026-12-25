package io.github.duzzl.mcpcore.tools;

import com.google.gson.JsonObject;

/**
 * A registered MCP tool.
 *
 * @param name        unique name, lower snake case
 * @param title       short human-readable title
 * @param description precise usage description for the model (units, limits, conventions)
 * @param inputSchema JSON Schema of the arguments object, built with {@link Schema}; every call is validated against it
 * @param advertisedSchema shorter schema shown in tools/list when the full one only repeats another tool's
 *                    fields, or null to show {@code inputSchema}
 * @param readOnly    true if the tool never changes state (annotation hint only)
 * @param handler     called with validated arguments on an HTTP worker thread, never on the client thread
 */
public record Tool(String name, String title, String description, JsonObject inputSchema, JsonObject advertisedSchema, boolean readOnly,
				   Handler handler) {
	public interface Handler {
		ToolResult call(JsonObject arguments) throws ToolException;
	}

	/** A tool that advertises the schema it validates against. */
	public Tool(String name, String title, String description, JsonObject inputSchema, boolean readOnly, Handler handler) {
		this(name, title, description, inputSchema, null, readOnly, handler);
	}

	public Tool {
		if (!name.matches("[a-z][a-z0-9_]{0,63}")) {
			throw new IllegalArgumentException("Invalid tool name: " + name);
		}
		if (!"object".equals(inputSchema.get("type").getAsString())) {
			throw new IllegalArgumentException("Tool input schema must be an object schema: " + name);
		}
	}

	public JsonObject toJson() {
		JsonObject json = new JsonObject();
		json.addProperty("name", name);
		json.addProperty("title", title);
		json.addProperty("description", description);
		json.add("inputSchema", Schema.withoutWorldLimits(advertisedSchema != null ? advertisedSchema : inputSchema));
		JsonObject annotations = new JsonObject();
		annotations.addProperty("readOnlyHint", readOnly);
		annotations.addProperty("openWorldHint", false);
		json.add("annotations", annotations);
		return json;
	}
}
