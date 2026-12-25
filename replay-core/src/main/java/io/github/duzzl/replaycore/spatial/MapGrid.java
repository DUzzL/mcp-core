package io.github.duzzl.replaycore.spatial;

/**
 * Top-down sample of the world: column (ix, iz) covers world x = minX + ix*step, z = minZ + iz*step.
 * Arrays are row-major (iz * width + ix). Unloaded columns have {@code loaded[i] == false}.
 *
 * @param colors Minecraft map colors as 0xRRGGBB
 */
public record MapGrid(int minX, int minZ, int step, int width, int height, int[] heights, int[] colors, boolean[] loaded) {
	/** Exclusive eastern world X edge covered by the image ({@code minX + width * step}). */
	public int maxXExclusive() {
		return minX + width * step;
	}

	/** Exclusive southern world Z edge covered by the image ({@code minZ + height * step}). */
	public int maxZExclusive() {
		return minZ + height * step;
	}

	/** Inclusive easternmost block X covered by the image ({@code maxXExclusive() - 1}). */
	public int maxXInclusive() {
		return maxXExclusive() - 1;
	}

	/** Inclusive southernmost block Z covered by the image ({@code maxZExclusive() - 1}). */
	public int maxZInclusive() {
		return maxZExclusive() - 1;
	}

	public int index(int ix, int iz) {
		return iz * width + ix;
	}

	public double loadedFraction() {
		int count = 0;
		for (boolean value : loaded) {
			if (value) {
				count++;
			}
		}
		return loaded.length == 0 ? 0 : (double) count / loaded.length;
	}
}
