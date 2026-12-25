package io.github.duzzl.replaycore.shots;

import io.github.duzzl.replaycore.spatial.CameraCandidates;
import io.github.duzzl.replaycore.spatial.CameraFraming;
import io.github.duzzl.replaycore.spatial.LookAngles;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Computes camera keyframes for a shot in video time (eye positions). Pure: actor positions come from
 * {@link ActorPaths}. Keys are dense enough (at most 0.5 s or 15 degrees apart; 0.25 s for track) that spline
 * interpolation stays close to the intended path.
 */
public final class ShotMath {
	public static final List<String> TYPES = List.of("establishing", "follow", "orbit", "over_shoulder", "dolly", "path", "static", "track");
	static final long MAX_KEY_SPACING_MS = 500;
	static final long TRACK_KEY_SPACING_MS = 250;
	private static final int MAX_TRACK_STEPS = 1_200;
	static final double MAX_DEGREES_PER_KEY = 15;
	public static final double EYE_HEIGHT = 1.62;
	public static final double DEFAULT_MIN_PITCH = -60.0;
	public static final double DEFAULT_MAX_PITCH = 60.0;
	public static final double DEFAULT_LOOK_SMOOTHING_SECONDS = 0.4;
	private static final double OVERHEAD_HORIZ_EPS = 0.25;
	private static final double MAX_LEAD_OFFSET_BLOCKS = 50.0;
	/** How far before a shot the last walking direction of an actor that stands still is looked for. */
	private static final long HEADING_SEARCH_MS = 60_000;
	private static final long HEADING_SEARCH_STEP_MS = 500;
	public static final int MAX_WAYPOINTS = 64;
	public static final List<String> EASES = List.of("none", "in", "out", "in_out");
	/** Samples per waypoint segment when measuring the length of a path curve. */
	private static final int CURVE_SAMPLES = 24;

	/** Player and tracked non-player entity positions over replay time, from the analysis. */
	public interface ActorPaths {
		/** Position [x, y, z] at the given replay time, interpolated within active presence; null if unknown or in a despawn gap. */
		double[] at(String actor, long replayMs);

		/** Horizontal heading in degrees (Minecraft yaw) the actor moves toward around that time, or null if still. */
		Double heading(String actor, long replayMs);

		/** Optional human-readable description of why {@code actor} has no position at {@code replayMs} (e.g. a despawn gap). */
		default String gapAt(String actor, long replayMs) {
			return null;
		}

		/** Eye/target height above feet in blocks (default 1.62 for players; smaller for mobs/minecarts/items). */
		default double eyeHeight(String actor) {
			return EYE_HEIGHT;
		}
	}

	private ShotMath() {
	}

	/** @return keys relative to the shot start; adds warnings to the shot (default 70 deg FOV, 16:9) */
	public static List<CameraKey> keys(Shot shot, ActorPaths actors) {
		return keys(shot, actors, CameraCandidates.DEFAULT_FOV, List.of(CameraFraming.SIXTEEN_BY_NINE));
	}

	/**
	 * Computes camera keyframes for {@code shot}, using {@code defaultFov} and {@code aspects} when deriving default
	 * distances (e.g. orbit/establishing radius when omitted).
	 */
	public static List<CameraKey> keys(Shot shot, ActorPaths actors, double defaultFov, List<CameraFraming.Aspect> aspects) {
		String type = shot.type.toLowerCase(Locale.ROOT);
		double fov = shot.fov != null ? shot.fov : defaultFov;
		List<CameraFraming.Aspect> effectiveAspects = aspects != null && !aspects.isEmpty()
				? aspects : List.of(CameraFraming.SIXTEEN_BY_NINE);
		List<CameraKey> keys = switch (type) {
			case "static" -> staticShot(shot);
			case "dolly" -> dolly(shot);
			case "path" -> path(shot);
			case "orbit" -> orbit(shot, false, fov, effectiveAspects);
			case "establishing" -> orbit(shot, true, fov, effectiveAspects);
			case "follow" -> follow(shot, actors, false);
			case "over_shoulder" -> follow(shot, actors, true);
			case "track" -> track(shot, actors);
			default -> throw new IllegalArgumentException("Unknown shot type '" + shot.type + "', valid: " + TYPES);
		};
		return PathTools.unwrapYaw(keys);
	}

	private static List<CameraKey> staticShot(Shot shot) {
		double[] p = require(shot.position, "position");
		double[] look = shot.lookAt != null ? shot.lookAt : shot.target;
		LookAngles angles = look != null ? LookAngles.between(p[0], p[1], p[2], look[0], look[1], look[2]) : new LookAngles(0, 0);
		return List.of(key(0, p, angles), key(shot.durationMs, p, angles));
	}

	private static List<CameraKey> dolly(Shot shot) {
		double[] from = require(shot.from, "from");
		double[] to = require(shot.to, "to");
		return along(shot, List.of(from, to));
	}

	/** A smooth curve (Catmull-Rom) through the waypoints, travelled at constant speed. */
	private static List<CameraKey> path(Shot shot) {
		return along(shot, buildCurve(shot.waypoints, "a path shot"));
	}

	private static List<double[]> buildCurve(List<double[]> waypoints, String context) {
		if (waypoints == null || waypoints.size() < 2) {
			throw new IllegalArgumentException("waypoints (at least 2 points with x, y, z) are required for " + context);
		}
		if (waypoints.size() > MAX_WAYPOINTS) {
			throw new IllegalArgumentException("At most " + MAX_WAYPOINTS + " waypoints are allowed for " + context);
		}
		List<double[]> points = new ArrayList<>();
		for (double[] waypoint : waypoints) {
			double[] p = require(waypoint, "every waypoint");
			// Repeated points would make the curve stall and the travel direction undefined.
			if (points.isEmpty() || distance(points.getLast(), p) > 1e-6) {
				points.add(p);
			}
		}
		if (points.size() < 2) {
			throw new IllegalArgumentException("The waypoints of " + context + " must not all be the same point");
		}
		List<double[]> curve = new ArrayList<>();
		for (int i = 0; i < points.size() - 1; i++) {
			double[] p0 = points.get(Math.max(0, i - 1));
			double[] p1 = points.get(i);
			double[] p2 = points.get(i + 1);
			double[] p3 = points.get(Math.min(points.size() - 1, i + 2));
			for (int j = 0; j < CURVE_SAMPLES; j++) {
				curve.add(catmullRom(p0, p1, p2, p3, (double) j / CURVE_SAMPLES));
			}
		}
		curve.add(points.getLast());
		return curve;
	}

	/**
	 * Keys along a polyline at constant speed (eased if asked). The camera looks at look_at/target if given,
	 * otherwise along the travel direction at the shot's fixed pitch.
	 */
	private static List<CameraKey> along(Shot shot, List<double[]> line) {
		double[] look = shot.lookAt != null ? shot.lookAt : shot.target;
		double[] lengths = polylineLengths(line);
		double total = lengths[line.size() - 1];
		float pitch = shot.pitch == null ? 0 : shot.pitch.floatValue();
		int steps = steps(shot.durationMs);
		List<CameraKey> keys = new ArrayList<>();
		for (int i = 0; i <= steps; i++) {
			double f = (double) i / steps;
			double s = ease(shot.ease, f) * total;
			double[] p = at(line, lengths, s);
			LookAngles angles;
			if (look != null) {
				angles = LookAngles.between(p[0], p[1], p[2], look[0], look[1], look[2]);
			} else {
				double step = Math.max(0.05, total / 200);
				double[] a = at(line, lengths, Math.max(0, s - step));
				double[] b = at(line, lengths, Math.min(total, s + step));
				angles = new LookAngles(LookAngles.between(a[0], a[1], a[2], b[0], b[1], b[2]).yaw(), pitch);
			}
			keys.add(key(Math.round(shot.durationMs * f), p, angles));
		}
		return keys;
	}

	private static double[] polylineLengths(List<double[]> line) {
		double[] lengths = new double[line.size()];
		for (int i = 1; i < line.size(); i++) {
			lengths[i] = lengths[i - 1] + distance(line.get(i - 1), line.get(i));
		}
		return lengths;
	}

	/** Point at arc length s on a polyline with cumulative lengths. */
	private static double[] at(List<double[]> line, double[] lengths, double s) {
		int i = 1;
		while (i < line.size() - 1 && lengths[i] < s) {
			i++;
		}
		double span = lengths[i] - lengths[i - 1];
		return lerp(line.get(i - 1), line.get(i), span <= 0 ? 0 : Math.max(0, Math.min(1, (s - lengths[i - 1]) / span)));
	}

	static double ease(String ease, double f) {
		if (ease == null) {
			return f;
		}
		return switch (ease) {
			case "in" -> f * f;
			case "out" -> 1 - (1 - f) * (1 - f);
			case "in_out" -> f * f * (3 - 2 * f);
			default -> f;
		};
	}

	private static double[] catmullRom(double[] p0, double[] p1, double[] p2, double[] p3, double t) {
		double[] result = new double[3];
		for (int k = 0; k < 3; k++) {
			double a = 2 * p1[k];
			double b = p2[k] - p0[k];
			double c = 2 * p0[k] - 5 * p1[k] + 4 * p2[k] - p3[k];
			double d = -p0[k] + 3 * p1[k] - 3 * p2[k] + p3[k];
			result[k] = 0.5 * (a + b * t + c * t * t + d * t * t * t);
		}
		return result;
	}

	private static double distance(double[] a, double[] b) {
		return Math.sqrt(Math.pow(b[0] - a[0], 2) + Math.pow(b[1] - a[1], 2) + Math.pow(b[2] - a[2], 2));
	}

	/**
	 * Derives an FOV/aspect/height-aware horizontal orbit radius for {@code shot} when {@code shot.radius} is omitted.
	 */
	public static double defaultOrbitRadius(Shot shot, boolean establishing, double fovDeg, List<CameraFraming.Aspect> aspects) {
		double[] target = shot.target != null ? shot.target : new double[]{0, 0, 0};
		CameraFraming.Box box = shot.bounds != null && shot.bounds.length == 6
				? CameraFraming.Box.fromBlockBounds(shot.bounds)
				: CameraFraming.Box.fromTarget(target[0], target[1], target[2], 4, 4);
		double fill = establishing ? CameraCandidates.ESTABLISHING_FILL : CameraFraming.DEFAULT_FILL;
		double elevDeg = establishing ? 35.0 : 26.6;
		double fit = CameraFraming.fitDistance(box, fovDeg, aspects, fill, elevDeg);
		double horizontal = fit * Math.cos(Math.toRadians(elevDeg));
		return establishing ? Math.max(32, horizontal) : Math.max(8, horizontal);
	}

	/**
	 * Orbit: circle of radius around the target at a height, turning by degrees (negative = counter-clockwise
	 * seen from above). Establishing: a wide, high arc that slowly descends while looking at the target.
	 */
	private static List<CameraKey> orbit(Shot shot, boolean establishing, double fovDeg, List<CameraFraming.Aspect> aspects) {
		double[] target = require(shot.target, "target (or scene_id)");
		double radius = shot.radius != null ? shot.radius : defaultOrbitRadius(shot, establishing, fovDeg, aspects);
		double degrees = shot.degrees != null ? shot.degrees : establishing ? 60 : 90;
		double start = shot.startAngle != null ? shot.startAngle : 0;
		double heightStart = shot.height != null ? shot.height : establishing ? radius * 0.8 : radius * 0.5;
		double heightEnd = establishing && shot.height == null ? radius * 0.45 : heightStart;
		int steps = Math.max(steps(shot.durationMs), (int) Math.ceil(Math.abs(degrees) / MAX_DEGREES_PER_KEY));
		List<CameraKey> keys = new ArrayList<>();
		for (int i = 0; i <= steps; i++) {
			double f = (double) i / steps;
			double angle = Math.toRadians(start + degrees * f);
			double height = heightStart + (heightEnd - heightStart) * f;
			// angle 0 = camera south of the target, increasing clockwise seen from above (same as camera_candidates)
			double[] p = {target[0] - Math.sin(angle) * radius, target[1] + height, target[2] + Math.cos(angle) * radius};
			keys.add(key(Math.round(shot.durationMs * f), p, LookAngles.between(p[0], p[1], p[2], target[0], target[1], target[2])));
		}
		return keys;
	}

	/**
	 * Track: camera fixed at {@code position} or moving along {@code from..to} / {@code waypoints} while smoothly
	 * panning to keep a moving target (player or non-player entity) in frame.
	 */
	private static List<CameraKey> track(Shot shot, ActorPaths actors) {
		if (shot.actor == null) {
			throw new IllegalArgumentException("actor (or entity_id) is required for track");
		}
		boolean hasFixed = shot.position != null;
		boolean hasDolly = shot.from != null || shot.to != null;
		boolean hasPath = shot.waypoints != null && !shot.waypoints.isEmpty();
		int modes = (hasFixed ? 1 : 0) + (hasDolly ? 1 : 0) + (hasPath ? 1 : 0);
		if (modes != 1) {
			throw new IllegalArgumentException("track requires exactly one camera mode: position (fixed), from+to (dolly), or waypoints (path)");
		}
		List<double[]> line = null;
		double[] lengths = null;
		double totalLength = 0;
		double[] fixedPos = null;
		if (hasFixed) {
			fixedPos = require(shot.position, "position");
		} else if (hasDolly) {
			line = List.of(require(shot.from, "from"), require(shot.to, "to"));
			lengths = polylineLengths(line);
			totalLength = lengths[line.size() - 1];
		} else {
			line = buildCurve(shot.waypoints, "a track shot");
			lengths = polylineLengths(line);
			totalLength = lengths[line.size() - 1];
		}

		double leadSec = shot.leadSeconds != null ? shot.leadSeconds : 0.0;
		double eyeHeight = actors.eyeHeight(shot.actor);
		double aimHeight = shot.height != null ? shot.height : eyeHeight * 0.65;
		int steps = trackSteps(shot.durationMs);
		List<double[]> cameras = new ArrayList<>(steps + 1);
		List<double[]> looks = new ArrayList<>(steps + 1);
		for (int i = 0; i <= steps; i++) {
			double f = (double) i / steps;
			long replay = shot.replayStartMs + Math.round((shot.replayEndMs - shot.replayStartMs) * f);
			double[] actor = actors.at(shot.actor, replay);
			if (actor == null) {
				throw missingActorError(shot, actors, replay);
			}
			double[] cam = hasFixed ? fixedPos : at(line, lengths, ease(shot.ease, f) * totalLength);
			double[] aim = targetWithLead(shot.actor, actors, replay, actor, leadSec);
			cameras.add(cam);
			looks.add(new double[]{aim[0], aim[1] + aimHeight, aim[2]});
		}
		// Keep camera trajectory exact (fixed/dolly/path); smooth only the tracked look target.
		return computeTrackedLookKeys(shot, steps, cameras, looks, false);
	}

	private static List<CameraKey> follow(Shot shot, ActorPaths actors, boolean overShoulder) {
		if (shot.actor == null) {
			throw new IllegalArgumentException("actor is required for " + shot.type);
		}
		double distance = shot.distance != null ? shot.distance : overShoulder ? 2.5 : 6;
		double height = shot.height != null ? shot.height : overShoulder ? 0.4 : 2.5;
		double sideOffset = overShoulder ? ("left".equalsIgnoreCase(shot.side) ? -0.8 : 0.8) : 0;
		double leadSec = shot.leadSeconds != null ? shot.leadSeconds : 0.0;
		double eyeHeight = actors.eyeHeight(shot.actor);
		double followAimOffset = Math.max(0.2, eyeHeight - 0.3);
		int steps = steps(shot.durationMs);
		List<double[]> cameras = new ArrayList<>(steps + 1);
		List<double[]> looks = new ArrayList<>(steps + 1);
		Double lastHeading = null;
		boolean anyStill = false;
		for (int i = 0; i <= steps; i++) {
			double f = (double) i / steps;
			long replay = shot.replayStartMs + Math.round((shot.replayEndMs - shot.replayStartMs) * f);
			double[] actor = actors.at(shot.actor, replay);
			if (actor == null) {
				throw missingActorError(shot, actors, replay);
			}
			Double heading = null;
			if (overShoulder && shot.lookAt != null) {
				// Anchor the shoulder axis to actor -> look_at so walking backwards never places the camera in front of the face.
				double ldx = shot.lookAt[0] - actor[0];
				double ldz = shot.lookAt[2] - actor[2];
				if (Math.hypot(ldx, ldz) >= 0.05) {
					heading = Math.toDegrees(Math.atan2(-ldx, ldz));
				}
			}
			if (heading == null) {
				heading = actors.heading(shot.actor, replay);
				if (heading == null) {
					anyStill = true;
					heading = lastHeading != null ? lastHeading : shot.startAngle != null ? shot.startAngle : restingHeading(shot, actors);
				}
			}
			lastHeading = heading;
			double yaw = Math.toRadians(heading);
			// Minecraft forward vector for yaw: (-sin, cos); right vector: (-cos, -sin)
			double fx = -Math.sin(yaw);
			double fz = Math.cos(yaw);
			double rx = -Math.cos(yaw);
			double rz = -Math.sin(yaw);
			double eyeY = actor[1] + eyeHeight;
			double[] camera = {actor[0] - fx * distance + rx * sideOffset, eyeY + height, actor[2] - fz * distance + rz * sideOffset};
			double[] aim = targetWithLead(shot.actor, actors, replay, actor, leadSec);
			double[] look = overShoulder
					? (shot.lookAt != null ? shot.lookAt : new double[]{aim[0] + fx * 10, aim[1] + eyeHeight, aim[2] + fz * 10})
					: new double[]{aim[0], aim[1] + followAimOffset, aim[2]};
			cameras.add(camera);
			looks.add(look);
		}
		if (anyStill) {
			shot.warnings.add("The actor stands still for part of the shot; the camera keeps the last movement direction"
					+ " (or start_angle) there.");
		}
		return computeTrackedLookKeys(shot, steps, cameras, looks, true);
	}

	/**
	 * Which way an actor faces that stands still when the shot starts: the way it last walked before (most players look
	 * where they came to a halt), else the way it walks off during the shot, else south.
	 */
	private static double restingHeading(Shot shot, ActorPaths actors) {
		for (long back = HEADING_SEARCH_STEP_MS; back <= HEADING_SEARCH_MS && back <= shot.replayStartMs; back += HEADING_SEARCH_STEP_MS) {
			long replay = shot.replayStartMs - back;
			if (actors.at(shot.actor, replay) == null) {
				break;
			}
			Double heading = actors.heading(shot.actor, replay);
			if (heading != null) {
				return heading;
			}
		}
		for (long replay = shot.replayStartMs; replay <= shot.replayEndMs; replay += HEADING_SEARCH_STEP_MS) {
			Double heading = actors.heading(shot.actor, replay);
			if (heading != null) {
				return heading;
			}
		}
		return 0;
	}

	private static List<CameraKey> computeTrackedLookKeys(Shot shot, int steps, List<double[]> cameras,
														  List<double[]> looks, boolean smoothCamera) {
		double minPitch = shot.minPitch != null ? shot.minPitch : DEFAULT_MIN_PITCH;
		double maxPitch = shot.maxPitch != null ? shot.maxPitch : DEFAULT_MAX_PITCH;
		if (minPitch < -90.0 || maxPitch > 90.0 || minPitch > maxPitch) {
			throw new IllegalArgumentException("min_pitch must be <= max_pitch and within [-90, 90]");
		}
		if (shot.maxTurnDegPerSec != null && shot.maxTurnDegPerSec <= 0) {
			throw new IllegalArgumentException("max_turn_deg_per_sec must be > 0");
		}
		double smoothSec = shot.lookSmoothingSeconds != null ? shot.lookSmoothingSeconds : DEFAULT_LOOK_SMOOTHING_SECONDS;
		if (smoothSec < 0) {
			throw new IllegalArgumentException("look_smoothing_seconds must be >= 0");
		}
		List<double[]> finalCameras = (smoothCamera && smoothSec > 0)
				? PathTools.smoothByTime(cameras, shot.durationMs, smoothSec)
				: cameras;
		List<double[]> finalLooks = smoothSec > 0
				? PathTools.smoothByTime(looks, shot.durationMs, smoothSec)
				: looks;

		List<CameraKey> keys = new ArrayList<>(steps + 1);
		// Seed prevYaw from the first non-overhead key so an overhead start does not snap from 0 deg.
		Float prevYaw = null;
		for (int i = 0; i <= steps; i++) {
			double[] p = finalCameras.get(i);
			double[] l = finalLooks.get(i);
			if (Math.hypot(l[0] - p[0], l[2] - p[2]) >= OVERHEAD_HORIZ_EPS) {
				prevYaw = LookAngles.between(p[0], p[1], p[2], l[0], l[1], l[2]).yaw();
				break;
			}
		}
		for (int i = 0; i <= steps; i++) {
			double[] p = finalCameras.get(i);
			double[] l = finalLooks.get(i);
			double horiz = Math.hypot(l[0] - p[0], l[2] - p[2]);
			LookAngles raw = LookAngles.between(p[0], p[1], p[2], l[0], l[1], l[2]);
			float yaw = (horiz < OVERHEAD_HORIZ_EPS && prevYaw != null) ? prevYaw : raw.yaw();
			float pitch = (float) Math.max(minPitch, Math.min(maxPitch, raw.pitch()));
			prevYaw = yaw;
			keys.add(key(Math.round(shot.durationMs * (double) i / steps), p, new LookAngles(yaw, pitch)));
		}
		List<CameraKey> unwrapped = PathTools.unwrapYaw(keys);
		if (shot.maxTurnDegPerSec != null) {
			return PathTools.limitAngularSpeed(unwrapped, shot.maxTurnDegPerSec, minPitch, maxPitch);
		}
		return unwrapped;
	}

	private static double[] targetWithLead(String actor, ActorPaths actors, long replayMs, double[] current, double leadSec) {
		if (leadSec == 0.0) {
			return current;
		}
		long leadMs = Math.round(leadSec * 1000.0);
		double[] direct = actors.at(actor, replayMs + leadMs);
		if (direct != null) {
			return direct;
		}
		// Fallback near the end of an interval: extrapolate linearly from recent velocity.
		long stepMs = leadSec > 0 ? -250 : 250;
		double[] ref = actors.at(actor, replayMs + stepMs);
		if (ref == null) {
			return current;
		}
		double dtSec = -stepMs / 1000.0;
		double vx = (current[0] - ref[0]) / dtSec;
		double vy = (current[1] - ref[1]) / dtSec;
		double vz = (current[2] - ref[2]) / dtSec;
		double ox = vx * leadSec;
		double oy = vy * leadSec;
		double oz = vz * leadSec;
		double len = Math.sqrt(ox * ox + oy * oy + oz * oz);
		if (len > MAX_LEAD_OFFSET_BLOCKS && len > 0) {
			double s = MAX_LEAD_OFFSET_BLOCKS / len;
			ox *= s;
			oy *= s;
			oz *= s;
		}
		return new double[]{current[0] + ox, current[1] + oy, current[2] + oz};
	}

	private static IllegalArgumentException missingActorError(Shot shot, ActorPaths actors, long replayMs) {
		String gap = actors.gapAt(shot.actor, replayMs);
		if (gap != null) {
			return new IllegalArgumentException(String.format(Locale.ROOT,
					"The actor has no recorded position at replay time %.2f s (%s). Choose a time range where the actor is present (see get_entities_at).",
					replayMs / 1000.0, gap));
		}
		return new IllegalArgumentException("The actor has no recorded position at replay time " + replayMs / 1000.0
				+ " s. Choose a time range in which the actor is present (see get_overview / get_entities_at).");
	}

	private static int steps(long durationMs) {
		return Math.max(1, (int) Math.ceil((double) durationMs / MAX_KEY_SPACING_MS));
	}

	private static int trackSteps(long durationMs) {
		int ideal = Math.max(1, (int) Math.ceil((double) durationMs / TRACK_KEY_SPACING_MS));
		return Math.min(ideal, MAX_TRACK_STEPS);
	}

	/** Half of the horizontal diagonal of the target bounds, at least 2. */
	static double extent(Shot shot) {
		if (shot.bounds == null) {
			return 4;
		}
		double w = shot.bounds[3] - shot.bounds[0] + 1;
		double d = shot.bounds[5] - shot.bounds[2] + 1;
		return Math.max(2, Math.sqrt(w * w + d * d) / 2);
	}

	private static double[] lerp(double[] a, double[] b, double f) {
		return new double[]{a[0] + (b[0] - a[0]) * f, a[1] + (b[1] - a[1]) * f, a[2] + (b[2] - a[2]) * f};
	}

	private static double[] require(double[] value, String name) {
		if (value == null || value.length != 3) {
			throw new IllegalArgumentException(name + " (x, y, z) is required for this shot type");
		}
		return value;
	}

	private static CameraKey key(long time, double[] p, LookAngles angles) {
		return new CameraKey(time, round(p[0]), round(p[1]), round(p[2]), angles.yaw(), Math.max(-90, Math.min(90, angles.pitch())), 0);
	}

	private static double round(double value) {
		return Math.round(value * 1000) / 1000.0;
	}
}
