package io.github.duzzl.replaycore.spatial;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Generates camera positions around a target for a shot type and ranks them with world checks:
 * positions must be loaded, free of blocks and fluids and have line of sight to the target.
 */
public final class CameraCandidates {
	public static final List<String> SHOT_TYPES = List.of("establishing", "orbit", "static", "dolly", "follow", "over_shoulder");
	/** Default vertical FOV used when callers do not pass one. */
	public static final double DEFAULT_FOV = 70.0;
	/** Default target frame fill for establishing shots when fill is omitted. */
	public static final double ESTABLISHING_FILL = 0.4;

	/** Default fill (0 = actor-relative fixed minimum distance), minimum distance, elevation angles and azimuth count. */
	private record Pattern(double defaultFill, double minDistance, double[] elevations, int azimuths, double idealElevation) {
	}

	private static final Map<String, Pattern> PATTERNS = Map.of(
			"establishing", new Pattern(ESTABLISHING_FILL, 24, new double[]{30, 45}, 12, 35),
			"orbit", new Pattern(CameraFraming.DEFAULT_FILL, 8, new double[]{15, 30}, 16, 25),
			"static", new Pattern(CameraFraming.DEFAULT_FILL, 6, new double[]{5, 20, 35}, 12, 20),
			"dolly", new Pattern(CameraFraming.DEFAULT_FILL, 6, new double[]{5, 15, 30}, 12, 15),
			"follow", new Pattern(0, 4, new double[]{10, 20}, 12, 12),
			"over_shoulder", new Pattern(0, 3, new double[]{5, 15}, 12, 8));

	public record Target(double x, double y, double z, int[] bounds) {
		/** Half of the horizontal diagonal of the bounds, at least 2 blocks. */
		double radius() {
			if (bounds == null) {
				return 2;
			}
			double w = bounds[3] - bounds[0] + 1;
			double d = bounds[5] - bounds[2] + 1;
			return Math.max(2, Math.sqrt(w * w + d * d) / 2);
		}

		/** Framing bounding box from explicit bounds, or a fallback box using optional targetHeight. */
		CameraFraming.Box toBox(Double targetHeight) {
			if (bounds != null && bounds.length == 6) {
				return CameraFraming.Box.fromBlockBounds(bounds);
			}
			double h = targetHeight != null && targetHeight > 0 ? targetHeight : 2.0;
			return CameraFraming.Box.fromTarget(x, y, z, 2.0, h);
		}

		/** Center and the eight bound corners (or just the center for a point target). */
		List<double[]> points() {
			List<double[]> points = new ArrayList<>();
			points.add(new double[]{x, y, z});
			if (bounds != null) {
				for (int i = 0; i < 8; i++) {
					points.add(new double[]{(i & 1) == 0 ? bounds[0] + 0.5 : bounds[3] + 0.5, (i & 2) == 0 ? bounds[1] + 0.5 : bounds[4] + 0.5,
							(i & 4) == 0 ? bounds[2] + 0.5 : bounds[5] + 0.5});
				}
			}
			return points;
		}
	}

	public record Candidate(double x, double y, double z, LookAngles look, double distance, double azimuth, double elevation) {
	}

	public record Ranked(Candidate candidate, double score, double visibility, boolean skyVisible) {
	}

	public record Result(List<Ranked> ranked, Map<String, Integer> rejected, int generated) {
	}

	private CameraCandidates() {
	}

	/**
	 * Computes the FOV/aspect/height-aware default camera distance for {@code shotType} and {@code target},
	 * sizing to fit both horizontal and vertical extent in the narrowest requested aspect.
	 */
	public static double defaultDistance(String shotType, Target target, double fovDeg,
										 List<CameraFraming.Aspect> aspects, Double fill, Double targetHeight) {
		Pattern pattern = pattern(shotType);
		if (pattern.defaultFill <= 0) {
			return pattern.minDistance;
		}
		double effectiveFill = fill != null ? fill : pattern.defaultFill;
		CameraFraming.Box box = target.toBox(targetHeight);
		double fit = CameraFraming.fitDistance(box, fovDeg, aspects, effectiveFill, pattern.idealElevation);
		return Math.max(pattern.minDistance, fit);
	}

	/** @param distance fixed camera distance in blocks, or null to derive it from the target size (70 deg FOV, 16:9) */
	public static List<Candidate> generate(String shotType, Target target, Double distance) {
		return generate(shotType, target, distance, DEFAULT_FOV, List.of(CameraFraming.SIXTEEN_BY_NINE), null, null);
	}

	/**
	 * Generates candidate camera positions around {@code target}. When {@code distance} is null, computes an
	 * FOV-, aspect-, and height-aware distance using {@link #defaultDistance}.
	 */
	public static List<Candidate> generate(String shotType, Target target, Double distance, double fovDeg,
										   List<CameraFraming.Aspect> aspects, Double fill, Double targetHeight) {
		Pattern pattern = pattern(shotType);
		double dist = distance != null ? distance : defaultDistance(shotType, target, fovDeg, aspects, fill, targetHeight);
		List<Candidate> candidates = new ArrayList<>();
		for (double elevation : pattern.elevations) {
			double rad = Math.toRadians(elevation);
			double horizontal = dist * Math.cos(rad);
			double up = dist * Math.sin(rad);
			for (int i = 0; i < pattern.azimuths; i++) {
				// azimuth 0 = camera south of the target looking north; increases clockwise seen from above
				double azimuth = 360.0 * i / pattern.azimuths;
				double a = Math.toRadians(azimuth);
				double x = target.x - Math.sin(a) * horizontal;
				double z = target.z + Math.cos(a) * horizontal;
				double y = target.y + up;
				candidates.add(new Candidate(round(x), round(y), round(z), LookAngles.between(x, y, z, target.x, target.y, target.z),
						round(dist), azimuth, elevation));
			}
		}
		return candidates;
	}

	public static Result rank(String shotType, Target target, List<Candidate> candidates, RayProbe probe, int count) throws Exception {
		Pattern pattern = pattern(shotType);
		List<double[]> positions = candidates.stream().map(c -> new double[]{c.x, c.y, c.z}).toList();
		List<double[]> points = target.points();
		List<RayProbe.CandidateCheck> checks = probe.check(positions, points, target.bounds);
		Map<String, Integer> rejected = new LinkedHashMap<>();
		List<Ranked> ranked = new ArrayList<>();
		for (int i = 0; i < candidates.size(); i++) {
			RayProbe.CandidateCheck check = checks.get(i);
			String reason = !check.inWorld() ? "outside_world" : !check.loaded() ? "unloaded" : !check.free() ? "inside_block" : null;
			double visibility = (double) check.visible() / points.size();
			if (reason == null && check.unknown() == points.size()) {
				reason = "unloaded";
			} else if (reason == null && visibility < 0.5) {
				reason = "blocked";
			}
			if (reason != null) {
				rejected.merge(reason, 1, Integer::sum);
				continue;
			}
			double elevationFit = 1 - Math.min(1, Math.abs(candidates.get(i).elevation() - pattern.idealElevation) / 30.0);
			double score = 0.6 * visibility + 0.2 * (check.skyVisible() ? 1 : 0) + 0.2 * elevationFit;
			ranked.add(new Ranked(candidates.get(i), Math.round(score * 100) / 100.0, Math.round(visibility * 100) / 100.0, check.skyVisible()));
		}
		ranked.sort(Comparator.comparingDouble(Ranked::score).reversed().thenComparingDouble(r -> r.candidate().azimuth()));
		return new Result(ranked.subList(0, Math.min(count, ranked.size())), rejected, candidates.size());
	}

	private static Pattern pattern(String shotType) {
		Pattern pattern = PATTERNS.get(shotType.toLowerCase(Locale.ROOT));
		if (pattern == null) {
			throw new IllegalArgumentException("Unknown shot type " + shotType + ", valid: " + SHOT_TYPES);
		}
		return pattern;
	}

	private static double round(double value) {
		return Math.round(value * 100) / 100.0;
	}
}
