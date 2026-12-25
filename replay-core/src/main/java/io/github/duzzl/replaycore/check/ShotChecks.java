package io.github.duzzl.replaycore.check;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.duzzl.replaycore.brief.Brief;
import io.github.duzzl.replaycore.shots.CameraKey;
import io.github.duzzl.replaycore.shots.PathTools;
import io.github.duzzl.replaycore.shots.Shot;
import io.github.duzzl.replaycore.shots.ShotMath;
import io.github.duzzl.replaycore.spatial.CameraCandidates;
import io.github.duzzl.replaycore.spatial.CameraFraming;
import io.github.duzzl.replaycore.spatial.WorldLimits;
import io.github.duzzl.mcpcore.tools.ToolException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Checks and helpers for planned shots that need no running client: shape and length limits, camera sampling along
 * planned keys, the framing of the target and the warning for views of places without chunks.
 */
public final class ShotChecks {
	/** Longest planned shot: the longest brief (BriefValidator allows a duration of up to 3600 s). */
	public static final long MAX_PLANNED_SHOT_MS = 3_600_000;

	private ShotChecks() {
	}

	/**
	 * Checks of a planned shot (from plan_from_brief). Same as for add_shot, except that a shot may be as long as a
	 * brief (timelapses) and play faster than 1000x (a long replay in a short timelapse; the planner warns then).
	 */
	public static void validatePlanned(Shot shot, long replayDurationMs) throws ToolException {
		validateShape(shot);
		if (replayDurationMs > 0 && shot.replayEndMs > replayDurationMs) {
			throw new ToolException("it ends after the end of the replay");
		}
		if (shot.durationMs <= 0 || shot.durationMs > MAX_PLANNED_SHOT_MS) {
			throw new ToolException("its video length is outside 0 to " + MAX_PLANNED_SHOT_MS / 1000 + " s");
		}
		double speed = shot.speed();
		if (!(speed >= 0.05) || Double.isInfinite(speed)) {
			throw new ToolException(String.format(Locale.ROOT, "it plays at %.3fx (at least 0.05x)", speed));
		}
	}

	public static void validateShape(Shot shot) throws ToolException {
		// Scene centers come from the replay; points far outside any world would make the checks walk endlessly.
		List<double[]> points = new ArrayList<>(java.util.Arrays.asList(shot.target, shot.position, shot.lookAt, shot.from, shot.to));
		if (shot.waypoints != null) {
			points.addAll(shot.waypoints);
		}
		for (double[] point : points) {
			if (!WorldLimits.inWorld(point)) {
				throw new ToolException("A shot point is outside the world (at most " + (long) WorldLimits.MAX_HORIZONTAL
						+ " blocks horizontally and " + (long) WorldLimits.MAX_VERTICAL + " vertically).");
			}
		}
		if (shot.type == null || !ShotMath.TYPES.contains(shot.type)) {
			throw new ToolException("type must be one of " + ShotMath.TYPES);
		}
		if (!"cut".equals(shot.transition) && !"smooth".equals(shot.transition)) {
			throw new ToolException("transition must be 'cut' or 'smooth'");
		}
		if (shot.replayStartMs < 0 || shot.replayEndMs <= shot.replayStartMs) {
			throw new ToolException("replay_end_seconds must be after replay_start_seconds");
		}
	}

	public static final double FAST_CAMERA_BLOCKS_PER_SEC = 30.0;
	public static final double HIGH_ANGULAR_SPEED_DEG_PER_SEC = 60.0;
	public static final double MOTION_SICKNESS_SPEED = 6.0;
	public static final double MOTION_SICKNESS_MIN_TRAVEL_BLOCKS = 0.5;

	/**
	 * Runs pure camera-motion lints on a shot's computed keyframes and appends warnings to {@code shot.warnings}:
	 * fast linear camera speed, high angular turn speed ({@code HIGH_ANGULAR_SPEED}), and moving camera combined
	 * with high timelapse speed ({@code MOTION_SICKNESS_RISK}).
	 */
	public static void lintShot(Shot shot) {
		if (shot == null || shot.keys == null || shot.keys.size() < 2) {
			return;
		}
		double speed = PathTools.maxSpeed(shot.keys);
		if (speed > FAST_CAMERA_BLOCKS_PER_SEC) {
			shot.warnings.add(String.format(Locale.ROOT,
					"The camera moves up to %.0f blocks per second; consider a longer duration or a smaller radius.", speed));
		}
		double angularSpeed = PathTools.maxAngularSpeed(shot.keys);
		if (angularSpeed > HIGH_ANGULAR_SPEED_DEG_PER_SEC) {
			shot.warnings.add(String.format(Locale.ROOT,
					"HIGH_ANGULAR_SPEED: camera turns up to %.0f deg/video-s (above %.0f deg/video-s); increase duration, "
							+ "widen distance, or set max_turn_deg_per_sec / look_smoothing_seconds.",
					angularSpeed, HIGH_ANGULAR_SPEED_DEG_PER_SEC));
		}
		double travel = PathTools.pathLength(shot.keys);
		double timeSpeed = shot.speed();
		if (timeSpeed > MOTION_SICKNESS_SPEED && travel > MOTION_SICKNESS_MIN_TRAVEL_BLOCKS) {
			shot.warnings.add(String.format(Locale.ROOT,
					"MOTION_SICKNESS_RISK: moving camera (%.1f blocks) at %.1fx timelapse speed (above %.0fx); "
							+ "use a static camera or lower the time speed.",
					travel, timeSpeed, MOTION_SICKNESS_SPEED));
		}
	}

	/**
	 * The block box a search covers: {@code radius} around (x, z), and vertically {@code radius} around y, the given
	 * min/max (sorted), or the whole world height without y.
	 *
	 * @return {minX, minY, minZ, maxX, maxY, maxZ}
	 */
	public static int[] searchBox(double x, Double y, double z, int radius, Integer minY, Integer maxY) {
		int bx = (int) Math.floor(x);
		int bz = (int) Math.floor(z);
		int low = minY != null ? minY : y != null ? (int) Math.floor(y) - radius : (int) -WorldLimits.MAX_VERTICAL;
		int high = maxY != null ? maxY : y != null ? (int) Math.floor(y) + radius : (int) WorldLimits.MAX_VERTICAL;
		return new int[]{bx - radius, Math.min(low, high), bz - radius, bx + radius, Math.max(low, high), bz + radius};
	}

	// ---- camera sampling, previews, view warnings ----

	/**
	 * The planned camera at video time {@code timeMs}, linearly interpolated between the two surrounding keys (yaw is
	 * already unwrapped in compiled keys); the first or last key outside their range; null without keys. A
	 * replay mod may play the keys on a smooth spline, so this is close to, not exactly, what it renders; the keys are
	 * dense (at most 500 ms and 15 degrees apart), which keeps the difference small.
	 */
	public static CameraKey poseAt(List<CameraKey> keys, long timeMs) {
		if (keys == null || keys.isEmpty()) {
			return null;
		}
		if (timeMs <= keys.getFirst().timeMs()) {
			return keys.getFirst().withTime(timeMs);
		}
		if (timeMs >= keys.getLast().timeMs()) {
			return keys.getLast().withTime(timeMs);
		}
		int low = 0;
		int high = keys.size() - 1;
		while (low + 1 < high) {
			int mid = (low + high) >>> 1;
			if (keys.get(mid).timeMs() <= timeMs) {
				low = mid;
			} else {
				high = mid;
			}
		}
		CameraKey a = keys.get(low);
		CameraKey b = keys.get(high);
		double f = b.timeMs() == a.timeMs() ? 0 : (double) (timeMs - a.timeMs()) / (b.timeMs() - a.timeMs());
		return new CameraKey(timeMs, a.x() + (b.x() - a.x()) * f, a.y() + (b.y() - a.y()) * f, a.z() + (b.z() - a.z()) * f,
				(float) (a.yaw() + (b.yaw() - a.yaw()) * f), (float) (a.pitch() + (b.pitch() - a.pitch()) * f),
				(float) (a.roll() + (b.roll() - a.roll()) * f));
	}

	public static final String VIEW_WARNING = "The picture shows places the replay has no chunks for";
	/** Shares of missing ground below this are not worth a warning (a sliver at the horizon). */
	public static final double VIEW_WARNING_SHARE = 0.12;

	/** The warning for the share of missing ground per sample, or null if it is small everywhere. */
	public static String viewWarning(List<Long> times, double[] shares) {
		int worst = -1;
		long from = -1;
		long to = -1;
		for (int i = 0; i < shares.length; i++) {
			if (shares[i] >= VIEW_WARNING_SHARE) {
				from = from < 0 ? times.get(i) : from;
				to = times.get(i);
				if (worst < 0 || shares[i] > shares[worst]) {
					worst = i;
				}
			}
		}
		if (worst < 0) {
			return null;
		}
		return String.format(Locale.ROOT, "%s (up to %d%% of the ground in view, from %.2f s to %.2f s, worst at %.2f s). They render as "
						+ "empty sky or void; see get_loaded_area, then move the camera, look further down or pick another replay time.",
				VIEW_WARNING, Math.round(shares[worst] * 100), from / 1000.0, to / 1000.0, times.get(worst) / 1000.0);
	}

	// ---- shot framing validation ----

	public static final String FRAMING_WARNING_PREFIX = "Framing (";
	private static final int MAX_FRAMING_SAMPLES = 60;

	/** Aggregated framing evaluation across a shot's camera keys for one aspect ratio. */
	public record AspectFraming(CameraFraming.Evaluation worst, long worstTimeMs,
						 double fillX, double fillY, boolean cropped, boolean behindCamera,
						 Double centerOffsetX, Double centerOffsetY, double distance, double recommendedDistance,
						 List<String> issues, List<String> hints) {
	}

	/** Framing evaluation of one shot across every requested aspect ratio. */
	public record ShotFraming(CameraFraming.Box box, double fov, Map<String, AspectFraming> byAspect, List<String> warnings) {
	}

	/**
	 * Evaluates a shot's framing against its {@code bounds} or {@code target} across all camera keys for each
	 * requested aspect ratio. Returns null when the shot has no static target/bounds or no keys.
	 */
	public static ShotFraming evaluateFraming(Shot shot, double defaultFov, List<CameraFraming.Aspect> aspects) {
		if (shot == null || shot.keys == null || shot.keys.isEmpty()) {
			return null;
		}
		CameraFraming.Box box;
		if (shot.bounds != null && shot.bounds.length == 6) {
			box = CameraFraming.Box.fromBlockBounds(shot.bounds);
		} else if (shot.target != null && shot.target.length == 3) {
			box = CameraFraming.Box.point(shot.target[0], shot.target[1], shot.target[2]);
		} else {
			return null;
		}
		double fov = shot.fov != null ? shot.fov : defaultFov;
		List<CameraFraming.Aspect> list = aspects != null && !aspects.isEmpty()
				? aspects : List.of(CameraFraming.SIXTEEN_BY_NINE);
		List<CameraKey> samples = sampleKeys(shot.keys);
		Map<String, AspectFraming> byAspect = new LinkedHashMap<>();
		List<String> warnings = new ArrayList<>();
		for (CameraFraming.Aspect aspect : list) {
			AspectFraming summary = evaluateAspect(samples, fov, aspect, box);
			byAspect.put(aspect.label(), summary);
			if (!summary.issues().isEmpty()) {
				String detail = summary.hints().isEmpty()
						? String.join(", ", summary.issues())
						: String.join("; ", summary.hints());
				if (samples.size() > 1) {
					warnings.add(String.format(Locale.ROOT, "%s%s, worst at %.2f s): %s",
							FRAMING_WARNING_PREFIX, aspect.label(), summary.worstTimeMs() / 1000.0, detail));
				} else {
					warnings.add(String.format(Locale.ROOT, "%s%s): %s",
							FRAMING_WARNING_PREFIX, aspect.label(), detail));
				}
			}
		}
		return new ShotFraming(box, fov, byAspect, warnings);
	}

	/** Replaces any prior framing warnings on {@code shot} with fresh ones for the brief's FOV and aspects. */
	public static ShotFraming applyFramingWarnings(Shot shot, Brief brief) {
		if (shot == null) {
			return null;
		}
		if (shot.warnings == null) {
			shot.warnings = new ArrayList<>();
		}
		shot.warnings.removeIf(w -> w.startsWith(FRAMING_WARNING_PREFIX));
		double fov = brief != null && brief.fov() != null ? brief.fov() : CameraCandidates.DEFAULT_FOV;
		List<CameraFraming.Aspect> aspects = brief != null ? brief.aspects() : List.of(CameraFraming.SIXTEEN_BY_NINE);
		ShotFraming framing = evaluateFraming(shot, fov, aspects);
		if (framing != null && !framing.warnings().isEmpty()) {
			shot.warnings.addAll(framing.warnings());
		}
		return framing;
	}

	/** The lens a shot renders with: vertical field of view in degrees and width / height of the frame. */
	public record Lens(double fov, double aspect) {
	}

	/**
	 * The lens the render uses for a shot: its own fov, else the brief's, else the default; the brief's frame size, else
	 * {@code defaultAspect}. Checks must use the same one, or they miss blocks a portrait or wide-angle video shows.
	 */
	public static Lens lens(Shot shot, Brief brief, double defaultAspect) {
		double fov = shot.fov != null ? shot.fov : brief != null && brief.fov() != null ? brief.fov() : CameraCandidates.DEFAULT_FOV;
		boolean sized = brief != null && brief.width() != null && brief.height() != null;
		return new Lens(fov, sized ? (double) brief.width() / brief.height() : defaultAspect);
	}

	/** Serializes a shot's framing evaluation in the same per-aspect shape used by {@code check_camera}. */
	public static JsonObject framingJson(ShotFraming framing, boolean multiKey) {
		JsonObject obj = new JsonObject();
		for (Map.Entry<String, AspectFraming> entry : framing.byAspect().entrySet()) {
			AspectFraming a = entry.getValue();
			JsonObject item = new JsonObject();
			item.addProperty("fill_x", Math.round(a.fillX() * 1000.0) / 1000.0);
			item.addProperty("fill_y", Math.round(a.fillY() * 1000.0) / 1000.0);
			item.addProperty("cropped", a.cropped());
			if (a.behindCamera()) {
				item.addProperty("behind_camera", true);
			}
			if (a.centerOffsetX() != null) {
				item.addProperty("center_offset_x", Math.round(a.centerOffsetX() * 1000.0) / 1000.0);
			}
			if (a.centerOffsetY() != null) {
				item.addProperty("center_offset_y", Math.round(a.centerOffsetY() * 1000.0) / 1000.0);
			}
			item.addProperty("distance", Math.round(a.distance() * 100.0) / 100.0);
			if (a.recommendedDistance() > 0) {
				item.addProperty("recommended_distance", Math.round(a.recommendedDistance() * 100.0) / 100.0);
			}
			if (multiKey) {
				item.addProperty("worst_time_seconds", Math.round(a.worstTimeMs() / 10.0) / 100.0);
			}
			JsonArray issues = new JsonArray();
			a.issues().forEach(issues::add);
			item.add("issues", issues);
			if (!a.hints().isEmpty()) {
				JsonArray hints = new JsonArray();
				a.hints().forEach(hints::add);
				item.add("hints", hints);
			}
			obj.add(entry.getKey(), item);
		}
		return obj;
	}

	private static List<CameraKey> sampleKeys(List<CameraKey> keys) {
		if (keys.size() <= MAX_FRAMING_SAMPLES) {
			return keys;
		}
		List<CameraKey> out = new ArrayList<>(MAX_FRAMING_SAMPLES);
		for (int i = 0; i < MAX_FRAMING_SAMPLES; i++) {
			int idx = (int) Math.round((double) i * (keys.size() - 1) / (MAX_FRAMING_SAMPLES - 1));
			out.add(keys.get(idx));
		}
		return out;
	}

	private static AspectFraming evaluateAspect(List<CameraKey> keys, double fov, CameraFraming.Aspect aspect, CameraFraming.Box box) {
		boolean anyBehind = false;
		boolean anyCropped = false;
		boolean anyTooClose = false;
		double maxFillX = 0.0;
		double maxFillY = 0.0;
		double maxMaxFill = 0.0;
		double maxRecDist = 0.0;

		CameraFraming.Evaluation worst = null;
		long worstTimeMs = keys.getFirst().timeMs();
		int worstSeverity = -1;
		double worstMetric = -1.0;

		CameraFraming.Evaluation worstBehind = null;
		CameraFraming.Evaluation worstClose = null;
		double worstCloseFill = -1.0;
		CameraFraming.Evaluation worstOff = null;
		double worstOffMag = -1.0;
		CameraFraming.Evaluation worstFar = null;
		double worstFarFill = Double.POSITIVE_INFINITY;

		for (CameraKey key : keys) {
			CameraFraming.Evaluation ev = CameraFraming.evaluate(
					key.x(), key.y(), key.z(), key.yaw(), key.pitch(), key.roll(), fov, aspect, box);
			double fill = Math.max(ev.fillX(), ev.fillY());
			maxFillX = Math.max(maxFillX, ev.fillX());
			maxFillY = Math.max(maxFillY, ev.fillY());
			maxMaxFill = Math.max(maxMaxFill, fill);
			maxRecDist = Math.max(maxRecDist, ev.recommendedDistance());
			if (ev.behindCamera()) {
				anyBehind = true;
				if (worstBehind == null) {
					worstBehind = ev;
				}
			}
			boolean frameTooClose = ev.issues().contains("too_close");
			if (ev.cropped() && (!ev.behindCamera() || frameTooClose)) {
				anyCropped = true;
			}
			if (frameTooClose) {
				anyTooClose = true;
				if (worstClose == null || (ev.cropped() && !worstClose.cropped()) || fill > worstCloseFill) {
					worstClose = ev;
					worstCloseFill = fill;
				}
			}
			if (!box.isPoint() && fill < worstFarFill) {
				worstFar = ev;
				worstFarFill = fill;
			}
			double offMag = Math.max(
					ev.centerOffsetX() == null ? 0.0 : Math.abs(ev.centerOffsetX()),
					ev.centerOffsetY() == null ? 0.0 : Math.abs(ev.centerOffsetY()));
			if (ev.issues().contains("off_center") && offMag > worstOffMag) {
				worstOff = ev;
				worstOffMag = offMag;
			}

			int severity = ev.behindCamera() ? 4
					: frameTooClose ? 3
					: ev.issues().contains("off_center") ? 2
					: ev.issues().contains("too_far") ? 1 : 0;
			double metric = severity == 3 ? (ev.cropped() ? 10.0 + fill : fill)
					: severity == 2 ? offMag
					: severity == 1 ? -fill
					: Math.max(fill, offMag);
			if (worst == null || severity > worstSeverity || (severity == worstSeverity && metric > worstMetric)) {
				worst = ev;
				worstTimeMs = key.timeMs();
				worstSeverity = severity;
				worstMetric = metric;
			}
		}

		List<String> issues = new ArrayList<>();
		List<String> hints = new ArrayList<>();
		if (anyBehind) {
			issues.add("behind_camera");
			if (worstBehind != null) {
				hints.addAll(worstBehind.hints().stream().filter(h -> h.contains("behind") || h.contains("inside or past")).toList());
			}
		}
		if (!box.isPoint()) {
			if (anyTooClose) {
				issues.add("too_close");
				if (worstClose != null) {
					hints.addAll(worstClose.hints().stream().filter(h -> h.contains("too close") || h.contains("cropped")).toList());
				}
			} else if (!anyBehind && maxMaxFill < CameraFraming.TOO_FAR_FILL) {
				issues.add("too_far");
				if (worstFar != null) {
					hints.addAll(worstFar.hints().stream().filter(h -> h.contains("too far")).toList());
				}
			}
		}
		if (worstOff != null) {
			issues.add("off_center");
			hints.addAll(worstOff.hints().stream().filter(h -> h.contains("of center") || h.contains("above center") || h.contains("below center")).toList());
		}

		CameraFraming.Evaluation rep = worst;
		return new AspectFraming(rep, worstTimeMs,
				anyTooClose ? maxFillX : rep.fillX(),
				anyTooClose ? maxFillY : rep.fillY(),
				anyCropped || anyBehind, anyBehind,
				worstOff != null ? worstOff.centerOffsetX() : rep.centerOffsetX(),
				worstOff != null ? worstOff.centerOffsetY() : rep.centerOffsetY(),
				rep.distance(), maxRecDist, issues, hints);
	}
}
