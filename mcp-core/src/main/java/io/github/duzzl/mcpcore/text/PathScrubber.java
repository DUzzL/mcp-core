package io.github.duzzl.mcpcore.text;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Replaces absolute folder paths in text for the model with placeholders: the game directory
 * with {@code <game dir>} (registered at start) and the user's home folder with {@code <home>}. The longest folder is
 * replaced first, so a game directory inside the home folder keeps its own placeholder.
 */
public final class PathScrubber {
	private record Hidden(String path, String placeholder) {
	}

	private static volatile List<Hidden> hidden = initial();

	private PathScrubber() {
	}

	private static List<Hidden> initial() {
		List<Hidden> list = new ArrayList<>();
		String home = System.getProperty("user.home");
		if (home != null && home.length() > 1) {
			list.add(new Hidden(home, "<home>"));
		}
		return List.copyOf(list);
	}

	/** Registers a folder to hide (absolute path), e.g. the game directory as {@code <game dir>}. */
	public static synchronized void hide(Path folder, String placeholder) {
		List<Hidden> list = new ArrayList<>(hidden);
		String absolute = folder.toAbsolutePath().normalize().toString();
		list.removeIf(entry -> entry.path().equals(absolute));
		list.add(new Hidden(absolute, placeholder));
		try {
			String real = folder.toRealPath().toString();
			if (!real.equals(absolute)) {
				list.add(new Hidden(real, placeholder));
			}
		} catch (java.io.IOException | RuntimeException ignored) {
			// a folder that does not exist yet has no other real path
		}
		list.sort(Comparator.comparingInt((Hidden entry) -> entry.path().length()).reversed());
		hidden = List.copyOf(list);
	}

	/** The text with every registered folder (and the home folder) replaced by its placeholder; null stays null. */
	public static String scrub(String text) {
		if (text == null) {
			return null;
		}
		String result = text;
		for (Hidden entry : hidden) {
			result = result.replace(entry.path(), entry.placeholder());
			// The same path written with forward slashes (Windows paths in messages that were normalised).
			String forward = entry.path().replace('\\', '/');
			if (!forward.equals(entry.path())) {
				result = result.replace(forward, entry.placeholder());
			}
		}
		return result;
	}
}
