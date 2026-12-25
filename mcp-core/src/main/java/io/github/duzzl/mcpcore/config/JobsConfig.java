package io.github.duzzl.mcpcore.config;

import java.util.List;

/** The "jobs" section of a mod's config file. */
public final class JobsConfig {
	/** Maximum number of queued or running jobs; further job requests are refused. */
	public int maxActiveJobs = 8;
	/** Finished jobs kept for job_status before the oldest are dropped. */
	public int keepFinishedJobs = 50;

	/** Replaces invalid values with the ones from {@code defaults} and records a warning for each. */
	public void validate(JobsConfig defaults, List<String> warnings) {
		if (maxActiveJobs < 1 || maxActiveJobs > 64) {
			warnings.add("jobs.maxActiveJobs must be between 1 and 64, using " + defaults.maxActiveJobs);
			maxActiveJobs = defaults.maxActiveJobs;
		}
		if (keepFinishedJobs < 1 || keepFinishedJobs > 1000) {
			warnings.add("jobs.keepFinishedJobs must be between 1 and 1000, using " + defaults.keepFinishedJobs);
			keepFinishedJobs = defaults.keepFinishedJobs;
		}
	}
}
