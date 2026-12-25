package io.github.duzzl.replaycore.spatial;

import java.util.ArrayList;
import java.util.List;

/**
 * Which chunks of a scanned square the replay world has at one replay time. A replay only contains the chunks
 * the recording player had loaded; everything else renders as empty sky or void.
 *
 * @param minChunkX chunk x of column 0
 * @param minChunkZ chunk z of row 0
 * @param loaded    row-major (z * width + x), true = the chunk exists
 */
public record LoadedArea(int minChunkX, int minChunkZ, int width, int height, boolean[] loaded) {
	public boolean loaded(int ix, int iz) {
		return ix >= 0 && iz >= 0 && ix < width && iz < height && loaded[iz * width + ix];
	}

	public int count() {
		int count = 0;
		for (boolean value : loaded) {
			if (value) {
				count++;
			}
		}
		return count;
	}

	/** Block bounds [minX, minZ, maxX, maxZ] of all loaded chunks, or null if none is loaded. */
	public int[] blockBounds() {
		int[] chunks = chunkBounds();
		return chunks == null ? null : new int[]{(minChunkX + chunks[0]) << 4, (minChunkZ + chunks[1]) << 4,
				((minChunkX + chunks[2]) << 4) + 15, ((minChunkZ + chunks[3]) << 4) + 15};
	}

	/** Index bounds [minIx, minIz, maxIx, maxIz] of all loaded chunks, or null. */
	private int[] chunkBounds() {
		int minX = Integer.MAX_VALUE;
		int minZ = Integer.MAX_VALUE;
		int maxX = -1;
		int maxZ = -1;
		for (int iz = 0; iz < height; iz++) {
			for (int ix = 0; ix < width; ix++) {
				if (loaded[iz * width + ix]) {
					minX = Math.min(minX, ix);
					minZ = Math.min(minZ, iz);
					maxX = Math.max(maxX, ix);
					maxZ = Math.max(maxZ, iz);
				}
			}
		}
		return maxX < 0 ? null : new int[]{minX, minZ, maxX, maxZ};
	}

	/**
	 * A text map of the loaded chunks, cropped to them: one character per {@code cell} x {@code cell} chunks,
	 * '#' = all loaded, '+' = partly, '.' = none. Rows run north to south, characters west to east.
	 *
	 * @param originBlock receives the block x and z of the north-west corner of the first character
	 */
	public List<String> rows(int cell, int[] originBlock) {
		List<String> rows = new ArrayList<>();
		int[] bounds = chunkBounds();
		if (bounds == null) {
			return rows;
		}
		int startX = bounds[0] - Math.floorMod(bounds[0], cell);
		int startZ = bounds[1] - Math.floorMod(bounds[1], cell);
		originBlock[0] = (minChunkX + startX) << 4;
		originBlock[1] = (minChunkZ + startZ) << 4;
		for (int iz = startZ; iz <= bounds[3]; iz += cell) {
			StringBuilder row = new StringBuilder();
			for (int ix = startX; ix <= bounds[2]; ix += cell) {
				int hits = 0;
				for (int dz = 0; dz < cell; dz++) {
					for (int dx = 0; dx < cell; dx++) {
						if (loaded(ix + dx, iz + dz)) {
							hits++;
						}
					}
				}
				row.append(hits == cell * cell ? '#' : hits > 0 ? '+' : '.');
			}
			rows.add(row.toString());
		}
		return rows;
	}
}
