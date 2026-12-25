package io.github.duzzl.mcpcore.jobs;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.github.duzzl.mcpcore.text.IoErrors;
import io.github.duzzl.mcpcore.text.PathScrubber;

import java.time.Duration;
import java.time.Instant;

/**
 * One async job. All state transitions happen under the job's lock; a finished state is never left.
 */
public final class Job implements JobContext {
	private final String id;
	private final String type;
	private final String description;
	private final Instant createdAt;

	private JobState state = JobState.QUEUED;
	private double progress;
	private String message = "Queued";
	private Instant startedAt;
	private Instant finishedAt;
	private JsonElement result;
	private String error;
	private boolean cancelRequested;
	private Thread runner;
	private final java.util.List<AttachedImage> images = new java.util.ArrayList<>();

	/** One image attached to a finished job. */
	public record AttachedImage(byte[] data, String mimeType) {
	}

	Job(String id, String type, String description, Instant createdAt) {
		this.id = id;
		this.type = type;
		this.description = description;
		this.createdAt = createdAt;
	}

	public String id() {
		return id;
	}

	public String type() {
		return type;
	}

	public synchronized JobState state() {
		return state;
	}

	public synchronized double progressValue() {
		return progress;
	}

	public synchronized JsonElement result() {
		return result;
	}

	public synchronized String error() {
		return error;
	}

	synchronized Instant finishedAt() {
		return finishedAt;
	}

	@Override
	public synchronized void progress(double fraction, String message) {
		if (state != JobState.RUNNING) {
			return;
		}
		double clamped = Double.isNaN(fraction) ? progress : Math.max(0, Math.min(1, fraction));
		// Progress never goes backwards; a task may still update the message.
		progress = Math.max(progress, clamped);
		if (message != null) {
			this.message = message;
		}
	}

	@Override
	public synchronized boolean isCancelled() {
		return cancelRequested;
	}

	@Override
	public synchronized void attachImage(byte[] data, String mimeType) {
		images.clear();
		if (data != null) {
			images.add(new AttachedImage(data, mimeType));
		}
	}

	@Override
	public synchronized void addImage(byte[] data, String mimeType) {
		if (data != null) {
			images.add(new AttachedImage(data, mimeType));
		}
	}

	/** First image attached by the task, or null. */
	public synchronized byte[] image() {
		return images.isEmpty() ? null : images.getFirst().data();
	}

	public synchronized String imageMimeType() {
		return images.isEmpty() ? null : images.getFirst().mimeType();
	}

	/** All images attached by the task, in order. */
	public synchronized java.util.List<AttachedImage> images() {
		return java.util.List.copyOf(images);
	}

	/** @return false if the job was cancelled before it could start */
	synchronized boolean markRunning(Instant now, Thread thread) {
		if (state != JobState.QUEUED) {
			return false;
		}
		state = JobState.RUNNING;
		startedAt = now;
		runner = thread;
		message = "Running";
		return true;
	}

	/** The task returned normally, so its result exists (e.g. an edit summary) even if a cancel arrived late. */
	synchronized void finishSucceeded(Instant now, JsonElement value) {
		result = value;
		progress = 1;
		finish(now, JobState.SUCCEEDED, "Done");
	}

	synchronized void finishFailed(Instant now, Throwable cause) {
		if (cancelRequested) {
			finish(now, JobState.CANCELLED, "Cancelled");
			return;
		}
		error = errorText(cause);
		finish(now, JobState.FAILED, "Failed");
	}

	/**
	 * The message for the model. Plain wrappers ({@code new RuntimeException(cause)}, whose message is just
	 * "ClassName: message" of the cause) are skipped so no Java class names leak into errors.
	 */
	public static String errorText(Throwable cause) {
		Throwable shown = cause;
		while (shown.getCause() != null && (shown.getMessage() == null || shown.getMessage().equals(shown.getCause().toString()))) {
			shown = shown.getCause();
		}
		if (shown instanceof java.nio.file.FileSystemException io) {
			// File errors carry absolute paths in their message.
			return "File error: " + IoErrors.reason(io);
		}
		String text = shown.getMessage();
		return text == null || text.isBlank() ? shown.getClass().getSimpleName() : PathScrubber.scrub(text);
	}

	/**
	 * Requests cancellation. A queued job is cancelled immediately; a running job is interrupted and
	 * ends as cancelled when its task returns.
	 *
	 * @return false if the job had already finished
	 */
	synchronized boolean cancel(Instant now) {
		if (state.isFinished()) {
			return false;
		}
		cancelRequested = true;
		if (state == JobState.QUEUED) {
			finish(now, JobState.CANCELLED, "Cancelled before start");
		} else {
			message = "Cancelling";
			if (runner != null) {
				runner.interrupt();
			}
		}
		return true;
	}

	private void finish(Instant now, JobState finalState, String finalMessage) {
		state = finalState;
		message = finalMessage;
		finishedAt = now;
		runner = null;
		notifyAll();
	}

	/** Waits until the job is finished. Intended for tests and shutdown. */
	public synchronized boolean awaitFinished(Duration timeout) throws InterruptedException {
		long deadline = System.nanoTime() + timeout.toNanos();
		while (!state.isFinished()) {
			long remaining = deadline - System.nanoTime();
			if (remaining <= 0) {
				return false;
			}
			wait(Math.max(1, remaining / 1_000_000));
		}
		return true;
	}

	/** Bytes of all attached images. */
	synchronized long imageBytes() {
		long bytes = 0;
		for (AttachedImage image : images) {
			bytes += image.data().length;
		}
		return bytes;
	}

	/** The job for a list: with timestamps, without its result. */
	public synchronized JsonObject toListJson(Instant now) {
		return toJson(now, true, false);
	}

	/** The job as the model sees it: state, progress and result, without timestamps. */
	public synchronized JsonObject toJson(Instant now) {
		return toJson(now, false);
	}

	/** @param timestamps also include created_at, started_at and finished_at (ISO-8601 UTC), for job lists */
	public synchronized JsonObject toJson(Instant now, boolean timestamps) {
		return toJson(now, timestamps, true);
	}

	private JsonObject toJson(Instant now, boolean timestamps, boolean withResult) {
		JsonObject json = new JsonObject();
		json.addProperty("job_id", id);
		json.addProperty("type", type);
		json.addProperty("description", description);
		json.addProperty("state", state.id());
		json.addProperty("progress", Math.round(progress * 1000) / 1000.0);
		json.addProperty("message", message);
		if (timestamps) {
			json.addProperty("created_at", createdAt.truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString());
		}
		if (startedAt != null) {
			if (timestamps) {
				json.addProperty("started_at", startedAt.truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString());
			}
			Instant end = finishedAt != null ? finishedAt : now;
			json.addProperty("elapsed_seconds", Math.round(Duration.between(startedAt, end).toMillis() / 100.0) / 10.0);
		}
		if (finishedAt != null && timestamps) {
			json.addProperty("finished_at", finishedAt.truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString());
		}
		if (result != null && withResult) {
			json.add("result", result.deepCopy());
		}
		if (error != null) {
			json.addProperty("error", error);
		}
		return json;
	}
}
