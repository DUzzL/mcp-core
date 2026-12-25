package io.github.duzzl.replaycore.project;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Joins separately rendered clips in order. Video files go through ffmpeg's concat demuxer with stream copy (the
 * clips share one encoding, so nothing is re-encoded); ffmpeg gets an argument list, never a shell. Image
 * sequences (png, exr) are joined by renumbering the frames into one folder.
 */
public final class ClipConcat {
	private static final Pattern FRAME = Pattern.compile("^(\\d{1,9})\\.([a-z0-9]{1,8})$");

	private ClipConcat() {
	}

	/** The ffmpeg arguments; run in the folder of the list file. */
	public static List<String> ffmpegCommand(String ffmpeg, String listFileName, Path output) {
		// "file:" keeps ffmpeg from reading anything in the path as a protocol; -n never overwrites.
		return List.of(ffmpeg, "-hide_banner", "-nostdin", "-n", "-loglevel", "error", "-f", "concat", "-i", listFileName,
				"-c", "copy", "file:" + output.toAbsolutePath());
	}

	/** Concat demuxer list with plain file names relative to the list file (allowed by ffmpeg's default safe mode). */
	public static String listFile(List<String> fileNames) {
		StringBuilder list = new StringBuilder("ffconcat version 1.0\n");
		for (String name : fileNames) {
			if (name.contains("/") || name.contains("\\") || name.contains("\n") || name.contains("\r")) {
				throw new IllegalArgumentException("clip file names must be plain names: " + name);
			}
			list.append("file '").append(name.replace("'", "'\\''")).append("'\n");
		}
		return list.toString();
	}

	/**
	 * Joins video clips that lie in one folder into {@code output} (which must not exist).
	 *
	 * @param configFile the mod's config file as shown to the user, named if ffmpeg cannot be started
	 * @param cancelled  polled while ffmpeg runs; true stops it
	 */
	public static void concatVideos(String ffmpeg, List<Path> clips, Path output, Duration timeout, String configFile,
									BooleanSupplier cancelled)
			throws IOException, InterruptedException {
		if (clips.isEmpty()) {
			throw new IllegalArgumentException("no clips");
		}
		Path dir = clips.getFirst().toAbsolutePath().getParent();
		List<String> names = new ArrayList<>();
		for (Path clip : clips) {
			if (!clip.toAbsolutePath().getParent().equals(dir)) {
				throw new IllegalArgumentException("clips must lie in one folder");
			}
			if (!Files.isRegularFile(clip)) {
				throw new IOException("Clip " + clip.getFileName() + " was not written");
			}
			names.add(clip.getFileName().toString());
		}
		if (Files.exists(output, LinkOption.NOFOLLOW_LINKS)) {
			throw new IOException("Output " + output.getFileName() + " already exists");
		}
		String outName = output.getFileName().toString();
		int dot = outName.lastIndexOf('.');
		String ext = dot >= 0 ? outName.substring(dot) : "";
		Path staged = dir.resolve(".concat-" + UUID.randomUUID() + ext);
		boolean moved = false;
		try {
			Files.writeString(dir.resolve("concat.txt"), listFile(names), StandardCharsets.UTF_8);
			Path log = dir.resolve("concat.log");
			Process process;
			try {
				process = new ProcessBuilder(ffmpegCommand(ffmpeg, "concat.txt", staged)).directory(dir.toFile())
						.redirectErrorStream(true).redirectOutput(log.toFile()).start();
			} catch (IOException e) {
				throw new IOException("ffmpeg could not be started (" + e.getMessage() + "). Install ffmpeg or set paths.ffmpegPath in "
						+ configFile + ".", e);
			}
			long deadline = System.nanoTime() + timeout.toNanos();
			try {
				while (!process.waitFor(200, TimeUnit.MILLISECONDS)) {
					if (cancelled.getAsBoolean()) {
						process.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
						throw new CancellationException("Joining the clips was cancelled");
					}
					if (System.nanoTime() > deadline) {
						process.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
						throw new IOException("ffmpeg did not finish joining the clips within " + timeout.toMinutes() + " minutes");
					}
				}
			} catch (InterruptedException e) {
				process.destroyForcibly();
				throw e;
			}
			if (process.exitValue() != 0 || !Files.isRegularFile(staged, LinkOption.NOFOLLOW_LINKS) || Files.size(staged) == 0) {
				String text = Files.isRegularFile(log) ? new String(Files.readAllBytes(log), StandardCharsets.UTF_8) : "";
				throw new IOException("ffmpeg could not join the clips (exit " + process.exitValue() + "): "
						+ text.substring(Math.max(0, text.length() - 600)).strip());
			}
			if (Files.exists(output, LinkOption.NOFOLLOW_LINKS)) {
				throw new IOException("Output " + output.getFileName() + " already exists");
			}
			Files.move(staged, output);
			moved = true;
		} finally {
			if (!moved) {
				try {
					Files.deleteIfExists(staged);
				} catch (IOException ignored) {
				}
			}
		}
	}

	/**
	 * Moves the numbered frames ({@code 0.png}, {@code 1.png}, ...) of each clip folder, in order, into
	 * {@code outputDir} (which must not exist) with continuous numbers. Returns the number of frames.
	 */
	public static int concatImageSequences(List<Path> clipDirs, Path outputDir) throws IOException {
		if (Files.exists(outputDir)) {
			throw new IOException("Output " + outputDir.getFileName() + " already exists");
		}
		Files.createDirectories(outputDir);
		int next = 0;
		for (Path dir : clipDirs) {
			List<Path> frames = new ArrayList<>();
			try (var files = Files.list(dir)) {
				files.filter(p -> FRAME.matcher(p.getFileName().toString()).matches()).forEach(frames::add);
			}
			frames.sort(Comparator.comparingLong(p -> frameNumber(p)));
			for (Path frame : frames) {
				Matcher matcher = FRAME.matcher(frame.getFileName().toString());
				if (!matcher.matches()) {
					continue;
				}
				Files.move(frame, outputDir.resolve(next + "." + matcher.group(2)));
				next++;
			}
		}
		return next;
	}

	private static long frameNumber(Path frame) {
		Matcher matcher = FRAME.matcher(frame.getFileName().toString());
		return matcher.matches() ? Long.parseLong(matcher.group(1)) : Long.MAX_VALUE;
	}
}
