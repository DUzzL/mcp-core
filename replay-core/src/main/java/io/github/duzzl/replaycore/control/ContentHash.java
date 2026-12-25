package io.github.duzzl.replaycore.control;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

/**
 * SHA-256 of a JSON value in canonical form (object keys sorted, no whitespace). Approvals store these hashes
 * so they only count for exactly the content the user saw, whatever happens to the revision counters.
 */
public final class ContentHash {
	private ContentHash() {
	}

	public static String of(JsonElement value) {
		StringBuilder out = new StringBuilder();
		canonical(value, out);
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(out.toString().getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("SHA-256 is not available", e);
		}
	}

	private static void canonical(JsonElement value, StringBuilder out) {
		if (value == null || value.isJsonNull()) {
			out.append("null");
		} else if (value instanceof JsonObject object) {
			Map<String, JsonElement> sorted = new TreeMap<>();
			object.entrySet().forEach(e -> sorted.put(e.getKey(), e.getValue()));
			out.append('{');
			boolean first = true;
			for (Map.Entry<String, JsonElement> entry : sorted.entrySet()) {
				if (!first) {
					out.append(',');
				}
				first = false;
				out.append(new com.google.gson.JsonPrimitive(entry.getKey()));
				out.append(':');
				canonical(entry.getValue(), out);
			}
			out.append('}');
		} else if (value instanceof JsonArray array) {
			out.append('[');
			for (int i = 0; i < array.size(); i++) {
				if (i > 0) {
					out.append(',');
				}
				canonical(array.get(i), out);
			}
			out.append(']');
		} else {
			out.append(value);
		}
	}
}
