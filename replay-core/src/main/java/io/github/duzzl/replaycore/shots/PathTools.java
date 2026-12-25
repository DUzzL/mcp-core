package io.github.duzzl.replaycore.shots;

import java.util.ArrayList;
import java.util.List;

/**
 * Path helpers: yaw unwrapping, point/time smoothing, angular-rate limiting and motion metrics.
 */
public final class PathTools {
	private PathTools() {
	}

	/**
	 * Makes yaw continuous: each key differs from the previous by less than 180 degrees, so numeric rotation
	 * interpolation never spins the camera almost a full turn between 179 and -179 degrees.
	 */
	public static List<CameraKey> unwrapYaw(List<CameraKey> keys) {
		List<CameraKey> result = new ArrayList<>(keys.size());
		Float previous = null;
		for (CameraKey key : keys) {
			float yaw = key.yaw();
			if (previous != null) {
				while (yaw - previous > 180) {
					yaw -= 360;
				}
				while (yaw - previous < -180) {
					yaw += 360;
				}
			}
			result.add(key.withYaw(yaw));
			previous = yaw;
		}
		return result;
	}

	/**
	 * Moving average over +-window points. Near the ends the window shrinks on both sides alike, so the first and
	 * last point stay where they are: a one-sided average would pull the start of a path toward its future (a
	 * follow camera would begin too close to a walking actor and fall back) and the end toward its past.
	 */
	public static List<double[]> smooth(List<double[]> points, int window) {
		List<double[]> result = new ArrayList<>(points.size());
		for (int i = 0; i < points.size(); i++) {
			int reach = Math.min(window, Math.min(i, points.size() - 1 - i));
			double[] sum = new double[points.get(i).length];
			for (int j = i - reach; j <= i + reach; j++) {
				for (int k = 0; k < sum.length; k++) {
					sum[k] += points.get(j)[k];
				}
			}
			for (int k = 0; k < sum.length; k++) {
				sum[k] /= (2 * reach + 1);
			}
			result.add(sum);
		}
		return result;
	}

	/**
	 * Time-based symmetric Gaussian smoothing over uniformly spaced points spanning {@code durationMs}.
	 * Like {@link #smooth}, the window shrinks symmetrically at both ends so endpoints and linear trajectories
	 * stay exact while higher-frequency jitter is damped consistently regardless of key spacing.
	 */
	public static List<double[]> smoothByTime(List<double[]> points, long durationMs, double smoothingSeconds) {
		int n = points.size();
		if (n <= 2 || smoothingSeconds <= 0 || durationMs <= 0) {
			List<double[]> copy = new ArrayList<>(n);
			for (double[] p : points) {
				copy.add(p.clone());
			}
			return copy;
		}
		double dt = (durationMs / 1000.0) / (n - 1);
		if (dt <= 0) {
			return smoothByTime(points, 0, 0);
		}
		int maxRadius = (int) Math.ceil(smoothingSeconds / dt);
		if (maxRadius <= 0) {
			return smoothByTime(points, 0, 0);
		}
		double sigma = Math.max(dt * 0.5, smoothingSeconds / 2.0);
		double twoSigmaSq = 2.0 * sigma * sigma;
		List<double[]> result = new ArrayList<>(n);
		for (int i = 0; i < n; i++) {
			int reach = Math.min(maxRadius, Math.min(i, n - 1 - i));
			int dims = points.get(i).length;
			double[] sum = new double[dims];
			double weightSum = 0;
			for (int offset = -reach; offset <= reach; offset++) {
				double t = offset * dt;
				double w = Math.exp(-(t * t) / twoSigmaSq);
				double[] p = points.get(i + offset);
				for (int k = 0; k < dims; k++) {
					sum[k] += p[k] * w;
				}
				weightSum += w;
			}
			for (int k = 0; k < dims; k++) {
				sum[k] /= weightSum;
			}
			result.add(sum);
		}
		return result;
	}

	/**
	 * Clamps pitch to {@code [minPitch, maxPitch]} and caps the combined yaw/pitch turn speed between consecutive
	 * unwrapped keys to {@code maxDegPerSec} degrees per video second.
	 */
	public static List<CameraKey> limitAngularSpeed(List<CameraKey> unwrappedKeys, double maxDegPerSec,
													double minPitch, double maxPitch) {
		if (unwrappedKeys.isEmpty()) {
			return List.of();
		}
		double lo = Math.max(-90.0, Math.min(minPitch, maxPitch));
		double hi = Math.min(90.0, Math.max(minPitch, maxPitch));
		List<CameraKey> result = new ArrayList<>(unwrappedKeys.size());
		CameraKey first = unwrappedKeys.getFirst();
		float prevYaw = first.yaw();
		float prevPitch = clampPitch(first.pitch(), lo, hi);
		long prevTime = first.timeMs();
		result.add(first.withRotation(prevYaw, prevPitch));
		for (int i = 1; i < unwrappedKeys.size(); i++) {
			CameraKey k = unwrappedKeys.get(i);
			float targetYaw = k.yaw();
			float targetPitch = clampPitch(k.pitch(), lo, hi);
			double dtSec = (k.timeMs() - prevTime) / 1000.0;
			if (maxDegPerSec > 0 && dtSec > 0) {
				double dYaw = targetYaw - prevYaw;
				double dPitch = targetPitch - prevPitch;
				double delta = Math.hypot(dYaw, dPitch);
				double maxStep = maxDegPerSec * dtSec;
				if (delta > maxStep && delta > 1e-9) {
					double scale = maxStep / delta;
					targetYaw = (float) (prevYaw + dYaw * scale);
					targetPitch = clampPitch((float) (prevPitch + dPitch * scale), lo, hi);
				}
			}
			result.add(k.withRotation(targetYaw, targetPitch));
			prevYaw = targetYaw;
			prevPitch = targetPitch;
			prevTime = k.timeMs();
		}
		return result;
	}

	private static float clampPitch(float pitch, double lo, double hi) {
		return (float) Math.max(lo, Math.min(hi, pitch));
	}

	/** Highest camera speed between consecutive keys, in blocks per second of video. */
	public static double maxSpeed(List<CameraKey> keys) {
		double max = 0;
		for (int i = 1; i < keys.size(); i++) {
			CameraKey a = keys.get(i - 1);
			CameraKey b = keys.get(i);
			double seconds = (b.timeMs() - a.timeMs()) / 1000.0;
			if (seconds > 0) {
				max = Math.max(max, Math.sqrt(Math.pow(b.x() - a.x(), 2) + Math.pow(b.y() - a.y(), 2) + Math.pow(b.z() - a.z(), 2)) / seconds);
			}
		}
		return max;
	}

	/** Highest angular turn speed between consecutive unwrapped keys, in degrees per second of video. */
	public static double maxAngularSpeed(List<CameraKey> keys) {
		double max = 0;
		for (int i = 1; i < keys.size(); i++) {
			CameraKey a = keys.get(i - 1);
			CameraKey b = keys.get(i);
			double seconds = (b.timeMs() - a.timeMs()) / 1000.0;
			if (seconds > 0) {
				double delta = Math.hypot(b.yaw() - a.yaw(), b.pitch() - a.pitch());
				max = Math.max(max, delta / seconds);
			}
		}
		return max;
	}

	/** Total Euclidean distance travelled by the camera across its keyframes, in blocks. */
	public static double pathLength(List<CameraKey> keys) {
		double total = 0;
		for (int i = 1; i < keys.size(); i++) {
			CameraKey a = keys.get(i - 1);
			CameraKey b = keys.get(i);
			total += Math.sqrt(Math.pow(b.x() - a.x(), 2) + Math.pow(b.y() - a.y(), 2) + Math.pow(b.z() - a.z(), 2));
		}
		return total;
	}
}
