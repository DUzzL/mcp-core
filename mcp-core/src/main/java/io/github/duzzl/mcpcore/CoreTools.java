package io.github.duzzl.mcpcore;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.duzzl.mcpcore.jobs.Job;
import io.github.duzzl.mcpcore.jobs.JobLimitException;
import io.github.duzzl.mcpcore.jobs.JobManager;
import io.github.duzzl.mcpcore.jsonrpc.JsonRpc;
import io.github.duzzl.mcpcore.tools.Schema;
import io.github.duzzl.mcpcore.tools.Tool;
import io.github.duzzl.mcpcore.tools.ToolException;
import io.github.duzzl.mcpcore.tools.ToolResult;

import java.time.Instant;
import java.util.function.Supplier;

/**
 * Tools and resources every mod has: server info and the job system.
 */
public final class CoreTools {
	private static final String JOB_ID_PATTERN = "^job-[0-9]{1,18}$";

	private CoreTools() {
	}

	/**
	 * Mod-specific parts of the tool descriptions.
	 *
	 * @param scheme     scheme of the mod's resource URIs, e.g. "flashbackmcp"
	 * @param serverInfo complete description of server_info
	 * @param jobKinds   what runs as a job, e.g. " (analysis, preview, render)", or ""
	 * @param jobImages  added to the wait_seconds hint of job_status, e.g. "; a job's image comes with its result", or ""
	 */
	public record Texts(String scheme, String serverInfo, String jobKinds, String jobImages) {
	}

	/**
	 * @param serverInfo  produces the server_info payload (versions, endpoint, conventions)
	 * @param diagnostics also register test_job (the full tool profile)
	 */
	public static void register(McpRegistry registry, JobManager jobs, Texts texts, Supplier<JsonObject> serverInfo, boolean diagnostics) {
		registry.tool(new Tool("server_info", "Server info",
				texts.serverInfo(),
				Schema.object().build(), true,
				args -> ToolResult.json(serverInfo.get())));

		registry.tool(new Tool("list_jobs", "List jobs",
				"Lists async jobs" + texts.jobKinds() + ", newest first, with state (queued, running, succeeded, "
						+ "failed, cancelled), progress from 0 to 1 and a status message. Finished jobs are kept for a limited "
						+ "time only. Use job_status for the full result of one job.",
				Schema.object()
						.property("include_finished", Schema.bool().defaultValue(true)
								.description("Also list succeeded, failed and cancelled jobs. Default true."))
						.build(), true,
				args -> {
					boolean includeFinished = !args.has("include_finished") || args.get("include_finished").getAsBoolean();
					Instant now = jobs.now();
					JsonArray list = new JsonArray();
					for (Job job : jobs.list()) {
						if (includeFinished || !job.state().isFinished()) {
							JsonObject json = job.toJson(now, true);
							json.remove("result");
							list.add(json);
						}
					}
					JsonObject result = new JsonObject();
					result.add("jobs", list);
					return ToolResult.json(result);
				}));

		registry.tool(new Tool("job_status", "Job status",
				"Returns the state of one job: state (queued, running, succeeded, failed, cancelled), progress from 0 to 1, "
						+ "message, elapsed_seconds, and 'result' once succeeded or 'error' once failed. Pass wait_seconds to "
						+ "wait for the job instead of polling" + texts.jobImages() + ".",
				Schema.object()
						.property("job_id", Schema.string().pattern(JOB_ID_PATTERN).description("Job ID as returned when the job was started, e.g. \"job-3\"."))
						.property("wait_seconds", JobReply.waitProperty())
						.required("job_id")
						.build(), true,
				args -> JobReply.of(jobs, requireJob(jobs, args.get("job_id").getAsString()), args)));

		registry.tool(new Tool("cancel_job", "Cancel job",
				"Requests cancellation of a queued or running job. Queued jobs stop immediately; running jobs stop at the next "
						+ "safe point, so poll job_status until the state is cancelled. Cancelling a finished job does nothing.",
				Schema.object()
						.property("job_id", Schema.string().pattern(JOB_ID_PATTERN).description("Job ID, e.g. \"job-3\"."))
						.required("job_id")
						.build(), false,
				args -> {
					Job job = requireJob(jobs, args.get("job_id").getAsString());
					boolean issued = jobs.cancel(job);
					JsonObject result = job.toJson(jobs.now());
					result.addProperty("cancel_requested", issued);
					if (!issued) {
						result.addProperty("note", "Job had already finished; nothing was cancelled.");
					}
					return ToolResult.json(result);
				}));

		if (diagnostics) {
			registerTestJob(registry, jobs);
		}
		registerJobsResource(registry, jobs, texts.scheme() + "://jobs");
	}

	private static void registerTestJob(McpRegistry registry, JobManager jobs) {
		registry.tool(new Tool("test_job", "Test job",
				"Starts a harmless test job that only waits, reporting progress every 0.5 seconds. Use it to check that "
						+ "job_status and cancel_job work with your client. Returns the job_id immediately.",
				Schema.object()
						.property("seconds", Schema.number().minimum(0).maximum(60).defaultValue(5)
								.description("How long the job runs, in seconds (0 to 60). Default 5."))
						.property("wait_seconds", JobReply.waitProperty())
						.build(), false,
				args -> {
					double seconds = args.has("seconds") ? args.get("seconds").getAsDouble() : 5;
					Job job;
					try {
						job = jobs.submit("test", "Test job waiting " + seconds + " s", context -> {
							long totalMs = Math.round(seconds * 1000);
							long start = System.nanoTime();
							while (true) {
								context.checkCancelled();
								long elapsedMs = (System.nanoTime() - start) / 1_000_000;
								if (elapsedMs >= totalMs) {
									break;
								}
								context.progress(totalMs == 0 ? 1 : (double) elapsedMs / totalMs,
										"Waited " + elapsedMs / 1000.0 + " of " + seconds + " s");
								Thread.sleep(Math.min(500, totalMs - elapsedMs));
							}
							JsonObject result = new JsonObject();
							result.addProperty("waited_seconds", seconds);
							return result;
						});
					} catch (JobLimitException e) {
						throw new ToolException(e.getMessage());
					}
					return JobReply.of(jobs, job, args);
				}));
	}

	private static void registerJobsResource(McpRegistry registry, JobManager jobs, String uri) {
		registry.resource(new Resource(uri, "jobs", "Job list",
				"All known async jobs, newest first, as JSON (same fields as job_status without results).",
				"application/json",
				() -> {
					Instant now = jobs.now();
					JsonArray list = new JsonArray();
					for (Job job : jobs.list()) {
						JsonObject json = job.toJson(now, true);
						json.remove("result");
						list.add(json);
					}
					JsonObject result = new JsonObject();
					result.add("jobs", list);
					return JsonRpc.GSON.toJson(result);
				}));
	}

	private static Job requireJob(JobManager jobs, String id) throws ToolException {
		return jobs.get(id).orElseThrow(() -> unknownJob(id));
	}

	private static ToolException unknownJob(String id) {
		return new ToolException("Unknown job_id '" + id + "'. It may never have existed or was dropped after finishing; "
				+ "use list_jobs to see known jobs.");
	}
}
