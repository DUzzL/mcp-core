package io.github.duzzl.mcpcore;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * An MCP prompt template. {@code render} receives the string arguments and returns the user message text.
 */
public record Prompt(String name, String title, String description, List<Argument> arguments, Function<Map<String, String>, String> render) {
	public record Argument(String name, String description, boolean required) {
	}

	public JsonObject toJson() {
		JsonObject json = new JsonObject();
		json.addProperty("name", name);
		json.addProperty("title", title);
		json.addProperty("description", description);
		JsonArray args = new JsonArray();
		for (Argument argument : arguments) {
			JsonObject arg = new JsonObject();
			arg.addProperty("name", argument.name());
			arg.addProperty("description", argument.description());
			arg.addProperty("required", argument.required());
			args.add(arg);
		}
		json.add("arguments", args);
		return json;
	}
}
