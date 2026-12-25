package io.github.duzzl.mcpcore.jobs;

import java.util.concurrent.CancellationException;

/**
 * Handle given to a running {@link JobTask} for progress reporting and cooperative cancellation.
 */
public interface JobContext {
	/**
	 * @param fraction progress from 0 to 1 (clamped)
	 * @param message  short English status line, e.g. "Placed 120000/900000 blocks"
	 */
	void progress(double fraction, String message);

	boolean isCancelled();

	/**
	 * Attaches an image (e.g. a screenshot) to the job, replacing any previously attached images, so the tool call
	 * that waits for the job can return it directly. Ignored by contexts that have no job behind them.
	 */
	default void attachImage(byte[] data, String mimeType) {
	}

	/** Appends an image to the job (e.g. multi-pose screenshots). */
	default void addImage(byte[] data, String mimeType) {
		attachImage(data, mimeType);
	}

	/** Throws {@link CancellationException} if cancellation was requested. */
	default void checkCancelled() {
		if (isCancelled()) {
			throw new CancellationException("Job cancelled");
		}
	}
}
