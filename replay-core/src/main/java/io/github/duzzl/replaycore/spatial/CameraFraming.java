package io.github.duzzl.replaycore.spatial;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure 3D-to-2D camera framing math using Minecraft's exact camera convention (vertical FOV,
 * yaw 0 = +Z south, yaw -90 = +X east, yaw +90 = -X west, pitch +90 = -Y down, roll).
 * Shared by {@code check_camera}, {@code camera_candidates}, shot validation and preset planners.
 */
public final class CameraFraming {
	/** Default target fraction of frame width/height for comfortable composition. */
	public static final double DEFAULT_FILL = 0.60;
	/** Fill share above which a camera is flagged as {@code too_close}. */
	public static final double TOO_CLOSE_FILL = 0.80;
	/** Maximum fill share below which a camera is flagged as {@code too_far}. */
	public static final double TOO_FAR_FILL = 0.12;
	/** Signed half-frame offset threshold above which a target is flagged as {@code off_center}. */
	public static final double OFF_CENTER_THRESHOLD = 0.15;
	/** Minecraft's near clip plane in blocks. */
	public static final double NEAR_CLIP = 0.05;
	/** Default Minecraft vertical FOV in degrees. */
	public static final double DEFAULT_FOV = 70.0;

	public static final Aspect SIXTEEN_BY_NINE = new Aspect("16:9", 16.0 / 9.0);
	public static final Aspect NINE_BY_SIXTEEN = new Aspect("9:16", 9.0 / 16.0);

	private static final double[] ORBIT_FIT_AZIMUTHS = {0.0, 45.0, 90.0, 135.0};
	private static final double MAX_CLIPPED_NDC = 10.0;
	private static final double MAX_REPORTED_FILL = 9.99;

	private CameraFraming() {
	}

	/** Frame aspect ratio (width / height) with a human-readable label such as {@code "16:9"} or {@code "9:16"}. */
	public record Aspect(String label, double ratio) {
		public Aspect {
			if (!Double.isFinite(ratio) || ratio < 0.1 || ratio > 10.0) {
				throw new IllegalArgumentException("Aspect ratio must be between 0.1 and 10.0, got " + ratio);
			}
		}

		/** Parses {@code "W:H"} (e.g. {@code "16:9"}, {@code "9:16"}, {@code "1:1"}, {@code "2.39:1"}). */
		public static Aspect parse(String spec) {
			if (spec == null || spec.isBlank()) {
				throw new IllegalArgumentException("Aspect must be a non-empty ratio like \"16:9\" or \"9:16\"");
			}
			String trimmed = spec.trim();
			int colon = trimmed.indexOf(':');
			if (colon <= 0 || colon == trimmed.length() - 1 || trimmed.indexOf(':', colon + 1) >= 0) {
				throw new IllegalArgumentException("Invalid aspect '" + spec + "': expected \"W:H\" such as \"16:9\" or \"9:16\"");
			}
			try {
				double w = Double.parseDouble(trimmed.substring(0, colon).trim());
				double h = Double.parseDouble(trimmed.substring(colon + 1).trim());
				if (!Double.isFinite(w) || !Double.isFinite(h) || w <= 0 || h <= 0) {
					throw new IllegalArgumentException("Invalid aspect '" + spec + "': width and height must be positive");
				}
				return new Aspect(trimmed, w / h);
			} catch (NumberFormatException e) {
				throw new IllegalArgumentException("Invalid aspect '" + spec + "': expected numeric \"W:H\" such as \"16:9\"");
			}
		}

		/** Derives a simplified label from pixel dimensions (e.g. 1080x1920 -> {@code "9:16"}). */
		public static Aspect fromSize(int width, int height) {
			if (width <= 0 || height <= 0) {
				throw new IllegalArgumentException("Width and height must be positive");
			}
			int g = gcd(width, height);
			int sw = width / g;
			int sh = height / g;
			String label = (sw <= 32 && sh <= 32) ? (sw + ":" + sh) : (width + ":" + height);
			return new Aspect(label, (double) width / height);
		}
	}

	/** Default aspect list for an optional output pixel size (falls back to {@code ["16:9"]}). */
	public static List<Aspect> aspectsForSize(Integer width, Integer height) {
		if (width != null && height != null && width > 0 && height > 0) {
			return List.of(Aspect.fromSize(width, height));
		}
		return List.of(SIXTEEN_BY_NINE);
	}

	/** Continuous axis-aligned 3D bounding box in world coordinates. */
	public record Box(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
		public Box {
			double x0 = Math.min(minX, maxX);
			double x1 = Math.max(minX, maxX);
			double y0 = Math.min(minY, maxY);
			double y1 = Math.max(minY, maxY);
			double z0 = Math.min(minZ, maxZ);
			double z1 = Math.max(minZ, maxZ);
			minX = x0;
			maxX = x1;
			minY = y0;
			maxY = y1;
			minZ = z0;
			maxZ = z1;
		}

		/** Converts inclusive Minecraft block bounds {@code {minX, minY, minZ, maxX, maxY, maxZ}} to continuous extents. */
		public static Box fromBlockBounds(int[] bounds) {
			if (bounds == null || bounds.length != 6) {
				throw new IllegalArgumentException("Block bounds must have 6 values");
			}
			int x0 = Math.min(bounds[0], bounds[3]);
			int y0 = Math.min(bounds[1], bounds[4]);
			int z0 = Math.min(bounds[2], bounds[5]);
			int x1 = Math.max(bounds[0], bounds[3]);
			int y1 = Math.max(bounds[1], bounds[4]);
			int z1 = Math.max(bounds[2], bounds[5]);
			return new Box(x0, y0, z0, x1 + 1.0, y1 + 1.0, z1 + 1.0);
		}

		/** Box centered on {@code (x, y, z)} with horizontal half-extent {@code radius} and full vertical {@code height}. */
		public static Box fromTarget(double x, double y, double z, double radius, double height) {
			double r = Math.max(0.0, radius);
			double h = Math.max(0.0, height);
			return new Box(x - r, y - h / 2.0, z - r, x + r, y + h / 2.0, z + r);
		}

		public static Box point(double x, double y, double z) {
			return new Box(x, y, z, x, y, z);
		}

		public double width() {
			return maxX - minX;
		}

		public double height() {
			return maxY - minY;
		}

		public double depth() {
			return maxZ - minZ;
		}

		public boolean isPoint() {
			return width() <= 1e-9 && height() <= 1e-9 && depth() <= 1e-9;
		}

		public double[] center() {
			return new double[]{(minX + maxX) / 2.0, (minY + maxY) / 2.0, (minZ + maxZ) / 2.0};
		}

		public double[][] corners() {
			double[][] out = new double[8][3];
			for (int i = 0; i < 8; i++) {
				out[i][0] = (i & 1) == 0 ? minX : maxX;
				out[i][1] = (i & 2) == 0 ? minY : maxY;
				out[i][2] = (i & 4) == 0 ? minZ : maxZ;
			}
			return out;
		}
	}

	/**
	 * Framing evaluation of a target box for one camera pose and one aspect ratio.
	 * {@code centerOffsetX} and {@code centerOffsetY} are signed fractions of the half-frame
	 * ({@code -1..+1} inside the frame, {@code +x} = right of image, {@code +y} = above center),
	 * or {@code null} when the target center is behind the camera.
	 */
	public record Evaluation(
			String aspect,
			double fillX,
			double fillY,
			boolean cropped,
			boolean behindCamera,
			Double centerOffsetX,
			Double centerOffsetY,
			double distance,
			double recommendedDistance,
			double deltaYaw,
			double deltaPitch,
			double[] lookAtShift,
			List<String> issues,
			List<String> hints) {
	}

	/**
	 * Evaluates how {@code box} projects into the camera at {@code (camX, camY, camZ, yawDeg, pitchDeg, rollDeg)}
	 * with vertical FOV {@code verticalFovDeg} and aspect {@code aspect}.
	 */
	public static Evaluation evaluate(double camX, double camY, double camZ,
									  double yawDeg, double pitchDeg, double rollDeg,
									  double verticalFovDeg, Aspect aspect, Box box) {
		double clampedFov = clampFov(verticalFovDeg);
		double tanHalfY = Math.tan(Math.toRadians(clampedFov / 2.0));
		double tanHalfX = tanHalfY * aspect.ratio();

		double[][] basis = CameraGeometry.cameraBasis(yawDeg, pitchDeg, rollDeg);
		double[] f = basis[0];
		double[] r = basis[1];
		double[] u = basis[2];

		double[] center = box.center();
		double cdx = center[0] - camX;
		double cdy = center[1] - camY;
		double cdz = center[2] - camZ;
		double distance = Math.sqrt(cdx * cdx + cdy * cdy + cdz * cdz);
		double cxCenter = dot(cdx, cdy, cdz, r);
		double cyCenter = dot(cdx, cdy, cdz, u);
		double czCenter = dot(cdx, cdy, cdz, f);

		LookAngles desired = LookAngles.between(camX, camY, camZ, center[0], center[1], center[2]);
		double deltaYaw = wrapDegrees(desired.yaw() - yawDeg);
		double deltaPitch = desired.pitch() - pitchDeg;

		double depthForShift = czCenter > NEAR_CLIP ? czCenter : Math.max(1.0, distance);
		double[] lookAtShift = {
				center[0] - (camX + f[0] * depthForShift),
				center[1] - (camY + f[1] * depthForShift),
				center[2] - (camZ + f[2] * depthForShift)
		};

		double recommended = box.isPoint()
				? 0.0
				: fitDistanceForDirection(box, clampedFov, aspect.ratio(), DEFAULT_FILL, desired.yaw(), desired.pitch(), rollDeg);

		// Project all 8 corners in camera space.
		double[][] corners = box.corners();
		double[] cx = new double[8];
		double[] cy = new double[8];
		double[] cz = new double[8];
		int inFront = 0;
		for (int i = 0; i < 8; i++) {
			double dx = corners[i][0] - camX;
			double dy = corners[i][1] - camY;
			double dz = corners[i][2] - camZ;
			cx[i] = dot(dx, dy, dz, r);
			cy[i] = dot(dx, dy, dz, u);
			cz[i] = dot(dx, dy, dz, f);
			if (cz[i] > NEAR_CLIP) {
				inFront++;
			}
		}

		if (inFront == 0) {
			List<String> issues = List.of("behind_camera");
			List<String> hints = List.of(String.format(Locale.ROOT,
					"target is behind the camera: aim at (%.1f, %.1f, %.1f), or pan yaw by %+.1f° and tilt pitch by %+.1f°",
					center[0], center[1], center[2], deltaYaw, deltaPitch));
			return new Evaluation(aspect.label(), 0.0, 0.0, true, true, null, null,
					distance, recommended, deltaYaw, deltaPitch, lookAtShift, issues, hints);
		}

		boolean anyBehind = inFront < 8;
		boolean cropped = anyBehind;
		double minNdcX = Double.POSITIVE_INFINITY;
		double maxNdcX = Double.NEGATIVE_INFINITY;
		double minNdcY = Double.POSITIVE_INFINITY;
		double maxNdcY = Double.NEGATIVE_INFINITY;

		for (int i = 0; i < 8; i++) {
			if (cz[i] > NEAR_CLIP) {
				double nx = cx[i] / (cz[i] * tanHalfX);
				double ny = cy[i] / (cz[i] * tanHalfY);
				if (nx < -1.0 || nx > 1.0 || ny < -1.0 || ny > 1.0) {
					cropped = true;
				}
				minNdcX = Math.min(minNdcX, clampNdc(nx));
				maxNdcX = Math.max(maxNdcX, clampNdc(nx));
				minNdcY = Math.min(minNdcY, clampNdc(ny));
				maxNdcY = Math.max(maxNdcY, clampNdc(ny));
			}
		}

		// Clip the 12 box edges against the near plane so boxes straddling the camera report accurate overflow.
		if (anyBehind) {
			for (int a = 0; a < 8; a++) {
				for (int b = a + 1; b < 8; b++) {
					if (Integer.bitCount(a ^ b) != 1) {
						continue;
					}
					boolean aFront = cz[a] > NEAR_CLIP;
					boolean bFront = cz[b] > NEAR_CLIP;
					if (aFront != bFront) {
						double t = (NEAR_CLIP - cz[a]) / (cz[b] - cz[a]);
						double ix = cx[a] + t * (cx[b] - cx[a]);
						double iy = cy[a] + t * (cy[b] - cy[a]);
						double nx = clampNdc(ix / (NEAR_CLIP * tanHalfX));
						double ny = clampNdc(iy / (NEAR_CLIP * tanHalfY));
						minNdcX = Math.min(minNdcX, nx);
						maxNdcX = Math.max(maxNdcX, nx);
						minNdcY = Math.min(minNdcY, ny);
						maxNdcY = Math.max(maxNdcY, ny);
					}
				}
			}
		}

		double fillX = Math.min(MAX_REPORTED_FILL, Math.max(0.0, (maxNdcX - minNdcX) / 2.0));
		double fillY = Math.min(MAX_REPORTED_FILL, Math.max(0.0, (maxNdcY - minNdcY) / 2.0));

		// Always project the 3D box center so centerOffsetX/Y stay consistent with deltaYaw, deltaPitch, and lookAtShift
		// even under strong perspective foreshortening.
		boolean centerBehind = czCenter <= NEAR_CLIP;
		Double offsetX = centerBehind ? null : cxCenter / (czCenter * tanHalfX);
		Double offsetY = centerBehind ? null : cyCenter / (czCenter * tanHalfY);

		List<String> issues = new ArrayList<>();
		List<String> hints = new ArrayList<>();

		double maxFill = Math.max(fillX, fillY);
		if (centerBehind) {
			issues.add("behind_camera");
			hints.add(String.format(Locale.ROOT,
					"camera is inside or past the target center: pull back to ~%.1f blocks and aim at (%.1f, %.1f, %.1f)",
					recommended, center[0], center[1], center[2]));
		}
		if (!box.isPoint()) {
			if (cropped || maxFill > TOO_CLOSE_FILL) {
				issues.add("too_close");
				if (recommended > distance + 0.5) {
					hints.add(String.format(Locale.ROOT,
							"target is too close (fill %d%%x%d%%%s): move camera back from %.1f to ~%.1f blocks",
							Math.round(fillX * 100), Math.round(fillY * 100), cropped ? ", cropped" : "",
							distance, recommended));
				} else {
					hints.add(String.format(Locale.ROOT,
							"target is cropped at the frame edge (fill %d%%x%d%%): re-center on target or pull back to ~%.1f blocks",
							Math.round(fillX * 100), Math.round(fillY * 100), Math.max(distance, recommended)));
				}
			} else if (maxFill < TOO_FAR_FILL) {
				issues.add("too_far");
				hints.add(String.format(Locale.ROOT,
						"target is too far (fill %d%%x%d%%): move camera closer from %.1f to ~%.1f blocks",
						Math.round(fillX * 100), Math.round(fillY * 100), distance, recommended));
			}
		}

		boolean offX = offsetX != null && Math.abs(offsetX) > OFF_CENTER_THRESHOLD;
		boolean offY = offsetY != null && Math.abs(offsetY) > OFF_CENTER_THRESHOLD;
		if (offX || offY) {
			issues.add("off_center");
			boolean rolled = Math.abs(wrapDegrees(rollDeg)) > 1e-3;
			if (rolled) {
				// Non-zero roll mixes screen X/Y with world yaw/pitch, so report the full 3D look_at shift and both angles.
				String pos;
				if (offX && offY) {
					pos = String.format(Locale.ROOT, "%d%% %s and %d%% %s center",
							(int) Math.round(Math.abs(offsetX) * 100), offsetX > 0 ? "right" : "left",
							(int) Math.round(Math.abs(offsetY) * 100), offsetY > 0 ? "above" : "below");
				} else if (offX) {
					pos = String.format(Locale.ROOT, "%d%% %s of center",
							(int) Math.round(Math.abs(offsetX) * 100), offsetX > 0 ? "right" : "left");
				} else {
					pos = String.format(Locale.ROOT, "%d%% %s center",
							(int) Math.round(Math.abs(offsetY) * 100), offsetY > 0 ? "above" : "below");
				}
				String shiftDesc = describe3dShift(lookAtShift);
				if (!shiftDesc.isEmpty()) {
					hints.add(String.format(Locale.ROOT,
							"target is %s: move look_at %s, or pan yaw by %+.1f° and tilt pitch by %+.1f°",
							pos, shiftDesc, deltaYaw, deltaPitch));
				} else {
					hints.add(String.format(Locale.ROOT,
							"target is %s: pan yaw by %+.1f° and tilt pitch by %+.1f°",
							pos, deltaYaw, deltaPitch));
				}
			} else {
				if (offX) {
					int pct = (int) Math.round(Math.abs(offsetX) * 100);
					String side = offsetX > 0 ? "right" : "left";
					double sx = cxCenter * r[0];
					double sz = cxCenter * r[2];
					double horizShift = Math.hypot(sx, sz);
					String dir = describeHorizontal(sx, sz);
					if (horizShift >= 0.05 && !dir.isEmpty()) {
						hints.add(String.format(Locale.ROOT,
								"target is %d%% %s of center: move look_at %.1f blocks toward %s, or pan yaw by %+.1f°",
								pct, side, horizShift, dir, deltaYaw));
					} else {
						hints.add(String.format(Locale.ROOT,
								"target is %d%% %s of center: pan yaw by %+.1f°",
								pct, side, deltaYaw));
					}
				}
				if (offY) {
					int pct = (int) Math.round(Math.abs(offsetY) * 100);
					String side = offsetY > 0 ? "above" : "below";
					double sy = lookAtShift[1];
					String yDir = sy >= 0 ? "+Y (up)" : "-Y (down)";
					double vertBlocks = Math.abs(sy);
					if (vertBlocks >= 0.05) {
						hints.add(String.format(Locale.ROOT,
								"target is %d%% %s center: move look_at %.1f blocks toward %s, or tilt pitch by %+.1f°",
								pct, side, vertBlocks, yDir, deltaPitch));
					} else {
						hints.add(String.format(Locale.ROOT,
								"target is %d%% %s center: tilt pitch by %+.1f°",
								pct, side, deltaPitch));
					}
				}
			}
		}

		return new Evaluation(aspect.label(), fillX, fillY, cropped, centerBehind, offsetX, offsetY,
				distance, recommended, deltaYaw, deltaPitch, lookAtShift, issues, hints);
	}

	/**
	 * Minimum 3D distance from {@code box.center()} along {@code (yawDeg, pitchDeg, rollDeg)} so every corner
	 * stays within {@code fill} (0..1) of both frame width and frame height.
	 */
	public static double fitDistanceForDirection(Box box, double verticalFovDeg, double aspectRatio, double fill,
												 double yawDeg, double pitchDeg, double rollDeg) {
		if (box == null || box.isPoint()) {
			return 0.0;
		}
		double clampedFill = Math.max(0.05, Math.min(0.95, fill));
		double clampedFov = clampFov(verticalFovDeg);
		double tanHalfY = Math.tan(Math.toRadians(clampedFov / 2.0));
		double tanHalfX = tanHalfY * Math.max(0.1, aspectRatio);
		double[][] basis = CameraGeometry.cameraBasis(yawDeg, pitchDeg, rollDeg);
		double[] f = basis[0];
		double[] r = basis[1];
		double[] u = basis[2];
		double[] center = box.center();
		double[][] corners = box.corners();

		double best = 0.0;
		for (double[] c : corners) {
			double dx = c[0] - center[0];
			double dy = c[1] - center[1];
			double dz = c[2] - center[2];
			double x = dot(dx, dy, dz, r);
			double y = dot(dx, dy, dz, u);
			double z = dot(dx, dy, dz, f);
			// Camera is at center - D * f, so corner depth along f is D + z.
			double needX = -z + Math.abs(x) / (clampedFill * tanHalfX);
			double needY = -z + Math.abs(y) / (clampedFill * tanHalfY);
			best = Math.max(best, Math.max(needX, needY));
		}
		return best;
	}

	/**
	 * Azimuth-independent camera distance so {@code box} fits within {@code fill} of both horizontal and vertical
	 * frame dimensions for the narrowest (worst-case) aspect in {@code aspects} at {@code elevationDeg}.
	 */
	public static double fitDistance(Box box, double verticalFovDeg, List<Aspect> aspects, double fill, double elevationDeg) {
		if (box == null || box.isPoint()) {
			return 0.0;
		}
		List<Aspect> list = (aspects == null || aspects.isEmpty()) ? List.of(SIXTEEN_BY_NINE) : aspects;
		double best = 0.0;
		for (Aspect aspect : list) {
			best = Math.max(best, fitDistance(box, verticalFovDeg, aspect.ratio(), fill, elevationDeg));
		}
		return best;
	}

	/** Single-aspect overload of {@link #fitDistance(Box, double, List, double, double)}. */
	public static double fitDistance(Box box, double verticalFovDeg, double aspectRatio, double fill, double elevationDeg) {
		if (box == null || box.isPoint()) {
			return 0.0;
		}
		double best = 0.0;
		for (double azimuth : ORBIT_FIT_AZIMUTHS) {
			best = Math.max(best, fitDistanceForDirection(box, verticalFovDeg, aspectRatio, fill, azimuth, elevationDeg, 0.0));
		}
		return best;
	}


	private static String describe3dShift(double[] shift) {
		double horiz = Math.hypot(shift[0], shift[2]);
		String hDir = horiz >= 0.05 ? describeHorizontal(shift[0], shift[2]) : "";
		double vert = Math.abs(shift[1]);
		String vPart = vert >= 0.05
				? String.format(Locale.ROOT, "%.1f blocks toward %s", vert, shift[1] >= 0 ? "+Y (up)" : "-Y (down)")
				: "";
		String hPart = !hDir.isEmpty() ? String.format(Locale.ROOT, "%.1f blocks toward %s", horiz, hDir) : "";
		if (!hPart.isEmpty() && !vPart.isEmpty()) {
			return hPart + " and " + vPart;
		}
		return !hPart.isEmpty() ? hPart : vPart;
	}

	/** Human-readable Minecraft cardinal/intercardinal direction for a horizontal world vector {@code (dx, dz)}. */
	public static String describeHorizontal(double dx, double dz) {
		double ax = Math.abs(dx);
		double az = Math.abs(dz);
		if (ax < 1e-6 && az < 1e-6) {
			return "";
		}
		// tan(67.5 deg) ~= 2.414 separates pure cardinals from diagonals cleanly.
		if (ax >= 2.414 * az) {
			return dx >= 0 ? "+X (east)" : "-X (west)";
		}
		if (az >= 2.414 * ax) {
			return dz >= 0 ? "+Z (south)" : "-Z (north)";
		}
		String xAxis = dx >= 0 ? "+X" : "-X";
		String zAxis = dz >= 0 ? "+Z" : "-Z";
		String compass = (dz >= 0 ? "south" : "north") + (dx >= 0 ? "east" : "west");
		return xAxis + "/" + zAxis + " (" + compass + ")";
	}

	/** Wraps an angle difference to {@code (-180, 180]}. */
	public static double wrapDegrees(double deg) {
		double r = deg % 360.0;
		if (r <= -180.0) {
			r += 360.0;
		} else if (r > 180.0) {
			r -= 360.0;
		}
		return r;
	}

	private static double clampFov(double fov) {
		return Math.max(1.0, Math.min(170.0, fov));
	}

	private static double clampNdc(double v) {
		return Math.max(-MAX_CLIPPED_NDC, Math.min(MAX_CLIPPED_NDC, v));
	}

	private static double dot(double x, double y, double z, double[] v) {
		return x * v[0] + y * v[1] + z * v[2];
	}

	private static int gcd(int a, int b) {
		int x = Math.abs(a);
		int y = Math.abs(b);
		while (y != 0) {
			int t = x % y;
			x = y;
			y = t;
		}
		return x == 0 ? 1 : x;
	}
}
