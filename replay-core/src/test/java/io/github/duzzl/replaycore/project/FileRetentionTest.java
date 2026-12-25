package io.github.duzzl.replaycore.project;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FileRetentionTest {
	@TempDir
	Path dir;

	@Test
	void keepsOnlyTheNewestFiles() throws IOException {
		Path vision = Files.createDirectories(dir.resolve("vision"));
		for (int i = 0; i < 5; i++) {
			Path file = Files.writeString(vision.resolve("shot-" + i + ".jpg"), "x");
			Files.setLastModifiedTime(file, FileTime.fromMillis(1_000_000L + i * 1000));
		}
		Files.createDirectories(vision.resolve("sub"));
		assertEquals(0, FileRetention.keepNewest(vision, 5));
		assertEquals(3, FileRetention.keepNewest(vision, 2));
		assertFalse(Files.exists(vision.resolve("shot-2.jpg")));
		assertTrue(Files.exists(vision.resolve("shot-3.jpg")) && Files.exists(vision.resolve("shot-4.jpg")));
		assertTrue(Files.isDirectory(vision.resolve("sub")), "only regular files count");
		assertEquals(0, FileRetention.keepNewest(dir.resolve("missing"), 1));
	}

	@Test
	void startupEmptiesEveryProjectTmpFolder() throws Exception {
		ProjectStore store = TestReplays.store(dir.resolve("projects"));
		store.create("a");
		store.create("b");
		Path parts = Files.createDirectories(store.projectPath("a", "tmp/render-video"));
		Files.writeString(parts.resolve("clip-1.mp4"), "x");
		Files.writeString(store.projectPath("b", "tmp/mod-trim-1.zip"), "x");
		Path output = Files.writeString(store.projectPath("a", "output/video.mp4"), "keep");
		assertEquals(3, store.clearTemp(), "render-video, its clip, the trim copy");
		assertTrue(Files.isDirectory(store.projectPath("a", "tmp")), "the folder itself stays");
		try (var list = Files.list(store.projectPath("a", "tmp"))) {
			assertEquals(0, list.count());
		}
		assertTrue(Files.exists(output));
	}

	@Test
	void damagedProjectsAreSkippedInListAndStartupCleanup() throws Exception {
		ProjectStore store = TestReplays.store(dir.resolve("projects"));
		for (String name : new String[]{"broken", "good", "moved"}) {
			store.create(name);
			Files.writeString(store.projectPath(name, "tmp/leftover.bin"), "x");
		}
		Files.writeString(store.projectDir("broken").resolve(ProjectStore.PROJECT_FILE), "{\"name\": [");
		Files.move(store.projectDir("moved"), store.projectDir("renamed"));

		assertEquals(List.of("good"), store.list().stream().map(p -> p.name).toList());
		assertEquals(1, store.clearTemp());
		assertFalse(Files.exists(store.projectDir("good").resolve("tmp/leftover.bin")));
		assertTrue(Files.exists(store.projectDir("broken").resolve("tmp/leftover.bin")), "a damaged project stays untouched");
		assertThrows(ProjectException.class, () -> store.get("broken"));
	}

	@Test
	@DisabledOnOs(OS.WINDOWS)
	void oneTmpFolderThatCannotBeCleanedDoesNotStopTheOthers() throws Exception {
		ProjectStore store = TestReplays.store(dir.resolve("projects"));
		store.create("a");
		store.create("b");
		Path outside = Files.createDirectories(dir.resolve("outside"));
		Path kept = Files.writeString(outside.resolve("precious.txt"), "keep");
		Files.delete(store.projectDir("a").resolve("tmp"));
		Files.createSymbolicLink(store.projectDir("a").resolve("tmp"), outside);
		Files.writeString(store.projectPath("b", "tmp/leftover.bin"), "x");

		assertEquals(1, store.clearTemp(), "only b's leftover");
		assertTrue(Files.exists(kept));
	}

	@Test
	@EnabledOnOs(OS.WINDOWS)
	void clearDoesNotFollowJunctions() throws Exception {
		Path outside = Files.createDirectories(dir.resolve("outside/sub"));
		Path kept = Files.writeString(outside.resolve("precious.txt"), "keep");
		Path tmp = Files.createDirectories(dir.resolve("project/tmp"));
		Files.writeString(tmp.resolve("leftover.bin"), "x");
		Path junction = tmp.resolve("j");
		Process mklink = new ProcessBuilder("cmd", "/c", "mklink", "/J", junction.toString(), dir.resolve("outside").toString())
				.redirectErrorStream(true).start();
		assertEquals(0, mklink.waitFor(), new String(mklink.getInputStream().readAllBytes()));
		assertTrue(Files.exists(junction.resolve("sub/precious.txt")), "the junction points outside");

		assertEquals(2, FileRetention.clear(tmp), "the leftover file and the junction itself");
		assertFalse(Files.exists(junction, java.nio.file.LinkOption.NOFOLLOW_LINKS));
		assertTrue(Files.exists(kept), "nothing behind the junction was deleted");

		Files.createDirectories(tmp.resolve("render-x"));
		mklink = new ProcessBuilder("cmd", "/c", "mklink", "/J", tmp.resolve("render-x/j").toString(), dir.resolve("outside").toString())
				.redirectErrorStream(true).start();
		assertEquals(0, mklink.waitFor());
		assertEquals(2, FileRetention.deleteTree(tmp.resolve("render-x")));
		assertTrue(Files.exists(kept));
	}

	@Test
	void deleteTreeRemovesTheFolderAndSkipsMissingOnes() throws IOException {
		Path tree = Files.createDirectories(dir.resolve("a/b"));
		Files.writeString(tree.resolve("f"), "x");
		assertEquals(3, FileRetention.deleteTree(dir.resolve("a")));
		assertFalse(Files.exists(dir.resolve("a")));
		assertEquals(0, FileRetention.deleteTree(dir.resolve("a")));
	}
}
