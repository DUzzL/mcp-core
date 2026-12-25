package io.github.duzzl.replaycore.brief;

import io.github.duzzl.replaycore.analysis.ReplayAnalysis;
import io.github.duzzl.replaycore.analysis.SceneBuilder;
import io.github.duzzl.replaycore.shots.Shot;
import io.github.duzzl.replaycore.spatial.CameraCandidates;
import io.github.duzzl.replaycore.spatial.CameraFraming;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Shared planning helpers: scene selection, shot lengths, replay windows and shot construction per type.
 */
final class PlannerSupport {
	private PlannerSupport() {
	}

	/**
	 * Earliest replay time a plan starts at. A renderer seeks to the start first, and the
	 * first second of a recording often covers initial world loading and chunk settling.
	 */
	static final long MIN_START_MS = 1000;

	/** Replay range of the brief in ms, clamped to the replay (and to {@link #MIN_START_MS} if the replay is long enough). */
	static long[] range(Brief brief, PresetPlanner.Context context) {
		double[] range = brief.timeRange();
		long minStart = context.replayDurationMs() > 2 * MIN_START_MS ? MIN_START_MS : 0;
		if (range == null) {
			return new long[]{minStart, context.replayDurationMs()};
		}
		long start = Math.round(range[0] * 1000);
		long end = Math.min(context.replayDurationMs(), Math.round(range[1] * 1000));
		// Only move the start if at least another second of the range remains.
		return new long[]{end - minStart >= MIN_START_MS ? Math.max(start, minStart) : start, end};
	}

	/** A stretch of replay time spent in one dimension (dimension may be null if the analysis saw none). */
	record DimensionSpan(long startMs, long endMs, String dimension) {
		long overlap(long from, long to) {
			return Math.max(0, Math.min(endMs, to) - Math.max(startMs, from));
		}
	}

	/** Replay time split at the dimension_change events; one span over the whole replay if there are none. */
	static List<DimensionSpan> dimensionSpans(ReplayAnalysis analysis, long durationMs) {
		List<DimensionSpan> spans = new ArrayList<>();
		String current = analysis.dimensions.isEmpty() ? null : analysis.dimensions.getFirst();
		long start = 0;
		List<ReplayAnalysis.Event> changes = analysis.events.stream()
				.filter(e -> "dimension_change".equals(e.type))
				.sorted(Comparator.comparingInt(e -> e.timeMs))
				.toList();
		for (ReplayAnalysis.Event change : changes) {
			if (change.timeMs > start) {
				spans.add(new DimensionSpan(start, Math.min(change.timeMs, durationMs), current));
			}
			current = change.detail;
			start = change.timeMs;
		}
		if (start < durationMs) {
			spans.add(new DimensionSpan(start, durationMs, current));
		}
		return spans;
	}

	/**
	 * Narrows {@code range} to the part of one dimension span that overlaps it most, preferring spans of
	 * {@code preferredDimension} if given. A camera position is only meaningful in one dimension, so an automatic
	 * range must never cross a dimension change. Returns true if the range was narrowed.
	 */
	static boolean clampToOneDimension(long[] range, ReplayAnalysis analysis, long durationMs, String preferredDimension) {
		List<DimensionSpan> spans = dimensionSpans(analysis, durationMs);
		if (spans.size() < 2) {
			return false;
		}
		DimensionSpan best = null;
		for (DimensionSpan span : spans) {
			if (span.overlap(range[0], range[1]) <= 0) {
				continue;
			}
			boolean preferred = preferredDimension == null || preferredDimension.equals(span.dimension());
			boolean bestPreferred = best != null && (preferredDimension == null || preferredDimension.equals(best.dimension()));
			if (best == null || preferred && !bestPreferred
					|| preferred == bestPreferred && span.overlap(range[0], range[1]) > best.overlap(range[0], range[1])) {
				best = span;
			}
		}
		if (best == null) {
			return false;
		}
		long start = Math.max(range[0], best.startMs());
		long end = Math.min(range[1], best.endMs());
		boolean narrowed = start != range[0] || end != range[1];
		range[0] = start;
		range[1] = end;
		return narrowed;
	}

	/** True if a dimension change happens strictly inside the range. */
	static boolean crossesDimensionChange(long[] range, ReplayAnalysis analysis) {
		return analysis.events.stream().anyMatch(e -> "dimension_change".equals(e.type) && e.timeMs > range[0] && e.timeMs < range[1]);
	}

	/** Scenes chosen by the focus (top_scenes, scene_type, scene_ids), in chronological order. */
	static List<SceneBuilder.Scene> select(Brief brief, PresetPlanner.Context context) throws PresetPlanner.NoMatchException {
		long[] range = range(brief, context);
		List<SceneBuilder.Scene> inRange = context.scenes().stream()
				.filter(s -> s.endMs() >= range[0] && s.startMs() <= range[1] && s.center() != null).toList();
		List<SceneBuilder.Scene> chosen;
		String mode = brief.focusMode();
		switch (mode) {
			case "scene_ids" -> {
				Set<String> ids = Set.copyOf(brief.focusSceneIds());
				chosen = inRange.stream().filter(s -> ids.contains(s.id())).toList();
			}
			case "scene_type" -> {
				Set<String> types = Set.copyOf(brief.focusTypes());
				List<String> actors = actorIds(brief.focusActors(), context.analysis());
				boolean actorFilter = !brief.focusActors().isEmpty();
				chosen = inRange.stream().filter(s -> types.isEmpty() || types.contains(s.type()))
						.filter(s -> !actorFilter || s.actors().stream().anyMatch(actors::contains))
						.sorted(Comparator.comparingDouble(SceneBuilder.Scene::score).reversed())
						.limit(brief.maxScenes()).toList();
			}
			default -> {
				List<SceneBuilder.Scene> pool = inRange.stream().filter(s -> !"machinery".equals(s.type())).toList();
				if (pool.isEmpty()) {
					pool = inRange;
				}
				chosen = pool.stream().filter(s -> s.score() >= brief.minScore())
						.sorted(Comparator.comparingDouble(SceneBuilder.Scene::score).reversed())
						.limit(brief.maxScenes()).toList();
			}
		}
		if (chosen.isEmpty()) {
			throw new PresetPlanner.NoMatchException("No scene matches the focus (mode " + mode + describeFocus(brief) + ").",
					alternatives(context, range));
		}
		return chosen.stream().sorted(Comparator.comparingInt(SceneBuilder.Scene::startMs)).toList();
	}

	private static String describeFocus(Brief brief) {
		return switch (brief.focusMode()) {
			case "scene_type" -> ", types " + brief.focusTypes() + (brief.focusActors().isEmpty() ? "" : ", actors " + brief.focusActors());
			case "scene_ids" -> ", ids " + brief.focusSceneIds();
			default -> ", min_score " + brief.minScore();
		};
	}

	static List<SceneBuilder.Scene> alternatives(PresetPlanner.Context context, long[] range) {
		return context.scenes().stream().filter(s -> s.center() != null && s.endMs() >= range[0] && s.startMs() <= range[1])
				.sorted(Comparator.comparingDouble(SceneBuilder.Scene::score).reversed()).limit(5).toList();
	}

	static List<String> actorIds(List<String> names, ReplayAnalysis analysis) {
		List<String> ids = new ArrayList<>();
		for (String name : names) {
			for (ReplayAnalysis.Player player : analysis.players) {
				if (name.equals(player.name) || name.equals(player.uuid)) {
					ids.add(player.uuid);
				}
			}
		}
		return ids;
	}

	/**
	 * Video lengths per scene: the scene length clamped to [min, max], scaled toward the target duration.
	 * Drops the lowest-scored scenes when even the minimum lengths do not fit.
	 */
	static List<Double> lengths(List<SceneBuilder.Scene> scenes, double min, double max, double target, List<SceneBuilder.Scene> kept) {
		List<SceneBuilder.Scene> working = new ArrayList<>(scenes);
		while (working.size() > 1 && working.size() * min > target) {
			working.remove(working.stream().min(Comparator.comparingDouble(SceneBuilder.Scene::score)).orElseThrow());
		}
		kept.addAll(working);
		List<Double> lengths = new ArrayList<>();
		double sum = 0;
		for (SceneBuilder.Scene scene : working) {
			double length = clamp((scene.endMs() - scene.startMs()) / 1000.0, min, max);
			lengths.add(length);
			sum += length;
		}
		double factor = sum <= 0 ? 1 : target / sum;
		List<Double> scaled = new ArrayList<>();
		for (double length : lengths) {
			scaled.add(round(clamp(length * factor, min, max)));
		}
		return scaled;
	}

	/**
	 * Replay window of the given replay length around a center, after the previous shot and not past {@code latestEndMs},
	 * the end of the brief's {@link #range} (never merely the end of the replay: shots stay inside time_range).
	 */
	static long[] window(long centerMs, long lengthMs, long previousEndMs, long latestEndMs) {
		long start = Math.max(previousEndMs, centerMs - lengthMs / 2);
		start = Math.max(0, Math.min(start, latestEndMs - lengthMs));
		start = Math.max(start, previousEndMs);
		long end = Math.min(latestEndMs, start + lengthMs);
		return new long[]{start, end};
	}

	/** The part of a scene inside the brief's {@link #range}: a scene that only overlaps the range is still selected. */
	static long[] visible(SceneBuilder.Scene scene, long[] range) {
		return new long[]{Math.max(scene.startMs(), range[0]), Math.min(scene.endMs(), range[1])};
	}

	/**
	 * Time of the most interesting event (kill, death, damage) in the part of the scene inside {@code range}, else the
	 * middle of that part.
	 */
	static long focusTime(SceneBuilder.Scene scene, ReplayAnalysis analysis, long[] range) {
		long[] visible = visible(scene, range);
		for (String type : List.of("kill", "death", "damage", "explosion")) {
			for (ReplayAnalysis.Event event : analysis.events) {
				if (type.equals(event.type) && event.timeMs >= visible[0] && event.timeMs <= visible[1]) {
					return event.timeMs;
				}
			}
		}
		return (visible[0] + visible[1]) / 2;
	}

	/** First player actor of the scene who has a recorded position in the window, or null. */
	static String player(SceneBuilder.Scene scene, PresetPlanner.Context context, long startMs, long endMs) {
		for (String actor : scene.actors()) {
			if (context.analysis().playerPaths.containsKey(actor) && context.paths().at(actor, startMs) != null
					&& context.paths().at(actor, endMs) != null) {
				return actor;
			}
		}
		return null;
	}

	static double extent(int[] bounds) {
		if (bounds == null) {
			return 4;
		}
		double w = bounds[3] - bounds[0] + 1;
		double d = bounds[5] - bounds[2] + 1;
		return Math.max(2, Math.sqrt(w * w + d * d) / 2);
	}

	/** The shot types {@link #shot} can build; path and track shots need positions only add_shot can be given. */
	static final Set<String> PLANNED_TYPES = Set.of("static", "orbit", "establishing", "dolly", "follow", "over_shoulder");

	/**
	 * Builds a shot of the given type for a scene using default 70 deg FOV and 16:9 aspect.
	 */
	static Shot shot(String type, SceneBuilder.Scene scene, long replayStart, long replayEnd, long durationMs, String actor,
					 double maxSpeed) {
		return shot(type, scene, replayStart, replayEnd, durationMs, actor, maxSpeed, null);
	}

	/**
	 * Builds a shot of the given type for a scene, sizing static/dolly/orbit/establishing distances to fit the scene's
	 * bounds for the brief's FOV and narrowest aspect ratio. maxSpeed limits camera speed in blocks/s (cinematic), or 0.
	 * Returns null if the type is not possible here (e.g. follow without a player).
	 */
	static Shot shot(String type, SceneBuilder.Scene scene, long replayStart, long replayEnd, long durationMs, String actor,
					 double maxSpeed, Brief brief) {
		Shot shot = new Shot();
		shot.type = type.toLowerCase(Locale.ROOT);
		shot.replayStartMs = replayStart;
		shot.replayEndMs = replayEnd;
		shot.durationMs = durationMs;
		shot.sceneId = scene.id();
		shot.target = scene.center().clone();
		shot.bounds = scene.bounds() == null ? null : scene.bounds().clone();
		double fov = brief != null && brief.fov() != null ? brief.fov() : CameraCandidates.DEFAULT_FOV;
		List<CameraFraming.Aspect> aspects = brief != null ? brief.aspects() : List.of(CameraFraming.SIXTEEN_BY_NINE);
		CameraFraming.Box box = scene.bounds() != null && scene.bounds().length == 6
				? CameraFraming.Box.fromBlockBounds(scene.bounds())
				: CameraFraming.Box.fromTarget(scene.center()[0], scene.center()[1], scene.center()[2], 4, 4);
		double seconds = durationMs / 1000.0;
		switch (shot.type) {
			case "static" -> {
				double fit = Math.max(8, CameraFraming.fitDistance(box, fov, aspects, CameraFraming.DEFAULT_FILL, 20));
				double horizontal = fit * Math.cos(Math.toRadians(20));
				double height = Math.max(4, fit * Math.sin(Math.toRadians(20)));
				double step = horizontal / Math.sqrt(2.0);
				shot.position = new double[]{scene.center()[0] + step, scene.center()[1] + height, scene.center()[2] + step};
			}
			case "orbit" -> {
				double fit = CameraFraming.fitDistance(box, fov, aspects, CameraFraming.DEFAULT_FILL, 22);
				shot.radius = Math.max(8, fit * Math.cos(Math.toRadians(22)));
				shot.height = Math.max(4, shot.radius * 0.4);
				shot.degrees = limitDegrees(seconds < 6 ? 45 : 90, shot.radius, seconds, maxSpeed);
				shot.startAngle = 315.0;
			}
			case "establishing" -> {
				double fit = CameraFraming.fitDistance(box, fov, aspects, CameraCandidates.ESTABLISHING_FILL, 35);
				shot.radius = Math.max(32, fit * Math.cos(Math.toRadians(35)));
				// Account for establishing's vertical descent (0.35 * radius) when enforcing maxSpeed.
				double horizBudget = maxSpeed;
				if (maxSpeed > 0 && seconds > 0) {
					double vSpeed = (0.35 * shot.radius) / seconds;
					horizBudget = vSpeed < maxSpeed ? Math.sqrt(maxSpeed * maxSpeed - vSpeed * vSpeed) : 0.25;
				}
				shot.degrees = limitDegrees(40, shot.radius, seconds, horizBudget);
				shot.startAngle = 300.0;
			}
			case "dolly" -> {
				double fit = Math.max(8, CameraFraming.fitDistance(box, fov, aspects, CameraFraming.DEFAULT_FILL, 18));
				double side = fit * Math.cos(Math.toRadians(18));
				double length = Math.min(2 * side, maxSpeed > 0 ? maxSpeed * seconds : 2 * side);
				double height = Math.max(4, fit * Math.sin(Math.toRadians(18)));
				double[] c = scene.center();
				shot.from = new double[]{c[0] - length / 2, c[1] + height, c[2] + side};
				shot.to = new double[]{c[0] + length / 2, c[1] + height, c[2] + side};
				shot.lookAt = c.clone();
			}
			case "follow", "over_shoulder" -> {
				if (actor == null) {
					return null;
				}
				shot.actor = actor;
				shot.target = null;
				shot.bounds = null;
			}
			default -> {
				return null;
			}
		}
		return shot;
	}

	/** Orbit angle so the camera arc speed stays below maxSpeed (if set). */
	static double limitDegrees(double degrees, double radius, double seconds, double maxSpeed) {
		if (maxSpeed <= 0) {
			return degrees;
		}
		double limit = Math.toDegrees(maxSpeed * seconds / radius);
		return Math.min(degrees, Math.floor(limit));
	}

	static double clamp(double value, double min, double max) {
		return Math.max(min, Math.min(max, value));
	}

	static double round(double value) {
		return Math.round(value * 10) / 10.0;
	}
}
