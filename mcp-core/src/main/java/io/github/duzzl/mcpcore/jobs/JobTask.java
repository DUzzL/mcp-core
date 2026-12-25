package io.github.duzzl.mcpcore.jobs;

import com.google.gson.JsonElement;

/**
 * Work done by a job. Runs on a job thread, never on the client thread; client-thread work must be
 * scheduled through the integration layer. Implementations should call {@link JobContext#checkCancelled()}
 * regularly and report progress.
 */
@FunctionalInterface
public interface JobTask {
	/** @return result exposed through job_status once the job succeeded (may be null) */
	JsonElement run(JobContext context) throws Exception;
}
