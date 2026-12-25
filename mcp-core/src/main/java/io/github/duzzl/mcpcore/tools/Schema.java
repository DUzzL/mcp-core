package io.github.duzzl.mcpcore.tools;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Small builder for the JSON Schema (2020-12 subset) used in tool input schemas. The same subset is
 * enforced by {@link SchemaValidator}.
 */
public final class Schema {
	private final JsonObject json = new JsonObject();

	private Schema(String type) {
		json.addProperty("type", type);
	}

	public static Schema object() {
		Schema schema = new Schema("object");
		schema.json.add("properties", new JsonObject());
		schema.json.addProperty("additionalProperties", false);
		return schema;
	}

	public static Schema string() {
		return new Schema("string");
	}

	public static Schema integer() {
		return new Schema("integer");
	}

	public static Schema number() {
		return new Schema("number");
	}

	public static Schema bool() {
		return new Schema("boolean");
	}

	public static Schema array(Schema items) {
		Schema schema = new Schema("array");
		schema.json.add("items", items.build());
		return schema;
	}

	/** Accepts either a single string or an array of strings (validated against the respective bounds). */
	public static Schema stringOrArray(Schema itemSchema) {
		Schema schema = new Schema("string");
		JsonArray types = new JsonArray();
		types.add("string");
		types.add("array");
		schema.json.add("type", types);
		schema.json.add("items", itemSchema.build());
		return schema;
	}

	/** Accepts either a 3-number array [x, y, z] or an object {x, y, z}. */
	public static Schema pointOrArray(Schema horizontal, Schema vertical) {
		Schema schema = new Schema("array");
		JsonArray types = new JsonArray();
		types.add("array");
		types.add("object");
		schema.json.add("type", types);
		schema.json.add("items", horizontal.build());
		schema.minItems(3).maxItems(3);
		JsonObject props = new JsonObject();
		props.add("x", horizontal.build());
		props.add("y", vertical.build());
		props.add("z", horizontal.build());
		schema.json.add("properties", props);
		schema.json.addProperty("additionalProperties", false);
		schema.required("x", "y", "z");
		return schema;
	}

	/** Sets the item schema used when the value is an array (for schemas that also allow other types). */
	public Schema items(Schema items) {
		json.add("items", items.build());
		return this;
	}

	/**
	 * Also accepts values of the given extra JSON types (the type becomes a list). Keywords of other types do not
	 * apply to them, e.g. an object schema that also allows "string" checks only maxLength on strings.
	 */
	public Schema alsoType(String... extraTypes) {
		JsonArray types = new JsonArray();
		JsonElement current = json.get("type");
		if (current.isJsonArray()) {
			types.addAll(current.getAsJsonArray());
		} else {
			types.add(current.getAsString());
		}
		for (String extra : extraTypes) {
			types.add(extra);
		}
		json.add("type", types);
		return this;
	}

	/** Allows fields not listed in properties (the content is validated elsewhere). */
	public Schema allowAdditional() {
		json.addProperty("additionalProperties", true);
		return this;
	}

	public Schema description(String description) {
		json.addProperty("description", description);
		return this;
	}

	public Schema property(String name, Schema schema) {
		json.getAsJsonObject("properties").add(name, schema.build());
		return this;
	}

	public Schema required(String... names) {
		JsonArray required = json.has("required") ? json.getAsJsonArray("required") : new JsonArray();
		for (String name : names) {
			required.add(name);
		}
		json.add("required", required);
		return this;
	}

	public Schema enumValues(String... values) {
		JsonArray array = new JsonArray();
		for (String value : values) {
			array.add(value);
		}
		json.add("enum", array);
		return this;
	}

	public Schema minimum(double minimum) {
		json.addProperty("minimum", number(minimum));
		return this;
	}

	public Schema maximum(double maximum) {
		json.addProperty("maximum", number(maximum));
		return this;
	}

	/** Whole numbers are written as integers ("64", not "64.0"). */
	private static Number number(double value) {
		return value == Math.rint(value) && Math.abs(value) < 1e15 ? (Number) Long.valueOf((long) value) : (Number) Double.valueOf(value);
	}

	public Schema minLength(int minLength) {
		json.addProperty("minLength", minLength);
		return this;
	}

	public Schema maxLength(int maxLength) {
		json.addProperty("maxLength", maxLength);
		return this;
	}

	public Schema pattern(String pattern) {
		json.addProperty("pattern", pattern);
		return this;
	}

	public Schema minItems(int minItems) {
		json.addProperty("minItems", minItems);
		return this;
	}

	public Schema maxItems(int maxItems) {
		json.addProperty("maxItems", maxItems);
		return this;
	}

	public Schema defaultValue(Number value) {
		json.addProperty("default", value);
		return this;
	}

	public Schema defaultValue(String value) {
		json.addProperty("default", value);
		return this;
	}

	public Schema defaultValue(boolean value) {
		json.addProperty("default", value);
		return this;
	}

	public JsonObject build() {
		return json.deepCopy();
	}

	/** Bounds at or beyond this size only keep coordinates inside the world; a model learns nothing from them. */
	static final double WORLD_LIMIT = 20_000;

	/**
	 * A copy of a schema for tools/list without what a model does not need to call a tool: the world-limit bounds
	 * of coordinates and the "additionalProperties": false of every object. Both are still enforced when a tool is
	 * called (unknown fields are refused with the list of valid ones). They add up to several kilobytes that every
	 * session would pay for.
	 */
	public static JsonObject withoutWorldLimits(JsonObject schema) {
		JsonObject copy = schema.deepCopy();
		strip(copy);
		return copy;
	}

	private static void strip(JsonElement element) {
		if (element.isJsonArray()) {
			element.getAsJsonArray().forEach(Schema::strip);
		} else if (element.isJsonObject()) {
			JsonObject object = element.getAsJsonObject();
			JsonElement additional = object.get("additionalProperties");
			if (additional != null && additional.isJsonPrimitive() && additional.getAsJsonPrimitive().isBoolean() && !additional.getAsBoolean()) {
				object.remove("additionalProperties");
			}
			for (String bound : new String[]{"minimum", "maximum"}) {
				JsonElement value = object.get(bound);
				if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber() && Math.abs(value.getAsDouble()) >= WORLD_LIMIT) {
					object.remove(bound);
				}
			}
			object.entrySet().forEach(entry -> strip(entry.getValue()));
		}
	}
}
