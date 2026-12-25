package io.github.duzzl.mcpcore.text;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Absolute folders never reach the model. */
class PathScrubberTest {
	@Test
	void replacesRegisteredFoldersLongestFirst(@TempDir Path dir) {
		Path game = dir.resolve("game");
		PathScrubber.hide(game, "<game dir>");
		String text = "Could not open " + game.toAbsolutePath() + "/config/x.bp";
		assertEquals("Could not open <game dir>/config/x.bp", PathScrubber.scrub(text));
		String home = System.getProperty("user.home");
		assertFalse(PathScrubber.scrub("at " + home + "/secret").contains(home));
		assertNull(PathScrubber.scrub(null));
	}
}
