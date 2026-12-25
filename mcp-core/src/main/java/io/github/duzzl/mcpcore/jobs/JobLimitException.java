package io.github.duzzl.mcpcore.jobs;

/**
 * Thrown when too many jobs are queued or running.
 */
public final class JobLimitException extends Exception {
	public JobLimitException(String message) {
		super(message);
	}
}
