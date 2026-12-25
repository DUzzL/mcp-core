package io.github.duzzl.replaycore.project;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

/** Replaces files as a whole, so a crash or a second reader never sees a half-written one. */
public final class AtomicFiles {
	/** Windows refuses to replace a file another program (virus scanner, search index, sync client) has open. */
	private static final int ATTEMPTS = 5;
	private static final long RETRY_PAUSE_MS = 50;

	private AtomicFiles() {
	}

	/** Writes UTF-8 text to a temporary file next to {@code file} and moves it into place. Creates the folder. */
	public static void writeString(Path file, String text) throws IOException {
		Path temp = temp(file);
		try {
			Files.writeString(temp, text, StandardCharsets.UTF_8);
			replace(temp, file);
		} finally {
			Files.deleteIfExists(temp);
		}
	}

	/** A new name next to {@code file} (whose folder is created), unique so that two games never write the same one. */
	public static Path temp(Path file) throws IOException {
		Files.createDirectories(file.toAbsolutePath().getParent());
		return file.resolveSibling(file.getFileName() + "." + UUID.randomUUID() + ".tmp");
	}

	/** Moves {@code temp} over {@code file}; atomically where the file system can (some network and cloud drives cannot). */
	public static void replace(Path temp, Path file) throws IOException {
		for (int attempt = 1; ; attempt++) {
			try {
				try {
					Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
				} catch (AtomicMoveNotSupportedException e) {
					Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
				}
				return;
			} catch (AccessDeniedException e) {
				if (attempt >= ATTEMPTS) {
					throw e;
				}
				try {
					Thread.sleep(RETRY_PAUSE_MS * attempt);
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					throw e;
				}
			}
		}
	}
}
