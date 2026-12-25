package io.github.duzzl.mcpcore.jobs;

import com.google.gson.JsonElement;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Runs long operations as jobs with IDs, progress and cancellation. The number of queued plus running
 * jobs is bounded; finished jobs are kept for status queries up to a limit (number of jobs and size of their images),
 * oldest dropped first.
 */
public final class JobManager implements AutoCloseable {
	/** See {@link #waiters()}. */
	private static final int MAX_WAITERS = 4;
	/** Images of finished jobs kept in memory, all jobs together. The newest finished job is always kept. */
	static final long MAX_IMAGE_BYTES = 128L << 20;

	private final Logger logger;
	private final Semaphore waiters = new Semaphore(MAX_WAITERS);
	private final int maxActiveJobs;
	private final int keepFinishedJobs;
	private final ExecutorService executor;
	private final Clock clock;
	private final Map<String, Job> jobs = new LinkedHashMap<>();
	private long nextId = 1;
	private boolean closed;

	/** @param name mod name for the log and thread names, e.g. "Flashback MCP" */
	public JobManager(String name, int maxActiveJobs, int keepFinishedJobs) {
		this(name, maxActiveJobs, keepFinishedJobs, Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name(name + " job ", 1).factory()),
				Clock.systemUTC());
	}

	public JobManager(String name, int maxActiveJobs, int keepFinishedJobs, ExecutorService executor, Clock clock) {
		this.logger = LoggerFactory.getLogger(name);
		this.maxActiveJobs = maxActiveJobs;
		this.keepFinishedJobs = keepFinishedJobs;
		this.executor = executor;
		this.clock = clock;
	}

	/**
	 * @param type        short machine name, e.g. "edit", "test"
	 * @param description one English line shown in job_status
	 */
	public Job submit(String type, String description, JobTask task) throws JobLimitException {
		Job job;
		synchronized (this) {
			if (closed) {
				throw new JobLimitException("Job system is shut down");
			}
			long active = jobs.values().stream().filter(j -> !j.state().isFinished()).count();
			if (active >= maxActiveJobs) {
				throw new JobLimitException("Too many active jobs (" + active + "/" + maxActiveJobs
						+ "). Wait for running jobs to finish or cancel one with cancel_job.");
			}
			job = new Job("job-" + nextId++, type, description, clock.instant());
			jobs.put(job.id(), job);
		}
		try {
			executor.execute(() -> execute(job, task));
		} catch (RejectedExecutionException e) {
			job.cancel(clock.instant());
			throw new JobLimitException("Job system is shut down");
		}
		return job;
	}

	private void execute(Job job, JobTask task) {
		if (!job.markRunning(clock.instant(), Thread.currentThread())) {
			prune();
			return;
		}
		try {
			JsonElement result = task.run(job);
			job.finishSucceeded(clock.instant(), result);
		} catch (CancellationException | InterruptedException e) {
			job.finishFailed(clock.instant(), e);
		} catch (Throwable t) {
			if (!job.isCancelled()) {
				logger.warn("Job {} ({}) failed", job.id(), job.type(), t);
			}
			job.finishFailed(clock.instant(), t);
		} finally {
			// Clear a pending interrupt so it cannot leak into whatever runs next on this thread.
			Thread.interrupted();
			prune();
		}
	}

	public synchronized Optional<Job> get(String id) {
		return Optional.ofNullable(jobs.get(id));
	}

	/** All known jobs, newest first. */
	public synchronized List<Job> list() {
		List<Job> list = new ArrayList<>(jobs.values());
		Collections.reverse(list);
		return list;
	}

	/**
	 * @return whether a cancel was issued (false if the job had already finished)
	 */
	public boolean cancel(Job job) {
		boolean cancelled = job.cancel(clock.instant());
		prune();
		return cancelled;
	}

	/**
	 * Permits for calls that wait for a job. Waiting holds one of the server's request workers; some must stay free
	 * for job_status and cancel_job.
	 */
	public Semaphore waiters() {
		return waiters;
	}

	public Instant now() {
		return clock.instant();
	}

	private synchronized void prune() {
		List<Job> finished = jobs.values().stream()
				.filter(j -> j.state().isFinished())
				.sorted(Comparator.comparing(Job::finishedAt))
				.toList();
		int excess = finished.size() - keepFinishedJobs;
		for (int i = 0; i < excess; i++) {
			jobs.remove(finished.get(i).id());
		}
		long imageBytes = 0;
		for (int i = finished.size() - 1; i >= Math.max(0, excess); i--) {
			long bytes = finished.get(i).imageBytes();
			imageBytes += bytes;
			// Dropping a job without images would not free anything.
			if (bytes > 0 && imageBytes > MAX_IMAGE_BYTES && i < finished.size() - 1) {
				jobs.remove(finished.get(i).id());
			}
		}
	}

	/** Cancels all jobs and stops the executor. */
	@Override
	public void close() {
		List<Job> all;
		synchronized (this) {
			closed = true;
			all = new ArrayList<>(jobs.values());
		}
		Instant now = clock.instant();
		for (Job job : all) {
			job.cancel(now);
		}
		executor.shutdown();
		try {
			if (!executor.awaitTermination(Duration.ofSeconds(5).toMillis(), TimeUnit.MILLISECONDS)) {
				executor.shutdownNow();
			}
		} catch (InterruptedException e) {
			executor.shutdownNow();
			Thread.currentThread().interrupt();
		}
	}
}
