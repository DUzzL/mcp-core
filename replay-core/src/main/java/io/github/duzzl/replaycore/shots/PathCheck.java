package io.github.duzzl.replaycore.shots;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Groups per-sample camera checks into readable problem ranges, e.g.
 * "inside_block from 1.25 s to 2.00 s (around 12, 70, -4)".
 */
public final class PathCheck {
	private PathCheck() {
	}

	/**
	 * @param times     video times relative to the shot start, ascending
	 * @param statuses  "ok" or a problem name per sample
	 * @param positions camera position per sample
	 */
	public static List<String> group(List<Long> times, List<String> statuses, List<double[]> positions) {
		List<String> problems = new ArrayList<>();
		int i = 0;
		while (i < statuses.size()) {
			String status = statuses.get(i);
			if ("ok".equals(status)) {
				i++;
				continue;
			}
			int j = i;
			while (j + 1 < statuses.size() && status.equals(statuses.get(j + 1))) {
				j++;
			}
			double[] p = positions.get((i + j) / 2);
			problems.add(String.format(Locale.ROOT, "%s from %.2f s to %.2f s (around %d, %d, %d)", status, times.get(i) / 1000.0,
					times.get(j) / 1000.0, Math.round(p[0]), Math.round(p[1]), Math.round(p[2])));
			i = j + 1;
		}
		return problems;
	}
}
