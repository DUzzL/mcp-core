package io.github.duzzl.mcpcore.text;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;

/** Describes file errors for the model without absolute paths, which file system exceptions carry in their message. */
public final class IoErrors {
	private IoErrors() {
	}

	/** Short reason plus the file name (never its folder). */
	public static String reason(IOException e) {
		String kind;
		if (e instanceof NoSuchFileException) {
			kind = "not found";
		} else if (e instanceof AccessDeniedException) {
			kind = "access denied";
		} else if (e instanceof FileAlreadyExistsException) {
			kind = "already exists";
		} else if (e instanceof NotDirectoryException) {
			kind = "not a folder";
		} else if (e instanceof DirectoryNotEmptyException) {
			kind = "folder not empty";
		} else if (e instanceof FileSystemException fs) {
			kind = fs.getReason() == null ? "file system error" : fs.getReason();
		} else {
			kind = e.getMessage() == null ? e.getClass().getSimpleName() : PathScrubber.scrub(e.getMessage());
		}
		if (e instanceof FileSystemException fs && fs.getFile() != null) {
			String file = fs.getFile().replace('\\', '/');
			String last = file.substring(file.lastIndexOf('/') + 1);
			return kind + (last.isEmpty() ? "" : " ('" + last + "')");
		}
		return kind;
	}
}
