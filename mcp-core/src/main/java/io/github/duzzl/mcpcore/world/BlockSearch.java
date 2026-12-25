package io.github.duzzl.mcpcore.world;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Result of a block search in a box of the world: the matching blocks (up to {@link #MAX_KEPT}), their total,
 * groups of nearby matches and how much of the box had no chunks. Pure; filled by the world reader.
 */
public final class BlockSearch {
	/** Matches kept for sorting and grouping; the total is still counted beyond this. */
	public static final int MAX_KEPT = 200_000;
	/** Matches in the same or a neighbouring cell of this size belong to one cluster. */
	static final int CLUSTER_CELL = 8;

	/** Search box in blocks, inclusive: min x, y, z, max x, y, z. */
	public final int[] box;
	public final double[] center;
	/** Kept matches: x, y, z and the index of the block name in {@link #names}. */
	public final List<int[]> hits = new ArrayList<>();
	public long total;
	public int chunkColumns;
	public int unloadedColumns;
	public final Map<String, Integer> byBlock = new HashMap<>();
	/** Block names of the kept matches, by the index in each hit's fourth value. */
	public final List<String> names = new ArrayList<>();
	private final Map<String, Integer> nameIndex = new HashMap<>();

	public BlockSearch(int[] box, double[] center) {
		this.box = box;
		this.center = center;
	}

	public void add(int x, int y, int z, String block) {
		total++;
		byBlock.merge(block, 1, Integer::sum);
		if (hits.size() < MAX_KEPT) {
			int name = nameIndex.computeIfAbsent(block, b -> {
				names.add(b);
				return names.size() - 1;
			});
			hits.add(new int[]{x, y, z, name});
		}
	}

	public boolean truncated() {
		return total > hits.size();
	}

	public double unloadedShare() {
		return chunkColumns == 0 ? 0 : (double) unloadedColumns / chunkColumns;
	}

	/** Distance to the center; horizontal only if the center has no height (NaN). */
	public double distance(int[] p) {
		double dx = p[0] + 0.5 - center[0];
		double dy = Double.isNaN(center[1]) ? 0 : p[1] + 0.5 - center[1];
		double dz = p[2] + 0.5 - center[2];
		return Math.sqrt(dx * dx + dy * dy + dz * dz);
	}

	/** The kept matches, nearest first (at most limit). */
	public List<int[]> nearest(int limit) {
		return hits.stream().sorted(Comparator.comparingDouble(this::distance)).limit(limit).toList();
	}

	/** @param bounds min x, y, z, max x, y, z */
	public record Cluster(double[] center, int[] bounds, int count, double distance) {
	}

	/**
	 * Groups the kept matches: matches in the same or a touching {@link #CLUSTER_CELL}-block cell form one cluster
	 * (a tree, a chest room, a portal). Largest first.
	 */
	public List<Cluster> clusters(int limit) {
		Map<Long, List<int[]>> cells = new HashMap<>();
		for (int[] hit : hits) {
			cells.computeIfAbsent(cellKey(Math.floorDiv(hit[0], CLUSTER_CELL), Math.floorDiv(hit[1], CLUSTER_CELL),
					Math.floorDiv(hit[2], CLUSTER_CELL)), k -> new ArrayList<>()).add(hit);
		}
		Map<Long, Boolean> seen = new HashMap<>();
		List<Cluster> clusters = new ArrayList<>();
		for (Long start : cells.keySet()) {
			if (seen.containsKey(start)) {
				continue;
			}
			List<int[]> members = new ArrayList<>();
			ArrayList<Long> queue = new ArrayList<>();
			queue.add(start);
			seen.put(start, true);
			while (!queue.isEmpty()) {
				long key = queue.removeLast();
				members.addAll(cells.get(key));
				int[] c = cellOf(key);
				for (int dx = -1; dx <= 1; dx++) {
					for (int dy = -1; dy <= 1; dy++) {
						for (int dz = -1; dz <= 1; dz++) {
							long next = cellKey(c[0] + dx, c[1] + dy, c[2] + dz);
							if (cells.containsKey(next) && !seen.containsKey(next)) {
								seen.put(next, true);
								queue.add(next);
							}
						}
					}
				}
			}
			clusters.add(cluster(members));
		}
		clusters.sort(Comparator.comparingInt(Cluster::count).reversed().thenComparingDouble(Cluster::distance));
		return clusters.subList(0, Math.min(limit, clusters.size()));
	}

	private Cluster cluster(List<int[]> members) {
		int[] bounds = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
		double sx = 0;
		double sy = 0;
		double sz = 0;
		double nearest = Double.MAX_VALUE;
		for (int[] p : members) {
			for (int i = 0; i < 3; i++) {
				bounds[i] = Math.min(bounds[i], p[i]);
				bounds[i + 3] = Math.max(bounds[i + 3], p[i]);
			}
			sx += p[0] + 0.5;
			sy += p[1] + 0.5;
			sz += p[2] + 0.5;
			nearest = Math.min(nearest, distance(p));
		}
		int n = members.size();
		return new Cluster(new double[]{round(sx / n), round(sy / n), round(sz / n)}, bounds, n, round(nearest));
	}

	// 21 bits per axis: cells of 8 blocks cover +-8 million blocks.
	private static long cellKey(int x, int y, int z) {
		return ((long) (x & 0x1FFFFF) << 42) | ((long) (y & 0x1FFFFF) << 21) | (z & 0x1FFFFF);
	}

	private static int[] cellOf(long key) {
		return new int[]{signed((int) (key >>> 42) & 0x1FFFFF), signed((int) (key >>> 21) & 0x1FFFFF), signed((int) key & 0x1FFFFF)};
	}

	private static int signed(int v) {
		return (v << 11) >> 11;
	}

	static double round(double v) {
		return Math.round(v * 10) / 10.0;
	}
}
