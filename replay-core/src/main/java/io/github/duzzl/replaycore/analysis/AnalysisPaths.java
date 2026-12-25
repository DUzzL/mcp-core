package io.github.duzzl.replaycore.analysis;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure presence-interval and gap-safe path query helpers shared by analysis tools, hotspot detection, and shot math.
 * Presence intervals [startMs, endMs] are inclusive and ordered; interpolation never spans across a despawn gap.
 */
public final class AnalysisPaths {
	/** Maximum offset from the nearest recorded sample (ms) before a sample is flagged stale. */
	public static final int STALE_OFFSET_MS = 2_000;

	public record Gap(int startMs, int endMs, String reason) {
	}

	private AnalysisPaths() {
	}

	/**
	 * The active presence interval containing {@code timeMs}, or null if absent. When {@code presence} is empty
	 * (e.g. legacy or synthetic analyses), falls back to {@code [firstSeenMs, lastSeenMs]} when {@code lastSeenMs >= firstSeenMs}.
	 */
	public static int[] activeInterval(List<int[]> presence, int firstSeenMs, int lastSeenMs, long timeMs) {
		if (presence != null && !presence.isEmpty()) {
			return findPresenceInterval(presence, timeMs);
		}
		if (lastSeenMs >= firstSeenMs && timeMs >= firstSeenMs && timeMs <= lastSeenMs) {
			return new int[]{firstSeenMs, lastSeenMs};
		}
		return null;
	}

	private static int[] findPresenceInterval(List<int[]> presence, double timeMs) {
		int lo = 0;
		int hi = presence.size() - 1;
		int candidate = -1;
		while (lo <= hi) {
			int mid = (lo + hi) >>> 1;
			if (presence.get(mid)[0] <= timeMs) {
				candidate = mid;
				lo = mid + 1;
			} else {
				hi = mid - 1;
			}
		}
		if (candidate >= 0) {
			int[] interval = presence.get(candidate);
			if (timeMs >= interval[0] && timeMs <= interval[1]) {
				return interval;
			}
		}
		return null;
	}

	/** Whether an entity is present at {@code timeMs}. */
	public static boolean isPresent(List<int[]> presence, int firstSeenMs, int lastSeenMs, long timeMs) {
		return activeInterval(presence, firstSeenMs, lastSeenMs, timeMs) != null;
	}

	/**
	 * Gap-safe linear interpolation at {@code timeMs}.
	 * When {@code presence} is non-empty, returns null outside all presence intervals and only interpolates between
	 * samples belonging to the same active interval. When {@code presence} is empty (legacy/synthetic tests), allows
	 * up to {@link #STALE_OFFSET_MS} around the path's recorded range.
	 */
	public static double[] interpolate(List<double[]> path, List<int[]> presence, long timeMs) {
		if (path == null || path.isEmpty()) {
			return null;
		}
		if (presence != null && !presence.isEmpty()) {
			int[] active = findPresenceInterval(presence, timeMs);
			if (active == null) {
				return null;
			}
			return interpolateInWindow(path, active[0], active[1], timeMs);
		}
		if (timeMs < path.getFirst()[0] - STALE_OFFSET_MS || timeMs > path.getLast()[0] + STALE_OFFSET_MS) {
			return null;
		}
		return interpolateInWindow(path, Long.MIN_VALUE, Long.MAX_VALUE, timeMs);
	}

	/** First index in {@code [from, to)} with {@code path.get(i)[0] >= targetMs}, or {@code to}. */
	private static int lowerBound(List<double[]> path, int from, int to, long targetMs) {
		int lo = from;
		int hi = to;
		while (lo < hi) {
			int mid = (lo + hi) >>> 1;
			if (path.get(mid)[0] < targetMs) {
				lo = mid + 1;
			} else {
				hi = mid;
			}
		}
		return lo;
	}

	/** First index in {@code [from, to)} with {@code path.get(i)[0] > targetMs}, or {@code to}. */
	private static int upperBound(List<double[]> path, int from, int to, long targetMs) {
		int lo = from;
		int hi = to;
		while (lo < hi) {
			int mid = (lo + hi) >>> 1;
			if (path.get(mid)[0] <= targetMs) {
				lo = mid + 1;
			} else {
				hi = mid;
			}
		}
		return lo;
	}

	private static double[] interpolateInWindow(List<double[]> path, long minMs, long maxMs, long timeMs) {
		if (path.isEmpty() || maxMs < minMs) {
			return null;
		}
		int start = minMs == Long.MIN_VALUE ? 0 : lowerBound(path, 0, path.size(), minMs);
		int end = maxMs == Long.MAX_VALUE ? path.size() : upperBound(path, start, path.size(), maxMs);
		if (start >= end) {
			return null;
		}
		int idx = lowerBound(path, start, end, timeMs);
		if (idx == end) {
			double[] last = path.get(end - 1);
			return new double[]{last[1], last[2], last[3]};
		}
		double[] sample = path.get(idx);
		if (idx == start) {
			return new double[]{sample[1], sample[2], sample[3]};
		}
		double[] prev = path.get(idx - 1);
		if (sample[0] == prev[0]) {
			return new double[]{sample[1], sample[2], sample[3]};
		}
		double f = Math.max(0, Math.min(1, (timeMs - prev[0]) / (sample[0] - prev[0])));
		return new double[]{
				prev[1] + (sample[1] - prev[1]) * f,
				prev[2] + (sample[2] - prev[2]) * f,
				prev[3] + (sample[3] - prev[3]) * f};
	}

	/**
	 * Human-readable reason why {@code timeMs} has no position in {@code presence}, or null if inside an interval
	 * or if {@code presence} is empty.
	 */
	public static String describeGap(List<int[]> presence, long timeMs) {
		if (presence == null || presence.isEmpty()) {
			return null;
		}
		int[] first = presence.getFirst();
		if (timeMs < first[0]) {
			return String.format(Locale.ROOT, "before first appearance at %.2f s", first[0] / 1000.0);
		}
		int[] prev = null;
		for (int[] interval : presence) {
			if (timeMs >= interval[0] && timeMs <= interval[1]) {
				return null;
			}
			if (prev != null && timeMs > prev[1] && timeMs < interval[0]) {
				return String.format(Locale.ROOT, "despawn gap from %.2f s to %.2f s",
						prev[1] / 1000.0, interval[0] / 1000.0);
			}
			prev = interval;
		}
		int[] last = presence.getLast();
		return String.format(Locale.ROOT, "after last appearance at %.2f s", last[1] / 1000.0);
	}

	/** Nearest sample in time-sorted {@code path} (optionally bounded to {@code [minMs, maxMs]}), or null. */
	public static double[] nearestSample(List<double[]> path, long timeMs, long minMs, long maxMs) {
		if (path == null || path.isEmpty() || maxMs < minMs) {
			return null;
		}
		int start = minMs == Long.MIN_VALUE ? 0 : lowerBound(path, 0, path.size(), minMs);
		int end = maxMs == Long.MAX_VALUE ? path.size() : upperBound(path, start, path.size(), maxMs);
		if (start >= end) {
			return null;
		}
		int idx = lowerBound(path, start, end, timeMs);
		if (idx == start) {
			return path.get(start);
		}
		if (idx == end) {
			return path.get(end - 1);
		}
		double[] left = path.get(idx - 1);
		double[] right = path.get(idx);
		return Math.abs(right[0] - timeMs) < Math.abs(left[0] - timeMs) ? right : left;
	}

	/** Whether a query at {@code timeMs} is stale: outside presence or > 2 s from the nearest sample in the active interval. */
	public static boolean isStale(List<double[]> path, List<int[]> presence, int firstSeenMs, int lastSeenMs, long timeMs) {
		int[] active = activeInterval(presence, firstSeenMs, lastSeenMs, timeMs);
		if (active == null) {
			return true;
		}
		double[] nearest = nearestSample(path, timeMs, active[0], active[1]);
		if (nearest == null) {
			nearest = nearestSample(path, timeMs, Long.MIN_VALUE, Long.MAX_VALUE);
		}
		return nearest == null || Math.abs(nearest[0] - timeMs) > STALE_OFFSET_MS;
	}

	/** All gaps in {@code [fromMs, toMs]} relative to {@code presence} (or {@code [firstSeenMs, lastSeenMs]}). */
	public static List<Gap> gapsInRange(List<int[]> presence, int firstSeenMs, int lastSeenMs, int fromMs, int toMs) {
		List<int[]> intervals = (presence != null && !presence.isEmpty())
				? presence
				: (lastSeenMs >= firstSeenMs ? List.of(new int[]{firstSeenMs, lastSeenMs}) : List.of());
		List<Gap> gaps = new ArrayList<>();
		if (intervals.isEmpty()) {
			if (toMs > fromMs) {
				gaps.add(new Gap(fromMs, toMs, "absent"));
			}
			return gaps;
		}
		int cursor = fromMs;
		boolean seenAnyBeforeCursor = false;
		for (int[] interval : intervals) {
			if (interval[1] < fromMs) {
				seenAnyBeforeCursor = true;
				continue;
			}
			if (interval[0] > toMs) {
				break;
			}
			if (interval[0] > cursor) {
				String reason = seenAnyBeforeCursor ? "despawned" : "before_spawn";
				gaps.add(new Gap(cursor, interval[0], reason));
			}
			cursor = Math.max(cursor, interval[1]);
			seenAnyBeforeCursor = true;
		}
		if (cursor < toMs) {
			gaps.add(new Gap(cursor, toMs, seenAnyBeforeCursor ? "after_despawn" : "absent"));
		}
		return gaps;
	}

	/** Recording player's position at {@code timeMs} (interpolated if present, else nearest sample), or null if unknown. */
	public static double[] recorderPosition(ReplayAnalysis analysis, long timeMs) {
		if (analysis == null || analysis.recordingPlayerUuid == null) {
			return null;
		}
		List<double[]> path = analysis.playerPaths.get(analysis.recordingPlayerUuid);
		if (path == null || path.isEmpty()) {
			return null;
		}
		ReplayAnalysis.Player recorder = null;
		for (ReplayAnalysis.Player p : analysis.players) {
			if (analysis.recordingPlayerUuid.equals(p.uuid)) {
				recorder = p;
				break;
			}
		}
		double[] pos = interpolate(path, recorder == null ? null : recorder.presence, timeMs);
		if (pos != null) {
			return pos;
		}
		double[] nearest = nearestSample(path, timeMs, Long.MIN_VALUE, Long.MAX_VALUE);
		return nearest == null ? null : new double[]{nearest[1], nearest[2], nearest[3]};
	}

	/** Euclidean 3D distance between two points, rounded to 2 decimal places. */
	public static double distance(double x1, double y1, double z1, double x2, double y2, double z2) {
		double dx = x1 - x2;
		double dy = y1 - y2;
		double dz = z1 - z2;
		return Math.round(Math.sqrt(dx * dx + dy * dy + dz * dz) * 100.0) / 100.0;
	}

	/** True if consecutive samples (s0, s1) lie inside the same presence interval (or if presence is empty). */
	public static boolean samePresenceInterval(List<int[]> presence, double t0, double t1) {
		if (presence == null || presence.isEmpty()) {
			return true;
		}
		int[] interval = findPresenceInterval(presence, t0);
		return interval != null && t1 >= interval[0] && t1 <= interval[1];
	}
}
