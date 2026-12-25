package io.github.duzzl.replaycore.brief;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.List;

/** Checks of single brief fields; each adds a message naming the field and its valid values instead of throwing. */
public final class FieldChecks {
	private FieldChecks() {
	}

	/** The string, or null if the field is left out, null or not a string (the last one is an error). */
	public static String optionalString(JsonObject object, String key, List<String> errors) {
		JsonElement value = object.get(key);
		if (value == null || value.isJsonNull()) {
			return null;
		}
		if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
			errors.add(key + " must be a string");
			return null;
		}
		return value.getAsString();
	}

	/** The integer, or null if the field is left out, null, no integer or outside min to max (the last two are an error). */
	public static Integer optionalInteger(JsonObject object, String key, int min, int max, List<String> errors) {
		JsonElement value = object.get(key);
		if (value == null || value.isJsonNull()) {
			return null;
		}
		double number = number(value) ? value.getAsDouble() : Double.NaN;
		if (!(number >= min && number <= max) || number != Math.rint(number)) {
			errors.add(key + " must be an integer from " + min + " to " + max);
			return null;
		}
		return (int) number;
	}

	/** The boolean, or null if the field is left out, null or no boolean (the last one is an error). */
	public static Boolean optionalBoolean(JsonObject object, String key, List<String> errors) {
		JsonElement value = object.get(key);
		if (value == null || value.isJsonNull()) {
			return null;
		}
		if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
			errors.add(key + " must be a boolean");
			return null;
		}
		return value.getAsBoolean();
	}

	/** Checks the range of a number that may be left out or null ("keep the setting"). */
	public static void optionalRange(JsonObject object, String key, double min, double max, boolean integer, List<String> errors) {
		if (given(object, key)) {
			range("", object, key, min, max, integer, errors);
		}
	}

	/** Checks a number that may be left out but not be null (callers check {@link #given} first where null means "auto"). */
	static void range(String path, JsonObject object, String key, double min, double max, boolean integer, List<String> errors) {
		JsonElement value = object.get(key);
		if (value == null) {
			return;
		}
		if (!number(value) || !(value.getAsDouble() >= min && value.getAsDouble() <= max)
				|| (integer && value.getAsDouble() != Math.rint(value.getAsDouble()))) {
			errors.add(path + key + " must be " + (integer ? "an integer" : "a number") + " from " + fmt(min) + " to " + fmt(max));
		}
	}

	/** True if the field is present and not null. */
	public static boolean given(JsonObject object, String key) {
		return object.has(key) && !object.get(key).isJsonNull();
	}

	static boolean number(JsonElement value) {
		return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber();
	}

	private static String fmt(double value) {
		return value == Math.rint(value) ? Long.toString((long) value) : Double.toString(value);
	}
}
