package io.github.duzzl.mcpcore.jobs;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JobManagerTest {
	private static final Duration TIMEOUT = Duration.ofSeconds(10);
	private final List<JobManager> managers = new ArrayList<>();

	private JobManager realManager(int maxActive, int keepFinished) {
		JobManager manager = new JobManager("Test MCP", maxActive, keepFinished);
		managers.add(manager);
		return manager;
	}

	@AfterEach
	void closeManagers() {
		managers.forEach(JobManager::close);
	}

	@Test
	void imagesOfOldJobsAreDroppedWhenTheyTakeTooMuchMemory() throws Exception {
		JobManager manager = realManager(4, 50);
		byte[] image = new byte[(int) (JobManager.MAX_IMAGE_BYTES / 2)];
		Job withoutImage = manager.submit("test", "no image", job -> new JsonObject());
		assertTrue(withoutImage.awaitFinished(TIMEOUT));
		List<Job> withImage = new ArrayList<>();
		for (int i = 0; i < 3; i++) {
			Job job = manager.submit("test", "image", context -> {
				context.addImage(image, "image/png");
				return new JsonObject();
			});
			assertTrue(job.awaitFinished(TIMEOUT));
			withImage.add(job);
		}
		// Pruning runs right after a job has finished.
		long deadline = System.nanoTime() + TIMEOUT.toNanos();
		while (manager.get(withImage.getFirst().id()).isPresent() && System.nanoTime() < deadline) {
			Thread.sleep(5);
		}
		assertTrue(manager.get(withImage.getFirst().id()).isEmpty(), "the oldest images are dropped");
		assertTrue(manager.get(withImage.get(1).id()).isPresent());
		assertTrue(manager.get(withImage.get(2).id()).isPresent());
		assertTrue(manager.get(withoutImage.id()).isPresent(), "a job without images is kept");
	}

	@Test
	void listEntriesHaveNoResult() throws Exception {
		JobManager manager = realManager(4, 50);
		Job job = manager.submit("test", "with result", context -> new JsonPrimitive("value"));
		assertTrue(job.awaitFinished(TIMEOUT));
		assertFalse(job.toListJson(manager.now()).has("result"));
		assertTrue(job.toListJson(manager.now()).has("created_at"));
		assertTrue(job.toJson(manager.now()).has("result"));
	}

	/** Holds submitted tasks until run manually, so queued states can be tested deterministically. */
	private static final class ManualExecutor extends AbstractExecutorService {
		final List<Runnable> pending = new ArrayList<>();
		boolean shutdown;

		@Override
		public void execute(Runnable command) {
			pending.add(command);
		}

		void runAll() {
			List<Runnable> copy = new ArrayList<>(pending);
			pending.clear();
			copy.forEach(Runnable::run);
		}

		@Override
		public void shutdown() {
			shutdown = true;
		}

		@Override
		public List<Runnable> shutdownNow() {
			shutdown = true;
			return pending;
		}

		@Override
		public boolean isShutdown() {
			return shutdown;
		}

		@Override
		public boolean isTerminated() {
			return shutdown;
		}

		@Override
		public boolean awaitTermination(long timeout, TimeUnit unit) {
			return true;
		}
	}

	@Test
	void successfulJobReportsProgressAndResult() throws Exception {
		JobManager manager = realManager(4, 10);
		CountDownLatch reported = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		Job job = manager.submit("test", "demo", context -> {
			context.progress(0.4, "Step 2 of 5");
			context.progress(0.2, null);
			reported.countDown();
			release.await();
			return new JsonPrimitive("done");
		});

		assertTrue(reported.await(10, TimeUnit.SECONDS));
		JsonObject running = job.toJson(manager.now());
		assertEquals("running", running.get("state").getAsString());
		assertEquals(0.4, running.get("progress").getAsDouble(), "progress never goes backwards");
		assertEquals("Step 2 of 5", running.get("message").getAsString());

		release.countDown();
		assertTrue(job.awaitFinished(TIMEOUT));
		JsonObject finished = job.toJson(manager.now());
		assertEquals("succeeded", finished.get("state").getAsString());
		assertEquals(1.0, finished.get("progress").getAsDouble());
		assertEquals("done", finished.get("result").getAsString());
		assertFalse(finished.has("finished_at"), "timestamps are left out of the answers a model reads");
		assertTrue(finished.has("elapsed_seconds"));
		assertTrue(job.toJson(manager.now(), true).has("finished_at"));
	}

	@Test
	void jobKeepsAnAttachedImage() throws Exception {
		JobManager manager = realManager(4, 10);
		Job job = manager.submit("test", "image", context -> {
			context.attachImage(new byte[]{1, 2, 3}, "image/jpeg");
			return new com.google.gson.JsonPrimitive("done");
		});
		assertTrue(job.awaitFinished(TIMEOUT));
		assertEquals(3, job.image().length);
		assertEquals("image/jpeg", job.imageMimeType());
		assertEquals(1, job.images().size());
		manager.close();
	}

	@Test
	void jobKeepsMultipleAttachedImages() throws Exception {
		JobManager manager = realManager(4, 10);
		Job job = manager.submit("test", "images", context -> {
			context.addImage(new byte[]{1, 2}, "image/jpeg");
			context.addImage(new byte[]{3, 4, 5}, "image/png");
			return new JsonPrimitive("done");
		});
		assertTrue(job.awaitFinished(TIMEOUT));
		assertEquals(2, job.images().size());
		assertEquals(2, job.images().get(0).data().length);
		assertEquals("image/jpeg", job.images().get(0).mimeType());
		assertEquals(3, job.images().get(1).data().length);
		assertEquals("image/png", job.images().get(1).mimeType());
	}

	@Test
	void failingJobKeepsErrorMessage() throws Exception {
		JobManager manager = realManager(4, 10);
		Job job = manager.submit("test", "fails", context -> {
			throw new IllegalArgumentException("Region is corrupt");
		});
		assertTrue(job.awaitFinished(TIMEOUT));
		assertEquals(JobState.FAILED, job.state());
		assertEquals("Region is corrupt", job.error());
	}

	@Test
	void cancellingRunningJobInterruptsIt() throws Exception {
		JobManager manager = realManager(4, 10);
		CountDownLatch started = new CountDownLatch(1);
		Job job = manager.submit("test", "sleeps", context -> {
			started.countDown();
			Thread.sleep(60_000);
			return null;
		});
		assertTrue(started.await(10, TimeUnit.SECONDS));
		assertTrue(manager.cancel(job));
		assertTrue(job.awaitFinished(TIMEOUT));
		assertEquals(JobState.CANCELLED, job.state());
		assertFalse(manager.cancel(job), "already finished");
	}

	@Test
	void cooperativeCancellationViaCheckCancelled() throws Exception {
		JobManager manager = realManager(4, 10);
		CountDownLatch started = new CountDownLatch(1);
		Job job = manager.submit("test", "loops", context -> {
			started.countDown();
			while (true) {
				context.checkCancelled();
				Thread.onSpinWait();
			}
		});
		assertTrue(started.await(10, TimeUnit.SECONDS));
		manager.cancel(job);
		assertTrue(job.awaitFinished(TIMEOUT));
		assertEquals(JobState.CANCELLED, job.state());
		assertEquals(null, job.error(), "cancellation is not reported as an error");
	}

	@Test
	void cancelAfterTaskReturnedKeepsSuccess() throws Exception {
		JobManager manager = realManager(4, 10);
		AtomicReference<Job> self = new AtomicReference<>();
		CountDownLatch submitted = new CountDownLatch(1);
		Job job = manager.submit("test", "late cancel", context -> {
			submitted.await();
			// The cancel arrives while the task is wrapping up; its output already exists.
			manager.cancel(self.get());
			Thread.interrupted();
			return new JsonPrimitive("video.mp4");
		});
		self.set(job);
		submitted.countDown();
		assertTrue(job.awaitFinished(TIMEOUT));
		assertEquals(JobState.SUCCEEDED, job.state());
		assertEquals("video.mp4", job.result().getAsString());
	}

	@Test
	void queuedJobIsCancelledImmediatelyAndNeverRuns() throws Exception {
		ManualExecutor executor = new ManualExecutor();
		JobManager manager = new JobManager("Test MCP", 4, 10, executor, Clock.systemUTC());
		boolean[] ran = {false};
		Job job = manager.submit("test", "queued", context -> {
			ran[0] = true;
			return null;
		});
		assertEquals(JobState.QUEUED, job.state());
		assertTrue(manager.cancel(job));
		assertEquals(JobState.CANCELLED, job.state());
		executor.runAll();
		assertFalse(ran[0]);
		assertEquals(JobState.CANCELLED, job.state());
	}

	@Test
	void activeJobLimitIsEnforcedAndFreedByFinishing() throws Exception {
		ManualExecutor executor = new ManualExecutor();
		JobManager manager = new JobManager("Test MCP", 2, 10, executor, Clock.systemUTC());
		manager.submit("test", "a", context -> null);
		Job second = manager.submit("test", "b", context -> null);
		JobLimitException e = assertThrows(JobLimitException.class, () -> manager.submit("test", "c", context -> null));
		assertTrue(e.getMessage().contains("Too many active jobs (2/2)"), e.getMessage());

		manager.cancel(second);
		manager.submit("test", "c", context -> null);
		executor.runAll();
		manager.submit("test", "d", context -> null);
	}

	@Test
	void finishedJobsArePrunedOldestFirst() throws Exception {
		ManualExecutor executor = new ManualExecutor();
		JobManager manager = new JobManager("Test MCP", 10, 2, executor, Clock.systemUTC());
		List<Job> jobs = new ArrayList<>();
		for (int i = 0; i < 4; i++) {
			jobs.add(manager.submit("test", "j" + i, context -> null));
			executor.runAll();
		}
		assertEquals(2, manager.list().size());
		assertTrue(manager.get(jobs.get(0).id()).isEmpty());
		assertTrue(manager.get(jobs.get(3).id()).isPresent());
		assertEquals(jobs.get(3).id(), manager.list().getFirst().id(), "newest first");
	}

	@Test
	void idsAreSequentialAndUnique() throws Exception {
		ManualExecutor executor = new ManualExecutor();
		JobManager manager = new JobManager("Test MCP", 10, 10, executor, Clock.systemUTC());
		assertEquals("job-1", manager.submit("t", "a", c -> null).id());
		assertEquals("job-2", manager.submit("t", "b", c -> null).id());
	}

	@Test
	void closeCancelsRunningJobsAndRejectsNewOnes() throws Exception {
		JobManager manager = new JobManager("Test MCP", 4, 10);
		CountDownLatch started = new CountDownLatch(1);
		Job job = manager.submit("test", "sleeps", context -> {
			started.countDown();
			Thread.sleep(60_000);
			return null;
		});
		assertTrue(started.await(10, TimeUnit.SECONDS));
		manager.close();
		assertTrue(job.awaitFinished(TIMEOUT));
		assertEquals(JobState.CANCELLED, job.state());
		assertThrows(JobLimitException.class, () -> manager.submit("test", "late", c -> null));
	}

	@Test
	void concurrentCancelAndFinishEndInExactlyOneFinalState() throws Exception {
		JobManager manager = realManager(64, 1000);
		for (int i = 0; i < 200; i++) {
			Job job = manager.submit("race", "r" + i, context -> new JsonPrimitive(1));
			manager.cancel(job);
			assertTrue(job.awaitFinished(TIMEOUT));
			JobState state = job.state();
			assertTrue(state == JobState.SUCCEEDED || state == JobState.CANCELLED, state::toString);
			assertFalse(manager.cancel(job));
			assertEquals(state, job.state(), "a finished state never changes");
		}
	}

	@Test
	void errorsNeverShowWrapperClassNames() {
		Exception inner = new java.io.IOException("The world did not load within 3 minutes");
		assertEquals("The world did not load within 3 minutes", Job.errorText(new RuntimeException(new RuntimeException(inner))));
		assertEquals("Render refused: x", Job.errorText(new IllegalStateException("Render refused: x", inner)), "own messages stay");
		assertEquals("NullPointerException", Job.errorText(new NullPointerException()));
	}

	@Test
	void errorsNeverShowAbsolutePaths() {
		// F-4: Java's file exceptions carry the absolute path in their message
		String home = System.getProperty("user.home");
		String text = Job.errorText(new RuntimeException(new java.nio.file.NoSuchFileException(home + "/game/config/some/folder/a.bp")));
		assertEquals("File error: not found ('a.bp')", text);
		String other = Job.errorText(new IllegalStateException("Could not open " + home + "/game/x"));
		assertFalse(other.contains(home), other);
	}
}
