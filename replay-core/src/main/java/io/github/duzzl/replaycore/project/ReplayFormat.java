package io.github.duzzl.replaycore.project;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;

/** What {@link ProjectStore} needs to know about the replay files of one replay mod. */
public interface ReplayFormat {
	/** File extension of working copies with the dot, e.g. {@code .zip}. */
	String extension();

	/**
	 * Checks a fresh copy of an original replay and prepares it as a working copy, before it gets its final name. May
	 * change the copy, never the original.
	 *
	 * @return the IDs of the original and of the copy, or null if the format has none
	 * @throws IOException if the file is not a replay that may be opened; the copy is then deleted
	 */
	Identity adopt(Path copy) throws IOException;

	/** The ID inside a replay made by this mod (e.g. a trimmed copy), or null if the format has none. */
	UUID uuidOf(Path replay) throws IOException;

	/** @param original ID of the replay that was copied; {@code copy} is the new ID of the working copy */
	record Identity(UUID original, UUID copy) {
	}
}
