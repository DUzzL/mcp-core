package io.github.duzzl.replaycore.project;

import io.github.duzzl.mcpcore.jobs.Job;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Working copies currently read or written by a background job (e.g. analysis, trim). Opening such a copy is
 * refused, so it is never replaced, rewritten or deleted while a job uses it (on Windows that fails while another
 * reader holds the file).
 * A file counts as busy exactly while its job is unfinished, so cancelled or failed jobs never leave it locked.
 */
public final class BusyFiles {
	private static final Object STARTING = new Object();
	private static final Object HELD = new Object();
	private final Map<Path, Object> busy = new ConcurrentHashMap<>();

	/**
	 * Marks the file busy and starts the job. Returns null without starting anything if the file is already busy.
	 */
	public <E extends Exception> Job start(Path file, JobStarter<E> starter) throws E {
		Path key = key(file);
		synchronized (busy) {
			if (isBusy(file)) {
				return null;
			}
			busy.put(key, STARTING);
		}
		try {
			Job job = starter.start();
			busy.put(key, job);
			return job;
		} catch (Exception | Error e) {
			busy.remove(key);
			throw e;
		}
	}

	@FunctionalInterface
	public interface JobStarter<E extends Exception> {
		Job start() throws E;
	}

	/**
	 * Marks the file busy for work inside a job that is already running (released with {@link #release}). Returns
	 * false if the file is busy.
	 */
	public boolean tryHold(Path file) {
		synchronized (busy) {
			if (isBusy(file)) {
				return false;
			}
			busy.put(key(file), HELD);
			return true;
		}
	}

	public void release(Path file) {
		busy.remove(key(file), HELD);
	}

	public boolean isBusy(Path file) {
		Object value = busy.get(key(file));
		if (value == null) {
			return false;
		}
		return !(value instanceof Job job) || !job.state().isFinished();
	}

	private static Path key(Path file) {
		return file.toAbsolutePath().normalize();
	}
}
