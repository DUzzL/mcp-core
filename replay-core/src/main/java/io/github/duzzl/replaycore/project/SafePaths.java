package io.github.duzzl.replaycore.project;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Name validation and containment checks for everything derived from model input.
 * Model-supplied names never become path segments without passing {@link #checkName}.
 */
public final class SafePaths {
	/** Lower-case names for projects and outputs: letters, digits, '-' and '_', 1 to 48 characters. */
	private static final Pattern NAME = Pattern.compile("^[a-z0-9][a-z0-9_-]{0,47}$");
	private static final Set<String> WINDOWS_RESERVED = Set.of("con", "prn", "aux", "nul",
			"com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
			"lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9");

	private SafePaths() {
	}

	/** @return null if valid, otherwise an English explanation */
	public static String checkName(String kind, String name) {
		if (name == null || !NAME.matcher(name).matches()) {
			return kind + " '" + name + "' is invalid: use 1-48 lower-case letters, digits, '-' or '_', starting with a letter or digit";
		}
		String base = name.contains(".") ? name.substring(0, name.indexOf('.')) : name;
		if (WINDOWS_RESERVED.contains(base.toLowerCase(Locale.ROOT))) {
			return kind + " '" + name + "' is a reserved device name on Windows, choose another";
		}
		return null;
	}

	/**
	 * Resolves {@code child} below {@code root} and verifies the real path stays inside the real root,
	 * so links and junctions cannot escape. The target does not need to exist; its existing parent is checked.
	 */
	public static Path inside(Path root, Path child) throws IOException {
		Path realRoot = root.toRealPath();
		Path resolved = realRoot.resolve(child).normalize();
		if (!resolved.startsWith(realRoot)) {
			throw new IOException("Path escapes its folder: " + child);
		}
		Path existing = resolved;
		while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
			existing = existing.getParent();
		}
		if (existing == null || !existing.toRealPath().startsWith(realRoot)) {
			throw new IOException("Path escapes its folder: " + child);
		}
		return resolved;
	}

	/** True if both paths are on the same file system root (drive on Windows). */
	public static boolean sameRoot(Path a, Path b) {
		Path ra = a.toAbsolutePath().getRoot();
		Path rb = b.toAbsolutePath().getRoot();
		return ra != null && rb != null && ra.toString().equalsIgnoreCase(rb.toString());
	}
}
