package io.github.duzzl.replaycore.brief;

import io.github.duzzl.replaycore.analysis.ReplayAnalysis;
import io.github.duzzl.replaycore.shots.Shot;
import io.github.duzzl.replaycore.spatial.CameraCandidates;
import io.github.duzzl.replaycore.spatial.CameraFraming;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Timelapse: one slow orbit (or static view) around the largest build over a long replay range, with the
 * time speed computed from range and duration. Fallbacks when there is no building activity are reported.
 */
final class TimelapsePlanner implements PresetPlanner {
	static final double STATIC_BUILD_WARNING = 60;
	static final double MOVING_BUILD_WARNING = 30;
	static final double STATIC_OTHER_WARNING = 20;
	static final double MOVING_OTHER_WARNING = 8;
	static final String DIMENSION_NOTE = "The replay range was narrowed to one dimension: the camera cannot follow a dimension "
			+ "change. Set time_range (replays[0].time_range) to choose another part.";

	@Override
	public Result plan(Brief brief, Context context) throws NoMatchException {
		List<String> notes = new ArrayList<>();
		long[] range = PlannerSupport.range(brief, context);
		boolean autoRange = brief.timeRange() == null;

		double[] center;
		int[] bounds;
		Optional<ReplayAnalysis.BlockCluster> build = context.analysis().blockClusters.stream()
				.filter(c -> c.playerNearbyRatio >= 0.5 && c.changes() >= 16)
				.filter(c -> c.endMs >= range[0] && c.startMs <= range[1])
				.max(Comparator.comparingInt(ReplayAnalysis.BlockCluster::changes));
		if (build.isPresent()) {
			ReplayAnalysis.BlockCluster c = build.get();
			center = new double[]{(c.minX + c.maxX + 1) / 2.0, (c.minY + c.maxY + 1) / 2.0, (c.minZ + c.maxZ + 1) / 2.0};
			bounds = new int[]{c.minX, c.minY, c.minZ, c.maxX, c.maxY, c.maxZ};
			notes.add(String.format(Locale.ROOT, "Focus: largest build (%d blocks placed, %d broken) around (%d, %d, %d).", c.placed, c.broken,
					Math.round(center[0]), Math.round(center[1]), Math.round(center[2])));
			if (autoRange) {
				range[0] = Math.max(0, c.startMs - 2000);
				range[1] = Math.min(context.replayDurationMs(), c.endMs + 2000);
				if (PlannerSupport.clampToOneDimension(range, context.analysis(), context.replayDurationMs(), c.dimension)) {
					notes.add(DIMENSION_NOTE);
				}
			}
		} else {
			if (autoRange && PlannerSupport.clampToOneDimension(range, context.analysis(), context.replayDurationMs(), null)) {
				notes.add(DIMENSION_NOTE);
			}
			double[][] area = playerArea(context, range);
			if (area != null) {
				center = area[0];
				bounds = new int[]{(int) area[1][0], (int) area[1][1], (int) area[1][2], (int) area[1][3], (int) area[1][4], (int) area[1][5]};
				notes.add(String.format(Locale.ROOT, "No building activity was found (no block changes with a player nearby). Fallback: "
						+ "the area where players spent their time, around (%d, %d, %d). If that is not wanted, change time_range "
						+ "or the preset, or add the shot yourself (add_shot with a target).", Math.round(center[0]), Math.round(center[1]), Math.round(center[2])));
			} else {
				throw new NoMatchException("No building activity and no player positions in the selected range; nothing to orbit.",
						PlannerSupport.alternatives(context, range));
			}
		}

		if (!autoRange && PlannerSupport.crossesDimensionChange(range, context.analysis())) {
			notes.add("Warning: the time_range crosses a dimension change. The camera stays at the same coordinates, so after "
					+ "the change it shows another dimension. Narrow time_range to one dimension (see find_events type dimension_change).");
		}
		long rangeLength = range[1] - range[0];
		if (rangeLength < 1000) {
			throw new NoMatchException("The selected replay range is shorter than one second.", PlannerSupport.alternatives(context, range));
		}
		long videoMs = Math.round(brief.duration() * 1000);
		double speed;
		if (brief.timeSpeed() == null) {
			speed = (double) rangeLength / videoMs;
		} else {
			speed = brief.timeSpeed();
			videoMs = Math.min(videoMs, Math.round(rangeLength / speed));
			range[1] = range[0] + Math.round(videoMs * speed);
		}
		boolean hasBuild = build.isPresent();
		boolean movingCamera = !"static".equals(brief.cameraStyle());
		double speedThreshold = hasBuild
				? (movingCamera ? MOVING_BUILD_WARNING : STATIC_BUILD_WARNING)
				: (movingCamera ? MOVING_OTHER_WARNING : STATIC_OTHER_WARNING);
		String modeLabel = (movingCamera ? "moving" : "static") + (hasBuild ? " build" : " non-build") + " timelapse";
		if (speed > speedThreshold) {
			String motionHint = movingCamera && speed > MOVING_OTHER_WARNING
					? " Moving cameras at high timelapse speed carry MOTION_SICKNESS_RISK; consider camera_style \"static\","
					: " Consider";
			notes.add(String.format(Locale.ROOT,
					"Warning: time speed %.0fx is above %.0fx (%s); changes will flicker.%s a narrower time_range (replays[0].time_range) or a longer duration.",
					speed, speedThreshold, modeLabel, motionHint));
		} else {
			notes.add(String.format(Locale.ROOT, "Time speed %.1fx: %.0f s of replay in %.1f s of video.", speed, rangeLength / 1000.0, videoMs / 1000.0));
		}

		Shot shot = new Shot();
		shot.replayStartMs = range[0];
		shot.replayEndMs = range[1];
		shot.durationMs = videoMs;
		shot.target = center;
		shot.bounds = bounds;
		double height = brief.heightOffset() != null ? brief.heightOffset() : 15;
		double radius;
		if (brief.orbitRadius() != null) {
			radius = brief.orbitRadius();
		} else {
			double fov = brief.fov() != null ? brief.fov() : CameraCandidates.DEFAULT_FOV;
			CameraFraming.Box box = CameraFraming.Box.fromBlockBounds(bounds);
			double fit = CameraFraming.fitDistance(box, fov, brief.aspects(), CameraFraming.DEFAULT_FILL, 25);
			radius = Math.max(16, fit);
		}
		if ("static".equals(brief.cameraStyle())) {
			shot.type = "static";
			double a = Math.toRadians(315);
			shot.position = new double[]{center[0] - Math.sin(a) * radius, center[1] + height, center[2] + Math.cos(a) * radius};
		} else {
			shot.type = "orbit";
			shot.radius = radius;
			shot.height = height;
			shot.degrees = brief.orbitDegrees() != null ? brief.orbitDegrees() : 90;
			shot.startAngle = 315.0;
		}
		return new Result(List.of(shot), notes);
	}

	/** Center and bounds of all player samples in the range, or null without samples. */
	private static double[][] playerArea(Context context, long[] range) {
		double sx = 0;
		double sy = 0;
		double sz = 0;
		int n = 0;
		double[] b = {Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
		for (List<double[]> path : context.analysis().playerPaths.values()) {
			for (double[] p : path) {
				if (p[0] < range[0] || p[0] > range[1]) {
					continue;
				}
				sx += p[1];
				sy += p[2];
				sz += p[3];
				n++;
				for (int i = 0; i < 3; i++) {
					b[i] = Math.min(b[i], p[i + 1]);
					b[i + 3] = Math.max(b[i + 3], p[i + 1]);
				}
			}
		}
		if (n == 0) {
			return null;
		}
		double[] center = {sx / n, sy / n, sz / n};
		// at least 16 blocks wide so the orbit does not hug a single standing player
		for (int i = 0; i < 3; i++) {
			if (b[i + 3] - b[i] < 16) {
				b[i] = center[i] - 8;
				b[i + 3] = center[i] + 8;
			}
		}
		return new double[][]{center, b};
	}
}
