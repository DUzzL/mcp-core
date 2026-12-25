package io.github.duzzl.replaycore.analysis;

/**
 * Cleans text that comes from replays (player names, chat, death messages) before it reaches the model:
 * removes control, format (bidi) and legacy color codes, collapses whitespace and caps the length.
 * The result is still untrusted data and must be presented as such.
 */
public final class TextSanitizer {
	public static final int NAME_LIMIT = 32;
	public static final int MESSAGE_LIMIT = 256;

	private TextSanitizer() {
	}

	public static String clean(String text, int maxLength) {
		if (text == null) {
			return null;
		}
		StringBuilder out = new StringBuilder(Math.min(text.length(), maxLength + 1));
		boolean lastSpace = false;
		for (int i = 0; i < text.length() && out.length() <= maxLength; ) {
			int cp = text.codePointAt(i);
			i += Character.charCount(cp);
			if (cp == '§') {
				// Legacy formatting code: skip it and the following character.
				if (i < text.length()) {
					i += Character.charCount(text.codePointAt(i));
				}
				continue;
			}
			int type = Character.getType(cp);
			if (Character.isWhitespace(cp) || type == Character.CONTROL || type == Character.FORMAT
					|| type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR) {
				if (Character.isWhitespace(cp) && !lastSpace && out.length() > 0) {
					out.append(' ');
					lastSpace = true;
				}
				continue;
			}
			if (type == Character.PRIVATE_USE || type == Character.UNASSIGNED) {
				continue;
			}
			out.appendCodePoint(cp);
			lastSpace = false;
		}
		String result = out.toString().strip();
		if (result.codePointCount(0, result.length()) > maxLength) {
			result = result.substring(0, result.offsetByCodePoints(0, maxLength)) + "...";
		}
		return result;
	}

	/** Names are shown in double quotes in summaries, so quote characters must not survive. */
	public static String name(String text) {
		String clean = clean(text, NAME_LIMIT);
		return clean == null ? null : clean.replace('"', '\'').replace('`', '\'');
	}

	public static String message(String text) {
		return clean(text, MESSAGE_LIMIT);
	}

	private static final java.util.regex.Pattern IDENTIFIER = java.util.regex.Pattern.compile("[a-z0-9_.-]{1,32}:[a-z0-9_./-]{1,64}");

	/**
	 * Registry names that come from the recording (dimensions, damage types, biomes: data packs can define any). Only
	 * short namespace:path identifiers are kept, anything else becomes "unknown"; they are still untrusted and are
	 * labelled so in results.
	 */
	public static String identifier(String id) {
		return id != null && IDENTIFIER.matcher(id).matches() ? id : "unknown";
	}
}
