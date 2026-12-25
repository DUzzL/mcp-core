package io.github.duzzl.mcpcore.tools;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Validates tool arguments against the schema subset produced by {@link Schema}: type, properties,
 * required, additionalProperties (boolean), enum, minimum, maximum, minLength, maxLength, pattern,
 * items, minItems, maxItems. Messages name the offending path so a model can fix its call.
 */
public final class SchemaValidator {
	private static final int MAX_ERRORS = 20;

	private SchemaValidator() {
	}

	/**
	 * Returns a deep copy of {@code value} with null-valued object properties removed for declared properties whose
	 * schema does not allow {@code null}. Null values for properties without a property schema (open objects or
	 * unknown fields on closed objects) are kept so downstream validators and preset merge overrides still see them.
	 */
	public static JsonObject stripNulls(JsonObject schema, JsonObject value) {
		return (JsonObject) stripNullsElement(schema, value);
	}

	private static JsonElement stripNullsElement(JsonObject schema, JsonElement value) {
		if (value == null || value.isJsonNull()) {
			return value;
		}
		if (value.isJsonArray()) {
			JsonObject itemSchema = schema != null && schema.has("items") && schema.get("items").isJsonObject()
					? schema.getAsJsonObject("items") : null;
			JsonArray copy = new JsonArray();
			for (JsonElement element : value.getAsJsonArray()) {
				copy.add(stripNullsElement(itemSchema, element));
			}
			return copy;
		}
		if (value.isJsonObject()) {
			JsonObject object = value.getAsJsonObject();
			JsonObject properties = schema != null && schema.has("properties") && schema.get("properties").isJsonObject()
					? schema.getAsJsonObject("properties") : null;
			JsonObject copy = new JsonObject();
			for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
				String key = entry.getKey();
				JsonElement propValue = entry.getValue();
				JsonObject propSchema = properties != null && properties.has(key) && properties.get(key).isJsonObject()
						? properties.getAsJsonObject(key) : null;
				if (propValue == null || propValue.isJsonNull()) {
					if (propSchema == null || allowsNull(propSchema)) {
						// Keep nulls when no property schema exists (open objects or unknown fields)
						// or when the declared property schema explicitly allows null.
						copy.add(key, JsonNull.INSTANCE);
					}
				} else {
					copy.add(key, stripNullsElement(propSchema, propValue));
				}
			}
			return copy;
		}
		return value;
	}

	private static boolean allowsNull(JsonObject schema) {
		if (schema.has("type")) {
			JsonElement type = schema.get("type");
			if (type.isJsonPrimitive() && "null".equals(type.getAsString())) {
				return true;
			}
			if (type.isJsonArray()) {
				for (JsonElement element : type.getAsJsonArray()) {
					if (element.isJsonPrimitive() && "null".equals(element.getAsString())) {
						return true;
					}
				}
			}
		}
		if (schema.has("enum") && schema.get("enum").isJsonArray()) {
			for (JsonElement element : schema.getAsJsonArray("enum")) {
				if (element.isJsonNull()) {
					return true;
				}
			}
		}
		return false;
	}

	/** Returns a list of problems; empty means valid. */
	public static List<String> validate(JsonObject schema, JsonElement value) {
		List<String> errors = new ArrayList<>();
		validate(schema, value, "arguments", errors);
		return errors;
	}

	private static void validate(JsonObject schema, JsonElement value, String path, List<String> errors) {
		if (errors.size() >= MAX_ERRORS) {
			return;
		}
		if (schema.has("type")) {
			JsonElement typeElement = schema.get("type");
			if (typeElement.isJsonPrimitive()) {
				String type = typeElement.getAsString();
				if (!hasType(value, type)) {
					errors.add(path + ": expected " + type + ", got " + describe(value));
					return;
				}
			} else if (typeElement.isJsonArray()) {
				List<String> allowedTypes = new ArrayList<>();
				boolean matched = false;
				for (JsonElement element : typeElement.getAsJsonArray()) {
					if (element.isJsonPrimitive()) {
						String type = element.getAsString();
						allowedTypes.add(type);
						if (hasType(value, type)) {
							matched = true;
						}
					}
				}
				if (!matched) {
					errors.add(path + ": expected " + String.join(" or ", allowedTypes) + ", got " + describe(value));
					return;
				}
			}
		}

		if (schema.has("enum")) {
			JsonArray allowed = schema.getAsJsonArray("enum");
			if (!allowed.contains(value)) {
				errors.add(path + ": must be one of " + allowed);
			}
		}

		if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
			double number = value.getAsDouble();
			if (schema.has("minimum") && number < schema.get("minimum").getAsDouble()) {
				errors.add(path + ": must be >= " + format(schema.get("minimum").getAsDouble()));
			}
			if (schema.has("maximum") && number > schema.get("maximum").getAsDouble()) {
				errors.add(path + ": must be <= " + format(schema.get("maximum").getAsDouble()));
			}
		}

		if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
			String text = value.getAsString();
			int length = text.codePointCount(0, text.length());
			if (schema.has("minLength") && length < schema.get("minLength").getAsInt()) {
				errors.add(path + ": must be at least " + schema.get("minLength").getAsInt() + " characters");
			}
			if (schema.has("maxLength") && length > schema.get("maxLength").getAsInt()) {
				errors.add(path + ": must be at most " + schema.get("maxLength").getAsInt() + " characters");
			}
			if (schema.has("pattern") && !Pattern.compile(schema.get("pattern").getAsString()).matcher(text).matches()) {
				errors.add(path + ": must match pattern " + schema.get("pattern").getAsString());
			}
		}

		if (value.isJsonArray()) {
			JsonArray array = value.getAsJsonArray();
			if (schema.has("minItems") && array.size() < schema.get("minItems").getAsInt()) {
				errors.add(path + ": must contain at least " + schema.get("minItems").getAsInt() + " items");
			}
			if (schema.has("maxItems") && array.size() > schema.get("maxItems").getAsInt()) {
				errors.add(path + ": must contain at most " + schema.get("maxItems").getAsInt() + " items");
			}
			if (schema.has("items") && schema.get("items").isJsonObject()) {
				JsonObject items = schema.getAsJsonObject("items");
				for (int i = 0; i < array.size(); i++) {
					validate(items, array.get(i), path + "[" + i + "]", errors);
				}
			}
		}

		if (value.isJsonObject()) {
			JsonObject object = value.getAsJsonObject();
			JsonObject properties = schema.has("properties") ? schema.getAsJsonObject("properties") : new JsonObject();
			if (schema.has("required")) {
				for (JsonElement name : schema.getAsJsonArray("required")) {
					String field = name.getAsString();
					JsonElement present = object.get(field);
					JsonObject propSchema = properties.has(field) && properties.get(field).isJsonObject()
							? properties.getAsJsonObject(field) : null;
					if (present == null || (present.isJsonNull() && (propSchema == null || !allowsNull(propSchema)))) {
						errors.add(path + "." + field + ": is required");
					}
				}
			}
			boolean additionalAllowed = !schema.has("additionalProperties")
					|| !schema.get("additionalProperties").isJsonPrimitive()
					|| schema.get("additionalProperties").getAsBoolean();
			for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
				JsonElement propertySchema = properties.get(entry.getKey());
				if (propertySchema != null && propertySchema.isJsonObject()) {
					if (!entry.getValue().isJsonNull()) {
						validate(propertySchema.getAsJsonObject(), entry.getValue(), path + "." + entry.getKey(), errors);
					}
				} else if (!additionalAllowed) {
					errors.add(path + "." + entry.getKey() + ": unknown field, valid fields: " + properties.keySet());
				}
			}
		}
	}

	private static boolean hasType(JsonElement value, String type) {
		return switch (type) {
			case "object" -> value.isJsonObject();
			case "array" -> value.isJsonArray();
			case "string" -> value.isJsonPrimitive() && value.getAsJsonPrimitive().isString();
			case "boolean" -> value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean();
			// A literal like 1e400 is valid JSON but overflows to infinity.
			case "number" -> value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber() && Double.isFinite(value.getAsDouble());
			case "integer" -> isInteger(value);
			case "null" -> value.isJsonNull();
			default -> true;
		};
	}

	private static boolean isInteger(JsonElement value) {
		if (!value.isJsonPrimitive()) {
			return false;
		}
		JsonPrimitive primitive = value.getAsJsonPrimitive();
		if (!primitive.isNumber()) {
			return false;
		}
		double number = primitive.getAsDouble();
		return number == Math.rint(number) && !Double.isInfinite(number);
	}

	private static String describe(JsonElement value) {
		if (value == null || value.isJsonNull()) {
			return "null";
		}
		if (value.isJsonObject()) {
			return "object";
		}
		if (value.isJsonArray()) {
			return "array";
		}
		JsonPrimitive primitive = value.getAsJsonPrimitive();
		if (primitive.isBoolean()) {
			return "boolean";
		}
		if (primitive.isNumber()) {
			return "number " + primitive.getAsString();
		}
		return "string";
	}

	private static String format(double number) {
		return number == Math.rint(number) ? Long.toString((long) number) : Double.toString(number);
	}
}
