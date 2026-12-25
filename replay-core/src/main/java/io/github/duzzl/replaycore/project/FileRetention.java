package io.github.duzzl.replaycore.project;

import java.io.IOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Keeps generated files from piling up: stored images are capped per project, and a project's tmp folder (only
 * used while a job runs) is emptied at startup. Symbolic links and junctions are deleted as links, never followed.
 */
public final class FileRetention {
	private FileRetention() {
	}

	/** Deletes the oldest regular files in {@code dir} (not recursive) until at most {@code max} remain. Returns the number deleted. */
	public static int keepNewest(Path dir, int max) throws IOException {
		if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
			return 0;
		}
		record Entry(Path path, FileTime modified) {
		}
		List<Entry> files = new ArrayList<>();
		try (var list = Files.list(dir)) {
			for (Path path : list.toList()) {
				if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
					files.add(new Entry(path, Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS)));
				}
			}
		}
		if (files.size() <= max) {
			return 0;
		}
		files.sort(Comparator.comparing(Entry::modified).thenComparing(e -> e.path().getFileName().toString()));
		int deleted = 0;
		for (Entry entry : files.subList(0, files.size() - max)) {
			if (Files.deleteIfExists(entry.path())) {
				deleted++;
			}
		}
		return deleted;
	}

	/** Deletes everything inside {@code dir} but keeps the folder. Returns the number of entries deleted. */
	public static int clear(Path dir) throws IOException {
		return delete(dir, false);
	}

	/** Deletes {@code dir} and everything inside. Returns the number of entries deleted. */
	public static int deleteTree(Path dir) throws IOException {
		return delete(dir, true);
	}

	/**
	 * Walks without following links. Symbolic links and other reparse points (Windows junctions look like
	 * directories to {@code Files.walk}) are deleted as entries and never entered, and every entry is deleted
	 * only while its parent still resolves to a folder inside {@code dir}.
	 */
	private static int delete(Path dir, boolean includeRoot) throws IOException {
		BasicFileAttributes rootAttributes;
		try {
			rootAttributes = Files.readAttributes(dir, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
		} catch (NoSuchFileException e) {
			return 0;
		}
		if (isLink(rootAttributes)) {
			return includeRoot && removeLink(dir) ? 1 : 0;
		}
		if (!rootAttributes.isDirectory()) {
			return 0;
		}
		Path realRoot = dir.toRealPath();
		int[] deleted = {0};
		Files.walkFileTree(dir, new SimpleFileVisitor<>() {
			@Override
			public FileVisitResult preVisitDirectory(Path path, BasicFileAttributes attributes) throws IOException {
				if (!path.equals(dir) && isLink(attributes)) {
					checkInside(path);
					if (removeLink(path)) {
						deleted[0]++;
					}
					return FileVisitResult.SKIP_SUBTREE;
				}
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult visitFile(Path path, BasicFileAttributes attributes) throws IOException {
				checkInside(path);
				if (Files.deleteIfExists(path)) {
					deleted[0]++;
				}
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult postVisitDirectory(Path path, IOException failure) throws IOException {
				if (failure != null) {
					throw failure;
				}
				if (!path.equals(dir)) {
					checkInside(path);
				} else if (!includeRoot) {
					return FileVisitResult.CONTINUE;
				}
				if (Files.deleteIfExists(path)) {
					deleted[0]++;
				}
				return FileVisitResult.CONTINUE;
			}

			private void checkInside(Path path) throws IOException {
				if (!path.getParent().toRealPath().startsWith(realRoot)) {
					throw new IOException("Refusing to delete " + path + ": it is no longer inside " + dir);
				}
			}
		});
		return deleted[0];
	}

	private static boolean isLink(BasicFileAttributes attributes) {
		return attributes.isSymbolicLink() || attributes.isOther();
	}

	/** Removes a link or junction itself; a reparse-point folder that is not empty (e.g. cloud storage) is left alone. */
	private static boolean removeLink(Path path) throws IOException {
		try {
			return Files.deleteIfExists(path);
		} catch (DirectoryNotEmptyException e) {
			return false;
		}
	}
}
