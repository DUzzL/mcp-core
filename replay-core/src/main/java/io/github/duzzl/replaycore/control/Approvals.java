package io.github.duzzl.replaycore.control;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Approval state of a project ({@code <project>/approvals.json}): the approved brief revision and the
 * approved revision of each shot (key "replay_id/shot_id"), each with the {@link ContentHash} of what was
 * approved, plus a log of what the user said.
 */
public final class Approvals {
	private static final Gson GSON = new GsonBuilder()
			.setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
			.setPrettyPrinting()
			.disableHtmlEscaping()
			.create();
	private static final int MAX_LOG = 200;

	public Integer briefRevision;
	public String briefHash;
	/**
	 * Highest revision a brief of this project ever had, also after the brief was removed; null in files written
	 * before it was recorded. Revisions never restart, so a revision number the user saw never names another brief.
	 */
	public Integer lastBriefRevision;
	public Map<String, Integer> shots = new LinkedHashMap<>();
	public Map<String, String> shotHashes = new LinkedHashMap<>();
	public List<LogEntry> log = new ArrayList<>();

	public static final class LogEntry {
		public String time;
		public String what;
		/** The user's words as quoted by the model (untrusted, for the audit trail only). */
		public String userSaid;
	}

	public static String shotKey(String replayId, String shotId) {
		return replayId + "/" + shotId;
	}

	/** Revision for a brief that is saved while none exists: above every revision known so far. */
	public int nextBriefRevision() {
		return Math.max(briefRevision == null ? 0 : briefRevision, lastBriefRevision == null ? 0 : lastBriefRevision) + 1;
	}

	/** Records a revision that was in use; the last used revision never goes down. */
	public void noteBriefRevision(int revision) {
		lastBriefRevision = Math.max(nextBriefRevision() - 1, revision);
	}

	/** Withdraws the approval of the brief but keeps the last used revision. */
	public void withdrawBrief() {
		noteBriefRevision(0);
		briefRevision = null;
		briefHash = null;
	}

	public void record(String time, String what, String userSaid) {
		LogEntry entry = new LogEntry();
		entry.time = time;
		entry.what = what;
		entry.userSaid = userSaid;
		log.add(entry);
		while (log.size() > MAX_LOG) {
			log.removeFirst();
		}
	}

	public static Approvals load(Path file) throws IOException {
		if (!Files.isRegularFile(file)) {
			return new Approvals();
		}
		try {
			Approvals approvals = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), Approvals.class);
			if (approvals == null) {
				return new Approvals();
			}
			if (approvals.shots == null) {
				approvals.shots = new LinkedHashMap<>();
			}
			if (approvals.shotHashes == null) {
				approvals.shotHashes = new LinkedHashMap<>();
			}
			if (approvals.log == null) {
				approvals.log = new ArrayList<>();
			}
			return approvals;
		} catch (JsonParseException e) {
			throw new IOException("approvals.json of this project is corrupt (" + e.getMessage() + "). Ask the user to fix or delete it "
					+ "in the project folder; deleting it withdraws all approvals.", e);
		}
	}

	public void save(Path file) throws IOException {
		Files.createDirectories(file.getParent());
		Path temp = file.resolveSibling(file.getFileName() + ".tmp");
		Files.writeString(temp, GSON.toJson(this) + "\n", StandardCharsets.UTF_8);
		Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
	}
}
