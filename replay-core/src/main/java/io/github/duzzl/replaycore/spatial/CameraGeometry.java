package io.github.duzzl.replaycore.spatial;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure camera geometry and classification helpers shared by shot collision checks and {@code check_camera}.
 * Kept free of Minecraft classes so every calculation can be unit-tested directly.
 */
public final class CameraGeometry {
	/** Effective light level (0-15) at or below which a scene renders dark (unlit Overworld midnight outdoors is 4). */
	public static final int DARK_LIGHT = 4;

	/** Maximum distance in blocks for the foreground frustum occlusion probe. */
	public static final double FOREGROUND_MAX_DISTANCE = 2.0;

	/** Share of foreground probe rays that triggers {@code foreground_blocked} (2 of 9 rays = 22.2%). */
	public static final double FOREGROUND_BLOCKED_SHARE = 0.22;

	/** Minimum comfortable clearance to nearby opaque geometry before warning {@code too_close_to_wall}. */
	public static final double WALL_CLEARANCE_WARN_BLOCKS = 0.5;

	/** Search radius in blocks when measuring clearance for {@code check_camera}. */
	public static final double WALL_CLEARANCE_SEARCH_BLOCKS = 2.0;

	/** Share of view rays hitting unloaded chunks that adds an {@code unloaded_view} warning in {@code check_camera}. */
	public static final double UNLOADED_VIEW_WARN_SHARE = 0.10;

	/** Replay-time span above which shot collision checks probe multiple replay timestamps. */
	public static final long MULTI_TIME_THRESHOLD_MS = 10_000;
	/** Target spacing between replay-time probes on long shots. */
	public static final long MULTI_TIME_STEP_MS = 10_000;
	/** Cap on replay-time seeks per shot so very long timelapses stay fast. */
	public static final int MAX_TIME_BUCKETS = 12;

	/** Frustum grid dimensions for the foreground occlusion probe (3x3 = 9 rays, index 4 is center). */
	public static final int FOREGROUND_GRID_COLS = 3;
	public static final int FOREGROUND_GRID_ROWS = 3;
	public static final double FOREGROUND_GRID_MARGIN = 0.75;

	private CameraGeometry() {
	}

	/** Effective light at a block: sky light reduced by the world's sky darkening, compared against block light. */
	public static int effectiveLight(int skyLight, int skyDarken, int blockLight) {
		int effectiveSky = Math.max(0, skyLight - Math.max(0, skyDarken));
		return Math.max(effectiveSky, Math.max(0, blockLight));
	}

	/** True when {@code effectiveLight} renders near-black / unlit night outdoors. */
	public static boolean isDark(int effectiveLight) {
		return effectiveLight <= DARK_LIGHT;
	}

	/** Horizontal half-FOV in degrees derived from vertical FOV (degrees) and frame aspect ratio (width / height). */
	public static double halfFovX(double verticalFovDeg, double aspect) {
		double clampedFov = Math.max(1.0, Math.min(170.0, verticalFovDeg));
		double halfYRad = Math.toRadians(clampedFov / 2.0);
		return Math.toDegrees(Math.atan(Math.tan(halfYRad) * Math.max(0.1, aspect)));
	}

	/**
	 * Normalized forward, screen-right and camera-up basis vectors in Minecraft world coordinates
	 * (yaw 0 = +Z south, 90 = -X west, pitch +90 = -Y down, -90 = +Y up).
	 */
	public static double[][] cameraBasis(double yawDeg, double pitchDeg, double rollDeg) {
		double yaw = Math.toRadians(yawDeg);
		double pitch = Math.toRadians(Math.max(-89.9, Math.min(89.9, pitchDeg)));
		double cosPitch = Math.cos(pitch);
		double fx = -Math.sin(yaw) * cosPitch;
		double fy = -Math.sin(pitch);
		double fz = Math.cos(yaw) * cosPitch;

		// Screen right = forward x worldUp(0, 1, 0), normalized in the horizontal plane.
		double rx = -Math.cos(yaw);
		double ry = 0.0;
		double rz = -Math.sin(yaw);

		// Camera up = right x forward (unit length since right and forward are orthonormal).
		double ux = ry * fz - rz * fy;
		double uy = rz * fx - rx * fz;
		double uz = rx * fy - ry * fx;

		if (Math.abs(rollDeg) > 1e-6) {
			double roll = Math.toRadians(rollDeg);
			double cr = Math.cos(roll);
			double sr = Math.sin(roll);
			double nrx = rx * cr + ux * sr;
			double nry = ry * cr + uy * sr;
			double nrz = rz * cr + uz * sr;
			double nux = -rx * sr + ux * cr;
			double nuy = -ry * sr + uy * cr;
			double nuz = -rz * sr + uz * cr;
			rx = nrx;
			ry = nry;
			rz = nrz;
			ux = nux;
			uy = nuy;
			uz = nuz;
		}
		return new double[][]{{fx, fy, fz}, {rx, ry, rz}, {ux, uy, uz}};
	}

	/**
	 * Unit direction vectors for a pinhole grid inside the view frustum.
	 *
	 * @param gridCols number of columns (>= 1)
	 * @param gridRows number of rows (>= 1)
	 * @param margin   fraction of the half-frustum extent covered (0..1; e.g. 0.75 keeps rays comfortably inside frame)
	 */
	public static List<double[]> frustumRays(double yawDeg, double pitchDeg, double rollDeg, double verticalFovDeg,
											 double aspect, int gridCols, int gridRows, double margin) {
		int cols = Math.max(1, gridCols);
		int rows = Math.max(1, gridRows);
		double clampedFov = Math.max(1.0, Math.min(170.0, verticalFovDeg));
		double tanHalfY = Math.tan(Math.toRadians(clampedFov / 2.0));
		double tanHalfX = tanHalfY * Math.max(0.1, aspect);
		double[][] basis = cameraBasis(yawDeg, pitchDeg, rollDeg);
		double[] f = basis[0];
		double[] r = basis[1];
		double[] u = basis[2];

		List<double[]> rays = new ArrayList<>(cols * rows);
		for (int iy = 0; iy < rows; iy++) {
			double ny = rows == 1 ? 0.0 : (-1.0 + 2.0 * iy / (rows - 1)) * margin;
			double v = ny * tanHalfY;
			for (int ix = 0; ix < cols; ix++) {
				double nx = cols == 1 ? 0.0 : (-1.0 + 2.0 * ix / (cols - 1)) * margin;
				double h = nx * tanHalfX;
				double dx = f[0] + h * r[0] + v * u[0];
				double dy = f[1] + h * r[1] + v * u[1];
				double dz = f[2] + h * r[2] + v * u[2];
				double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
				rays.add(new double[]{dx / len, dy / len, dz / len});
			}
		}
		return rays;
	}

	/**
	 * Reach of the foreground occlusion probe in blocks: up to {@value #FOREGROUND_MAX_DISTANCE} blocks, and strictly
	 * under half the target distance when a look target is known so the target itself is never flagged as foreground.
	 */
	public static double foregroundProbeDistance(Double targetDistance) {
		if (targetDistance == null || !Double.isFinite(targetDistance)) {
			return FOREGROUND_MAX_DISTANCE;
		}
		return Math.min(FOREGROUND_MAX_DISTANCE, Math.max(0.0, targetDistance * 0.45));
	}

	/** True when the foreground probe indicates an object right in front of the lens. */
	public static boolean isForegroundBlocked(double blockedShare, boolean centerBlocked) {
		return centerBlocked || blockedShare >= FOREGROUND_BLOCKED_SHARE;
	}

	/**
	 * Tolerance (in blocks from the target) within which an opaque hit still counts as seeing the target (ground or
	 * front surface of a build). Scales down at close range so a blocker 2-3 blocks in front of the target in a small
	 * room is caught, while keeping ground/hill targets working at outdoor distances.
	 */
	public static double targetTolerance(double distanceToTarget) {
		if (!Double.isFinite(distanceToTarget) || distanceToTarget <= 0.0) {
			return 0.0;
		}
		double scaled = Math.min(3.5, Math.max(1.0, distanceToTarget * 0.15));
		return Math.min(distanceToTarget * 0.30, Math.max(scaled, distanceToTarget * 0.05));
	}

	/** Shortest Euclidean distance from point {@code (px, py, pz)} to an axis-aligned bounding box (0 if inside). */
	public static double pointToBoxDistance(double px, double py, double pz,
											double minX, double minY, double minZ,
											double maxX, double maxY, double maxZ) {
		double dx = px < minX ? minX - px : px > maxX ? px - maxX : 0.0;
		double dy = py < minY ? minY - py : py > maxY ? py - maxY : 0.0;
		double dz = pz < minZ ? minZ - pz : pz > maxZ ? pz - maxZ : 0.0;
		return Math.sqrt(dx * dx + dy * dy + dz * dz);
	}

	/** One replay timestamp and the indices of shot pose samples checked against the world at that timestamp. */
	public record TimeBucket(int replayTimeMs, List<Integer> sampleIndices) {
	}

	/**
	 * Splits shot pose samples across one or more replay timestamps. Short shots (<= 10 s replay span) check once at
	 * the middle; longer shots probe start, intermediate (~every 10 s) and end timestamps in ascending replay order,
	 * assigning each pose sample to its nearest timestamp.
	 */
	public static List<TimeBucket> collisionCheckBuckets(long replayStartMs, long replayEndMs, List<Long> videoTimesMs,
														 long durationMs) {
		if (videoTimesMs.isEmpty()) {
			return List.of();
		}
		long low = Math.min(replayStartMs, replayEndMs);
		long high = Math.max(replayStartMs, replayEndMs);
		long span = high - low;

		List<Integer> checkTimes = new ArrayList<>();
		if (span <= MULTI_TIME_THRESHOLD_MS) {
			checkTimes.add((int) Math.round((replayStartMs + replayEndMs) / 2.0));
		} else {
			int count = (int) Math.min(MAX_TIME_BUCKETS, Math.max(3, Math.ceil((double) span / MULTI_TIME_STEP_MS) + 1));
			for (int i = 0; i < count; i++) {
				int t = (int) Math.round(low + (double) span * i / (count - 1));
				if (checkTimes.isEmpty() || checkTimes.getLast() != t) {
					checkTimes.add(t);
				}
			}
		}

		List<List<Integer>> grouped = new ArrayList<>(checkTimes.size());
		for (int i = 0; i < checkTimes.size(); i++) {
			grouped.add(new ArrayList<>());
		}
		for (int i = 0; i < videoTimesMs.size(); i++) {
			double frac = durationMs <= 0 ? 0.5 : Math.max(0.0, Math.min(1.0, (double) videoTimesMs.get(i) / durationMs));
			double replayMs = replayStartMs + (replayEndMs - replayStartMs) * frac;
			int best = 0;
			double bestDiff = Math.abs(checkTimes.get(0) - replayMs);
			for (int b = 1; b < checkTimes.size(); b++) {
				double diff = Math.abs(checkTimes.get(b) - replayMs);
				if (diff < bestDiff) {
					bestDiff = diff;
					best = b;
				}
			}
			grouped.get(best).add(i);
		}

		List<TimeBucket> buckets = new ArrayList<>();
		for (int b = 0; b < checkTimes.size(); b++) {
			if (!grouped.get(b).isEmpty()) {
				buckets.add(new TimeBucket(checkTimes.get(b), grouped.get(b)));
			}
		}
		return buckets;
	}

	/** Summary of one sampled camera pose along a shot path. */
	public record PathSample(String status, String blockerBlock, Double blockerDistance, Double clearanceBlocks) {
		public static PathSample ok() {
			return new PathSample("ok", null, null, null);
		}
	}

	/**
	 * Groups per-sample path checks into human-readable problem strings, matching {@code PathCheck.group} while adding
	 * block id and distance for {@code foreground_blocked} and minimum clearance for {@code too_close_to_wall}.
	 */
	public static List<String> groupCameraIssues(List<Long> times, List<PathSample> samples, List<double[]> positions) {
		List<String> problems = new ArrayList<>();
		int i = 0;
		while (i < samples.size()) {
			String status = samples.get(i).status();
			if ("ok".equals(status)) {
				i++;
				continue;
			}
			int j = i;
			while (j + 1 < samples.size() && status.equals(samples.get(j + 1).status())) {
				j++;
			}
			double[] p = positions.get((i + j) / 2);
			String detail = issueDetail(status, samples, i, j);
			problems.add(String.format(Locale.ROOT, "%s%s from %.2f s to %.2f s (around %d, %d, %d)",
					status, detail, times.get(i) / 1000.0, times.get(j) / 1000.0,
					Math.round(p[0]), Math.round(p[1]), Math.round(p[2])));
			i = j + 1;
		}
		return problems;
	}

	private static String issueDetail(String status, List<PathSample> samples, int from, int to) {
		if ("foreground_blocked".equals(status)) {
			String block = null;
			double minDist = Double.POSITIVE_INFINITY;
			for (int k = from; k <= to; k++) {
				PathSample s = samples.get(k);
				if (s.blockerDistance() != null && s.blockerDistance() < minDist) {
					minDist = s.blockerDistance();
					block = s.blockerBlock();
				}
			}
			if (block != null && Double.isFinite(minDist)) {
				return String.format(Locale.ROOT, " (%s at %.2f m)", block, minDist);
			}
		} else if ("too_close_to_wall".equals(status)) {
			double minClearance = Double.POSITIVE_INFINITY;
			for (int k = from; k <= to; k++) {
				PathSample s = samples.get(k);
				if (s.clearanceBlocks() != null && s.clearanceBlocks() < minClearance) {
					minClearance = s.clearanceBlocks();
				}
			}
			if (Double.isFinite(minClearance)) {
				return String.format(Locale.ROOT, " (%.2f m)", minClearance);
			}
		}
		return "";
	}

	/** Classifies a {@code check_camera} issue list into {@code ok}, {@code warn}, or {@code blocked}. */
	public static String classifyStatus(List<String> issues) {
		if (issues == null || issues.isEmpty()) {
			return "ok";
		}
		for (String issue : issues) {
			switch (issue) {
				case "outside_world", "unloaded", "inside_block", "in_fluid", "foreground_blocked", "target_hidden" -> {
					return "blocked";
				}
				default -> {
				}
			}
		}
		return "warn";
	}
}
