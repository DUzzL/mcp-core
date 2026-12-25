package io.github.duzzl.replaycore.spatial;

/**
 * Coordinates a Minecraft world can have. Anything beyond comes from a broken or crafted replay or request and
 * is refused, so loops that walk along a line or over an area stay bounded.
 */
public final class WorldLimits {
	/** Horizontal limit in blocks (the world border cannot go beyond 29,999,984). */
	public static final double MAX_HORIZONTAL = 30_000_000;
	/** Vertical limit in blocks (dimension types allow -2032 to 2031; generous). */
	public static final double MAX_VERTICAL = 20_000;
	/** Longest line of sight that is checked against the world; farther targets count as unknown. */
	public static final double MAX_RAY = 1024;

	private WorldLimits() {
	}

	public static boolean inWorld(double x, double y, double z) {
		return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z) && Math.abs(x) <= MAX_HORIZONTAL
				&& Math.abs(z) <= MAX_HORIZONTAL && Math.abs(y) <= MAX_VERTICAL;
	}

	public static boolean inWorld(double[] point) {
		return point == null || point.length == 3 && inWorld(point[0], point[1], point[2]);
	}
}
