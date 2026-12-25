package io.github.duzzl.replaycore.brief;

import io.github.duzzl.replaycore.analysis.SceneBuilder;
import io.github.duzzl.replaycore.shots.Shot;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Plans a brief with one or more replays (one clip each, in brief order). The video duration is split over the
 * clips in proportion to their selected replay time, so all clips run at the same pace; each clip is then planned
 * by the preset. A clip where nothing matches the focus is left out and its share goes to the others. Pure.
 */
public final class ClipPlanner {
	/** A clip's planning input; inputs are in the order of the brief's replays. */
	public record ClipInput(String replayId, PresetPlanner.Context context) {
	}

	public record ClipPlan(String replayId, double durationSeconds, List<Shot> shots, List<String> notes) {
	}

	/** @param notes remarks about the split and left-out clips (per-clip notes are in the clips) */
	public record Result(List<ClipPlan> clips, List<String> notes) {
	}

	/** No clip matches the focus; alternatives per replay ID. */
	public static final class NoMatchException extends Exception {
		private final Map<String, List<SceneBuilder.Scene>> alternatives;

		NoMatchException(String message, Map<String, List<SceneBuilder.Scene>> alternatives) {
			super(message);
			this.alternatives = alternatives;
		}

		public Map<String, List<SceneBuilder.Scene>> alternatives() {
			return alternatives;
		}
	}

	private ClipPlanner() {
	}

	public static Result plan(Brief brief, List<ClipInput> inputs) throws NoMatchException {
		PresetPlanner planner = Presets.get(brief.preset()).planner();
		int count = inputs.size();
		if (count != brief.clips().size()) {
			throw new IllegalArgumentException("one input per brief replay expected");
		}
		boolean[] active = new boolean[count];
		java.util.Arrays.fill(active, true);
		List<String> notes = new ArrayList<>();
		Map<String, List<SceneBuilder.Scene>> alternatives = new LinkedHashMap<>();
		List<String> reasons = new ArrayList<>();
		while (true) {
			double[] durations = split(brief, inputs, active);
			List<ClipPlan> clips = new ArrayList<>();
			boolean dropped = false;
			for (int i = 0; i < count && !dropped; i++) {
				if (!active[i]) {
					continue;
				}
				ClipInput input = inputs.get(i);
				Brief clipBrief = count == 1 ? brief : brief.forClip(i, durations[i]);
				try {
					PresetPlanner.Result result = planner.plan(clipBrief, input.context());
					clips.add(new ClipPlan(input.replayId(), clipBrief.duration(), result.shots(), result.notes()));
				} catch (PresetPlanner.NoMatchException e) {
					active[i] = false;
					dropped = true;
					alternatives.put(input.replayId(), e.alternatives());
					reasons.add(input.replayId() + ": " + e.getMessage());
					if (count > 1) {
						notes.add(input.replayId() + " was left out: " + e.getMessage());
					}
				}
			}
			if (!dropped) {
				if (count > 1) {
					StringBuilder split = new StringBuilder("Duration split by selected replay time:");
					for (ClipPlan clip : clips) {
						split.append(String.format(java.util.Locale.ROOT, " %s %.1f s", clip.replayId(), clip.durationSeconds()));
					}
					notes.addFirst(split + ".");
				}
				return new Result(clips, notes);
			}
			boolean any = false;
			for (boolean a : active) {
				any |= a;
			}
			if (!any) {
				throw new NoMatchException(String.join(" ", reasons), alternatives);
			}
		}
	}

	/** Video seconds per active clip, proportional to the selected replay time, rounded to 0.1 s, summing to the duration. */
	static double[] split(Brief brief, List<ClipInput> inputs, boolean[] active) {
		int count = inputs.size();
		double[] weights = new double[count];
		double total = 0;
		int last = -1;
		for (int i = 0; i < count; i++) {
			if (active[i]) {
				long[] range = PlannerSupport.range(count == 1 ? brief : brief.forClip(i, 1), inputs.get(i).context());
				weights[i] = Math.max(1, range[1] - range[0]);
				total += weights[i];
				last = i;
			}
		}
		double[] durations = new double[count];
		double assigned = 0;
		for (int i = 0; i < count; i++) {
			if (active[i] && i != last) {
				durations[i] = Math.max(1, Math.round(brief.duration() * weights[i] / total * 10) / 10.0);
				assigned += durations[i];
			}
		}
		if (last >= 0) {
			durations[last] = Math.max(1, Math.round((brief.duration() - assigned) * 10) / 10.0);
		}
		return durations;
	}
}
