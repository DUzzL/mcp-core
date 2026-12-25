package io.github.duzzl.replaycore.brief;

import io.github.duzzl.replaycore.analysis.SceneBuilder;
import io.github.duzzl.replaycore.shots.Shot;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Highlight Reel and Cinematic: one shot per selected scene in chronological order, lengths fitted to the
 * duration, shot types rotated from allowed_shots so the same type never follows itself.
 */
abstract class SceneSequencePlanner implements PresetPlanner {
	/** Camera speed limit in blocks per second, 0 for none. */
	abstract double maxCameraSpeed();

	@Override
	public Set<String> optionalFields() {
		return Set.of("open_with");
	}

	@Override
	public Result plan(Brief brief, Context context) throws NoMatchException {
		List<SceneBuilder.Scene> selected = PlannerSupport.select(brief, context);
		List<SceneBuilder.Scene> scenes = new ArrayList<>();
		List<Double> lengths = PlannerSupport.lengths(selected, brief.shotLengthMin(), brief.shotLengthMax(), brief.duration(), scenes);
		List<String> notes = new ArrayList<>();
		if (scenes.size() < selected.size()) {
			notes.add((selected.size() - scenes.size()) + " lower-scored scenes were dropped to fit the duration.");
		}
		double speed = brief.timeSpeed() == null ? 1.0 : brief.timeSpeed();
		List<String> allowed = brief.allowedShots();
		if (allowed.isEmpty()) {
			allowed = List.of("orbit", "static");
		}
		List<Shot> shots = new ArrayList<>();
		String previousType = null;
		long[] range = PlannerSupport.range(brief, context);
		long previousEnd = range[0];
		int rotation = 0;
		for (int i = 0; i < scenes.size(); i++) {
			SceneBuilder.Scene scene = scenes.get(i);
			long videoMs = Math.round(lengths.get(i) * 1000);
			long replayLength = Math.max(500, Math.round(videoMs * speed));
			long[] window = PlannerSupport.window(PlannerSupport.focusTime(scene, context.analysis(), range), replayLength, previousEnd,
					range[1]);
			if (window[1] - window[0] < 500) {
				notes.add("Scene " + scene.id() + " was skipped: no replay time left after the previous shot (inside time_range, if one is set).");
				continue;
			}
			long actualVideo = Math.max(500, Math.round((window[1] - window[0]) / speed));
			String actor = PlannerSupport.player(scene, context, window[0], window[1]);
			List<String> candidates = new ArrayList<>();
			if (i == 0 && brief.openWith() != null) {
				candidates.add(brief.openWith());
			}
			for (int k = 0; k < allowed.size(); k++) {
				candidates.add(allowed.get((rotation + k) % allowed.size()));
			}
			candidates.add("orbit");
			candidates.add("static");
			Shot shot = null;
			for (String type : candidates) {
				if (type.equals(previousType) && shots.size() > 0) {
					continue;
				}
				shot = PlannerSupport.shot(type, scene, window[0], window[1], actualVideo, actor, maxCameraSpeed(), brief);
				if (shot != null) {
					break;
				}
			}
			if (shot == null) {
				continue;
			}
			rotation++;
			previousType = shot.type;
			previousEnd = window[1];
			shots.add(shot);
		}
		double total = shots.stream().mapToLong(s -> s.durationMs).sum() / 1000.0;
		notes.add(String.format(Locale.ROOT, "%d shots, %.1f s of video (requested %.1f s).", shots.size(), total, brief.duration()));
		return new Result(shots, notes);
	}
}
