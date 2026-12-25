package io.github.duzzl.mcpcore;

import com.google.gson.JsonObject;
import io.github.duzzl.mcpcore.jobs.Job;
import io.github.duzzl.mcpcore.jobs.JobManager;
import io.github.duzzl.mcpcore.jobs.JobState;
import io.github.duzzl.mcpcore.tools.Schema;
import io.github.duzzl.mcpcore.tools.ToolResult;

import java.time.Duration;

/**
 * The answer of every tool that starts a job, and of job_status. With {@code wait_seconds} the call blocks until the
 * job has finished or the time is up (or answers at once if too many calls wait already), so a model does not have to
 * poll; an image the job attached (for example a screenshot) is returned in the same answer.
 */
public final class JobReply {
	/** Below the request timeout of common MCP clients (60 s). */
	public static final int MAX_WAIT_SECONDS = 50;

	private JobReply() {
	}

	public static Schema waitProperty() {
		return Schema.number().minimum(0).defaultValue(0)
				.description("Seconds to wait for the job before answering. Values above " + MAX_WAIT_SECONDS
						+ " are clamped to " + MAX_WAIT_SECONDS + " (kept below common 60 s MCP client timeouts). "
						+ "Poll again only while state is \"running\" or \"queued\"; \"succeeded\" means the result is final.");
	}

	public static ToolResult of(JobManager jobs, Job job, JsonObject args) {
		return of(jobs, job, args, null);
	}

	/**
	 * The answer of a tool that runs its work as a job but usually finishes quickly (edits): waits up to
	 * {@code wait_seconds} (default {@code defaultWait}); a finished job answers with its result directly (plus
	 * job_id), a failed one as a tool error, a still running one with its status.
	 */
	public static ToolResult direct(JobManager jobs, Job job, JsonObject args, double defaultWait) {
		JsonObject waitArgs = args.deepCopy();
		if (!waitArgs.has("wait_seconds")) {
			waitArgs.addProperty("wait_seconds", defaultWait);
		}
		ToolResult status = of(jobs, job, waitArgs);
		if (job.state() == JobState.SUCCEEDED && job.result() != null && job.result().isJsonObject()) {
			JsonObject result = job.result().getAsJsonObject().deepCopy();
			// The work is done: job_id is only a reference (job_status shows the same result); nothing to poll.
			if (!result.has("state")) {
				result.addProperty("state", JobState.SUCCEEDED.id());
			}
			result.addProperty("job_id", job.id());
			ToolResult reply = ToolResult.json(result);
			for (Job.AttachedImage image : job.images()) {
				reply.addImage(image.data(), image.mimeType());
			}
			return reply;
		}
		if (job.state() == JobState.FAILED) {
			return ToolResult.error(job.error());
		}
		return status;
	}

	/** @param extra fields added to the answer, or null */
	public static ToolResult of(JobManager jobs, Job job, JsonObject args, JsonObject extra) {
		double wait = args != null && args.has("wait_seconds") ? args.get("wait_seconds").getAsDouble() : 0;
		boolean clamped = wait > MAX_WAIT_SECONDS;
		double effective = clamped ? MAX_WAIT_SECONDS : (Double.isFinite(wait) ? Math.max(0, wait) : 0);
		if (effective > 0 && !job.state().isFinished() && jobs.waiters().tryAcquire()) {
			try {
				job.awaitFinished(Duration.ofMillis(Math.round(effective * 1000)));
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			} finally {
				jobs.waiters().release();
			}
		}
		JsonObject json = job.toJson(jobs.now());
		if (clamped) {
			json.addProperty("wait_clamped_to", MAX_WAIT_SECONDS);
		}
		if (extra != null) {
			extra.entrySet().forEach(entry -> json.add(entry.getKey(), entry.getValue()));
		}
		ToolResult result = ToolResult.json(json);
		if (job.state().isFinished()) {
			for (Job.AttachedImage image : job.images()) {
				result.addImage(image.data(), image.mimeType());
			}
		}
		return result;
	}
}
