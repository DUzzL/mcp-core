package io.github.duzzl.replaycore.brief;

import io.github.duzzl.replaycore.analysis.ReplayAnalysis;
import io.github.duzzl.replaycore.analysis.SceneBuilder;
import io.github.duzzl.replaycore.shots.Shot;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * PvP Montage: combat scenes only (optionally only those with the given players), follow/over-shoulder shots,
 * and slow motion around kills (or the other events of slow_motion.on) as a separate shot over continuous replay time.
 * time_speed is the speed of every shot that is not slow motion.
 */
final class PvpMontagePlanner implements PresetPlanner {
	private record Group(SceneBuilder.Scene scene, List<Shot> shots) {
		long videoMs() {
			return shots.stream().mapToLong(s -> s.durationMs).sum();
		}
	}

	@Override
	public Result plan(Brief brief, Context context) throws NoMatchException {
		List<SceneBuilder.Scene> scenes = PlannerSupport.select(brief, context);
		List<String> actors = PlannerSupport.actorIds(brief.focusActors(), context.analysis());
		double speed = brief.timeSpeed() == null ? 1.0 : brief.timeSpeed();
		double factor = brief.slowMotionFactor();
		double[] window = brief.slowMotionWindow();
		double min = brief.shotLengthMin();
		double max = brief.shotLengthMax();
		List<String> allowed = brief.allowedShots().isEmpty() ? List.of("follow", "orbit") : brief.allowedShots();

		List<Group> groups = new ArrayList<>();
		long[] range = PlannerSupport.range(brief, context);
		long previousEnd = range[0];
		String previousType = null;
		int rotation = 0;
		for (SceneBuilder.Scene scene : scenes) {
			List<Shot> shots = new ArrayList<>();
			ReplayAnalysis.Event event = slowMotionEvent(scene, context.analysis(), brief.slowMotionOn(), actors, range);
			if (event != null) {
				long slowStart = Math.max(previousEnd, event.timeMs + Math.round(window[0] * 1000));
				long slowEnd = Math.min(range[1], event.timeMs + Math.round(window[1] * 1000));
				long preStart = Math.max(previousEnd, slowStart - Math.round(max * 1000 * speed));
				long preVideo = Math.round((slowStart - preStart) / speed);
				if (preVideo >= Math.round(min * 1000)) {
					Shot pre = pick(allowed, rotation++, previousType, scene, preStart, slowStart, preVideo, context, event.actor, brief);
					if (pre != null) {
						shots.add(pre);
						previousType = pre.type;
					}
				}
				if (slowEnd - slowStart >= 300) {
					long slowVideo = Math.round((slowEnd - slowStart) / factor);
					Shot slow = pick(List.of("follow", "orbit"), 0, null, scene, slowStart, slowEnd, slowVideo, context, event.actor, brief);
					if (slow != null) {
						shots.add(slow);
						previousType = slow.type;
						previousEnd = slowEnd;
					}
				}
			} else {
				double seconds = PlannerSupport.clamp((scene.endMs() - scene.startMs()) / 1000.0 / speed, min, max);
				long length = Math.max(500, Math.round(seconds * 1000 * speed));
				long[] w = PlannerSupport.window(PlannerSupport.focusTime(scene, context.analysis(), range), length, previousEnd, range[1]);
				if (w[1] - w[0] >= 500) {
					long video = Math.max(500, Math.round((w[1] - w[0]) / speed));
					Shot shot = pick(allowed, rotation++, previousType, scene, w[0], w[1], video, context, null, brief);
					if (shot != null) {
						shots.add(shot);
						previousType = shot.type;
						previousEnd = w[1];
					}
				}
			}
			if (!shots.isEmpty()) {
				groups.add(new Group(scene, shots));
			}
		}
		List<String> notes = new ArrayList<>();
		long target = Math.round(brief.duration() * 1000);
		while (groups.size() > 1 && groups.stream().mapToLong(Group::videoMs).sum() > target) {
			Group lowest = groups.stream().min(Comparator.comparingDouble(g -> g.scene().score())).orElseThrow();
			groups.remove(lowest);
			notes.add("Dropped combat scene " + lowest.scene().id() + " (lowest score) to fit the duration.");
		}
		List<Shot> shots = new ArrayList<>();
		groups.forEach(g -> shots.addAll(g.shots()));
		double total = shots.stream().mapToLong(s -> s.durationMs).sum() / 1000.0;
		notes.add(String.format(Locale.ROOT, "%d shots from %d combat scenes, %.1f s of video (requested %.1f s).", shots.size(), groups.size(),
				total, brief.duration()));
		return new Result(shots, notes);
	}

	/**
	 * The first event of the given types in the part of the scene inside the brief's range (events outside time_range are
	 * not shown), or null. With actors, only events that involve one of them; events without a player on either side (an
	 * explosion) count too. A kill comes with a death at the same time and wins over it, because it names the killer.
	 */
	private static ReplayAnalysis.Event slowMotionEvent(SceneBuilder.Scene scene, ReplayAnalysis analysis, List<String> types,
														List<String> actors, long[] range) {
		long[] visible = PlannerSupport.visible(scene, range);
		ReplayAnalysis.Event first = null;
		for (String type : List.of("kill", "death", "explosion")) {
			if (!types.contains(type)) {
				continue;
			}
			for (ReplayAnalysis.Event event : analysis.events) {
				if (type.equals(event.type) && event.timeMs >= visible[0] && event.timeMs <= visible[1]
						&& (first == null || event.timeMs < first.timeMs)
						&& (actors.isEmpty() || event.actor == null && event.target == null
						|| actors.contains(event.actor) || actors.contains(event.target))) {
					first = event;
				}
			}
		}
		return first;
	}

	/** First allowed type (rotating, not repeating the previous) that works here; follow prefers the killer. */
	private static Shot pick(List<String> allowed, int rotation, String previousType, SceneBuilder.Scene scene, long start, long end,
							 long videoMs, Context context, String preferredActor, Brief brief) {
		String actor = preferredActor != null && context.analysis().playerPaths.containsKey(preferredActor)
				? preferredActor : PlannerSupport.player(scene, context, start, end);
		List<String> order = new ArrayList<>();
		for (int i = 0; i < allowed.size(); i++) {
			order.add(allowed.get((rotation + i) % allowed.size()));
		}
		order.add("orbit");
		for (String type : order) {
			if (type.equals(previousType)) {
				continue;
			}
			Shot shot = PlannerSupport.shot(type, scene, start, end, videoMs, actor, 0, brief);
			if (shot != null) {
				return shot;
			}
		}
		return PlannerSupport.shot("orbit", scene, start, end, videoMs, null, 0, brief);
	}
}
