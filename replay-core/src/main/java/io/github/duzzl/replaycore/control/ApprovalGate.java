package io.github.duzzl.replaycore.control;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Decides whether a render may run under the configured control mode. Pure; called inside the render job
 * right before the plan is applied, with the current brief and plan.
 * <ul>
 *   <li>autonomous: always allowed.</li>
 *   <li>confirm_brief: a brief must exist and its current revision must be approved.</li>
 *   <li>confirm_shots: the plan must have shots and every shot's current revision must be approved; if a
 *   brief exists its current revision must be approved too, because the render settings (preset, hidden
 *   things, daytime, output) come from it.</li>
 *   <li>Rendering raw keyframes without a plan is only allowed in autonomous mode.</li>
 * </ul>
 * An approval counts only if both the revision and the content hash recorded at approval time still match,
 * so content that changed without a new revision (or after a revision counter restarted) is not approved.
 */
public final class ApprovalGate {
	/** A shot of the current plan: ID, revision and {@link ContentHash} of what renders. */
	public record ShotRevision(String id, int revision, String hash) {
	}

	/** The current brief: revision and {@link ContentHash} of the brief and the replays it resolves to. */
	public record BriefState(int revision, String hash) {
	}

	private ApprovalGate() {
	}

	/** @return reasons the render is refused; empty if allowed */
	public static List<String> check(ControlMode mode, BriefState brief, List<ShotRevision> shots, String replayId, Approvals approvals) {
		return check(mode, brief, Map.of(replayId, shots), approvals);
	}

	/**
	 * Check for a render of one or more clips.
	 *
	 * @param brief the stored brief, or null if there is none
	 * @param clips shots of each clip's plan, by replay ID in clip order
	 * @return reasons the render is refused; empty if allowed
	 */
	public static List<String> check(ControlMode mode, BriefState brief, Map<String, List<ShotRevision>> clips, Approvals approvals) {
		List<String> missing = new ArrayList<>();
		if (mode == ControlMode.AUTONOMOUS) {
			return missing;
		}
		boolean several = clips.size() > 1;
		clips.forEach((replayId, shots) -> {
			if (shots.isEmpty()) {
				missing.add("There is no shot plan" + (several ? " for " + replayId : "") + ". In control mode '" + mode.id()
						+ "' only an approved plan can be rendered (raw keyframes render only in 'autonomous').");
			}
		});
		boolean needsBrief = mode == ControlMode.CONFIRM_BRIEF || brief != null;
		if (needsBrief) {
			if (brief == null) {
				missing.add("There is no brief. Set one with set_brief and get the user's approval (approve_brief).");
			} else if (!briefApproved(brief, approvals)) {
				boolean sameRevision = approvals.briefRevision != null && approvals.briefRevision == brief.revision();
				missing.add("The brief (revision " + brief.revision() + ") is not approved"
						+ (sameRevision ? " (it or the replays it uses changed after the approval)"
						: approvals.briefRevision == null ? "" : " (approved was revision " + approvals.briefRevision + ")")
						+ ". Show it to the user and call approve_brief only after they agreed.");
			}
		}
		if (mode == ControlMode.CONFIRM_SHOTS) {
			List<String> unapproved = new ArrayList<>();
			clips.forEach((replayId, shots) -> {
				for (ShotRevision shot : shots) {
					String key = Approvals.shotKey(replayId, shot.id());
					Integer approved = approvals.shots.get(key);
					if (approved == null || approved != shot.revision()) {
						unapproved.add((several ? replayId + "/" : "") + shot.id() + " (revision " + shot.revision()
								+ (approved == null ? "" : ", approved " + approved) + ")");
					} else if (!Objects.equals(approvals.shotHashes.get(key), shot.hash())) {
						unapproved.add((several ? replayId + "/" : "") + shot.id() + " (revision " + shot.revision()
								+ ", it or its smooth transition to a neighbouring shot changed after the approval)");
					}
				}
			});
			if (!unapproved.isEmpty()) {
				missing.add("These shots are not approved at their current revision: " + String.join(", ", unapproved)
						+ ". Show them to the user (preview_shot) and call approve_shots only after they agreed.");
			}
		}
		return missing;
	}

	public static boolean briefApproved(BriefState brief, Approvals approvals) {
		return brief != null && approvals.briefRevision != null && approvals.briefRevision == brief.revision()
				&& Objects.equals(approvals.briefHash, brief.hash());
	}

	/** Removes shot approvals that no longer match a shot of the plan (keeps the file small). */
	public static void prune(Approvals approvals, String replayId, Map<String, Integer> currentShots) {
		approvals.shots.keySet().removeIf(key -> key.startsWith(replayId + "/")
				&& !currentShots.containsKey(key.substring(replayId.length() + 1)));
		approvals.shotHashes.keySet().retainAll(approvals.shots.keySet());
	}
}
