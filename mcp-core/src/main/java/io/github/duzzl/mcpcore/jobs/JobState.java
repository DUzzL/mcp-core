package io.github.duzzl.mcpcore.jobs;

import java.util.Locale;

public enum JobState {
	QUEUED, RUNNING, SUCCEEDED, FAILED, CANCELLED;

	public boolean isFinished() {
		return this == SUCCEEDED || this == FAILED || this == CANCELLED;
	}

	public String id() {
		return name().toLowerCase(Locale.ROOT);
	}
}
