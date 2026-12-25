package io.github.duzzl.replaycore.brief;

import io.github.duzzl.replaycore.analysis.ReplayAnalysis;
import io.github.duzzl.replaycore.analysis.SceneBuilder;
import io.github.duzzl.replaycore.shots.Shot;
import io.github.duzzl.replaycore.shots.ShotMath;

import java.util.List;
import java.util.Set;

/**
 * Turns a brief into shots (without camera keys; those are computed by ShotMath afterwards). Pure.
 */
public interface PresetPlanner {
	/**
	 * @param replayDurationMs length of the replay
	 * @param scenes           scenes of the analysis, chronological
	 */
	record Context(ReplayAnalysis analysis, List<SceneBuilder.Scene> scenes, long replayDurationMs, ShotMath.ActorPaths paths) {
	}

	/** @param notes English remarks for the model (fallbacks used, achieved duration, ...) */
	record Result(List<Shot> shots, List<String> notes) {
	}

	/** Nothing matches the focus; carries the closest alternatives so the model can adjust the brief. */
	final class NoMatchException extends Exception {
		private final List<SceneBuilder.Scene> alternatives;

		public NoMatchException(String message, List<SceneBuilder.Scene> alternatives) {
			super(message);
			this.alternatives = alternatives;
		}

		public List<SceneBuilder.Scene> alternatives() {
			return alternatives;
		}
	}

	Result plan(Brief brief, Context context) throws NoMatchException;

	/** Top-level brief fields the planner uses although its preset has no default for them. */
	default Set<String> optionalFields() {
		return Set.of();
	}
}
