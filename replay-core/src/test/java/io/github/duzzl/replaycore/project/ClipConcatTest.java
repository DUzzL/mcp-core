package io.github.duzzl.replaycore.project;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClipConcatTest {
	@TempDir
	Path dir;

	@Test
	void listFileQuotesNamesAndRejectsPaths() {
		assertEquals("ffconcat version 1.0\nfile 'clip-1.mp4'\nfile 'it'\\''s.mp4'\n", ClipConcat.listFile(List.of("clip-1.mp4", "it's.mp4")));
		assertThrows(IllegalArgumentException.class, () -> ClipConcat.listFile(List.of("../x.mp4")));
		assertThrows(IllegalArgumentException.class, () -> ClipConcat.listFile(List.of("a\nfile 'b.mp4'")));
	}

	@Test
	void ffmpegGetsAnArgumentListWithoutOverwrite() {
		List<String> command = ClipConcat.ffmpegCommand("C:/ff mpeg/ffmpeg.exe", "concat.txt", dir.resolve("out put.mp4"));
		assertEquals("C:/ff mpeg/ffmpeg.exe", command.getFirst());
		assertTrue(command.contains("-n") && command.contains("-nostdin"));
		assertEquals(List.of("-f", "concat", "-i", "concat.txt", "-c", "copy"), command.subList(6, 12));
		assertEquals("file:" + dir.resolve("out put.mp4").toAbsolutePath(), command.getLast());
	}

	@Test
	void imageSequencesAreRenumberedInClipOrder() throws IOException {
		Path a = Files.createDirectories(dir.resolve("clip-1"));
		Path b = Files.createDirectories(dir.resolve("clip-2"));
		for (int i = 0; i < 12; i++) {
			Files.writeString(a.resolve(i + ".png"), "a" + i);
		}
		Files.writeString(a.resolve("notes.txt"), "ignored");
		for (int i = 0; i < 3; i++) {
			Files.writeString(b.resolve(i + ".png"), "b" + i);
		}
		Path out = dir.resolve("video");
		assertEquals(15, ClipConcat.concatImageSequences(List.of(a, b), out));
		assertEquals("a10", Files.readString(out.resolve("10.png")), "numeric, not lexical order");
		assertEquals("a11", Files.readString(out.resolve("11.png")));
		assertEquals("b0", Files.readString(out.resolve("12.png")));
		assertEquals("b2", Files.readString(out.resolve("14.png")));
		assertFalse(Files.exists(out.resolve("notes.txt")));
		assertThrows(IOException.class, () -> ClipConcat.concatImageSequences(List.of(a), out), "never overwrites");
	}

	/** Opt-in: {@code ./gradlew test --tests '*ClipConcatTest' -Dreplaycore.ffmpeg=<path to ffmpeg>}. */
	@Test
	void joinsRealVideoClipsWithoutReencoding() throws Exception {
		String ffmpeg = System.getProperty("replaycore.ffmpeg");
		org.junit.jupiter.api.Assumptions.assumeTrue(ffmpeg != null && !ffmpeg.isBlank(), "set -Dreplaycore.ffmpeg to run");
		Path parts = Files.createDirectories(dir.resolve("parts it's"));
		for (int i = 1; i <= 2; i++) {
			Process make = new ProcessBuilder(ffmpeg, "-hide_banner", "-loglevel", "error", "-f", "lavfi", "-i",
					"testsrc=size=320x180:rate=10:duration=" + i, "-c:v", "libx264", "-pix_fmt", "yuv420p",
					parts.resolve("clip-" + i + ".mp4").toString()).redirectErrorStream(true).start();
			assertEquals(0, make.waitFor(), new String(make.getInputStream().readAllBytes()));
		}
		Path output = dir.resolve("out put.mp4");
		ClipConcat.concatVideos(ffmpeg, List.of(parts.resolve("clip-1.mp4"), parts.resolve("clip-2.mp4")), output,
				Duration.ofMinutes(1), "config/test.json", () -> false);
		Process probe = new ProcessBuilder(ffmpeg, "-hide_banner", "-i", output.toString()).redirectErrorStream(true).start();
		String info = new String(probe.getInputStream().readAllBytes());
		probe.waitFor();
		assertTrue(info.contains("Duration: 00:00:03.0"), info);
		assertThrows(IOException.class, () -> ClipConcat.concatVideos(ffmpeg, List.of(parts.resolve("clip-1.mp4")), output,
				Duration.ofMinutes(1), "config/test.json", () -> false), "never overwrites");
	}

	@Test
	void missingFfmpegIsAClearError() throws IOException {
		Path clip = Files.writeString(dir.resolve("clip-1.mp4"), "x");
		IOException e = assertThrows(IOException.class, () -> ClipConcat.concatVideos(dir.resolve("no-ffmpeg.exe").toString(),
				List.of(clip), dir.resolve("out.mp4"), Duration.ofSeconds(5), "config/test.json", () -> false));
		assertTrue(e.getMessage().contains("ffmpeg could not be started"), e.getMessage());
		assertTrue(e.getMessage().contains("paths.ffmpegPath in config/test.json"), e.getMessage());
		assertThrows(IOException.class, () -> ClipConcat.concatVideos("ffmpeg", List.of(dir.resolve("clip-2.mp4")),
				dir.resolve("out.mp4"), Duration.ofSeconds(5), "config/test.json", () -> false), "unwritten clip");
	}

	@Test
	void doesNotDeletePreExistingFileOrDanglingSymlinkOnFailure() throws Exception {
		Path clip = Files.writeString(dir.resolve("clip-1.mp4"), "x");
		Path existing = Files.writeString(dir.resolve("existing.mp4"), "keep-me");
		assertThrows(IOException.class, () -> ClipConcat.concatVideos(dir.resolve("no-ffmpeg.exe").toString(),
				List.of(clip), existing, Duration.ofSeconds(5), "config/test.json", () -> false));
		assertEquals("keep-me", Files.readString(existing));

		Path link = dir.resolve("dangling.mp4");
		Path target = dir.resolve("missing-target.mp4");
		try {
			Files.createSymbolicLink(link, target);
		} catch (UnsupportedOperationException | SecurityException | IOException e) {
			return;
		}
		assertThrows(IOException.class, () -> ClipConcat.concatVideos(dir.resolve("no-ffmpeg.exe").toString(),
				List.of(clip), link, Duration.ofSeconds(5), "config/test.json", () -> false));
		assertTrue(Files.isSymbolicLink(link));
		assertFalse(Files.exists(target));
	}
}
