package io.github.duzzl.replaycore.project;

/**
 * A project operation failed for a reason the model can act on (unknown name, invalid ID, I/O problem).
 */
public final class ProjectException extends Exception {
	public ProjectException(String message) {
		super(message);
	}
}
