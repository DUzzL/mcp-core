package io.github.duzzl.replaycore.spatial;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Finds places worth showing in a sampled top-down grid of the world: connected areas of one biome, groups of
 * blocks that mark a structure, and groups of mobs. Pure; the samples come from the game through WorldProbe.
 */
public final class Landmarks {
	/** Surface or sea floor blocks that give a structure away, mapped to a readable name. */
	public static final Map<String, String> BLOCK_SIGNS = blockSigns();
	/** Mobs closer than this to a group's center belong to it. */
	static final double ENTITY_GROUP_RADIUS = 48;

	private Landmarks() {
	}

	private static Map<String, String> blockSigns() {
		Map<String, String> signs = new LinkedHashMap<>();
		for (String block : List.of("prismarine", "prismarine_bricks", "dark_prismarine", "sea_lantern")) {
			signs.put("minecraft:" + block, "ocean_monument");
		}
		for (String block : List.of("dirt_path", "hay_block", "bell", "composter")) {
			signs.put("minecraft:" + block, "village");
		}
		// Only blocks that hardly occur naturally at the surface: obsidian, magma and cobblestone would give
		// false signs at every lava pool and bubble column.
		signs.put("minecraft:crying_obsidian", "ruined_portal");
		for (String block : List.of("mossy_stone_bricks", "cracked_stone_bricks", "chiseled_stone_bricks")) {
			signs.put("minecraft:" + block, "stone_ruin");
		}
		for (String block : List.of("chiseled_sandstone", "cut_sandstone", "orange_terracotta", "blue_terracotta")) {
			signs.put("minecraft:" + block, "desert_structure");
		}
		signs.put("minecraft:spawner", "spawner");
		signs.put("minecraft:end_portal_frame", "end_portal");
		signs.put("minecraft:nether_portal", "nether_portal");
		return signs;
	}

	/**
	 * A grid of labels: cell (ix, iz) covers the {@code step} x {@code step} blocks from x = minX + ix*step,
	 * z = minZ + iz*step. A null label means not loaded or nothing of interest.
	 */
	public record Grid(int minX, int minZ, int step, int width, int height, String[] labels) {
	}

	/**
	 * @param cells  number of grid cells
	 * @param bounds [minX, minZ, maxX, maxZ] in blocks
	 */
	public record Region(String label, int cells, long areaBlocks, double centerX, double centerZ, int[] bounds, boolean touchesEdge) {
	}

	public record Entity(String type, double x, double y, double z) {
	}

	public record EntityGroup(String type, int count, double x, double y, double z) {
	}

	/** All mobs of one type: how many there are and where the largest groups stand. */
	public record EntityType(String type, int total, List<EntityGroup> largestGroups) {
	}

	/** Mob types by number, each with its largest groups (at most {@code groupsPerType}). */
	public static List<EntityType> types(List<Entity> entities, int groupsPerType) {
		Map<String, List<EntityGroup>> byType = new LinkedHashMap<>();
		for (EntityGroup group : groups(entities)) {
			byType.computeIfAbsent(group.type(), type -> new ArrayList<>()).add(group);
		}
		List<EntityType> types = new ArrayList<>();
		byType.forEach((type, groups) -> types.add(new EntityType(type, groups.stream().mapToInt(EntityGroup::count).sum(),
				groups.subList(0, Math.min(groupsPerType, groups.size())))));
		types.sort(Comparator.comparingInt(EntityType::total).reversed());
		return types;
	}

	/**
	 * Connected cells with the same label, largest first.
	 *
	 * @param diagonal also connect cells that only touch at a corner (for sparse structure blocks)
	 * @param minCells smaller regions are dropped
	 * @param loaded   per cell, whether the world exists there; a region next to a missing cell may continue there
	 */
	public static List<Region> regions(Grid grid, boolean[] loaded, boolean diagonal, int minCells) {
		boolean[] seen = new boolean[grid.labels().length];
		List<Region> regions = new ArrayList<>();
		for (int start = 0; start < grid.labels().length; start++) {
			String label = grid.labels()[start];
			if (label == null || seen[start]) {
				continue;
			}
			int cells = 0;
			long sumX = 0;
			long sumZ = 0;
			int minIx = Integer.MAX_VALUE;
			int minIz = Integer.MAX_VALUE;
			int maxIx = -1;
			int maxIz = -1;
			boolean edge = false;
			ArrayDeque<Integer> queue = new ArrayDeque<>();
			queue.add(start);
			seen[start] = true;
			while (!queue.isEmpty()) {
				int index = queue.poll();
				int ix = index % grid.width();
				int iz = index / grid.width();
				cells++;
				sumX += ix;
				sumZ += iz;
				minIx = Math.min(minIx, ix);
				minIz = Math.min(minIz, iz);
				maxIx = Math.max(maxIx, ix);
				maxIz = Math.max(maxIz, iz);
				for (int dz = -1; dz <= 1; dz++) {
					for (int dx = -1; dx <= 1; dx++) {
						if ((dx == 0 && dz == 0) || (!diagonal && dx != 0 && dz != 0)) {
							continue;
						}
						int nx = ix + dx;
						int nz = iz + dz;
						if (nx < 0 || nz < 0 || nx >= grid.width() || nz >= grid.height()) {
							edge = true;
							continue;
						}
						int neighbor = nz * grid.width() + nx;
						if (loaded != null && !loaded[neighbor]) {
							edge = true;
						}
						if (!seen[neighbor] && label.equals(grid.labels()[neighbor])) {
							seen[neighbor] = true;
							queue.add(neighbor);
						}
					}
				}
			}
			if (cells >= minCells) {
				int step = grid.step();
				regions.add(new Region(label, cells, (long) cells * step * step,
						grid.minX() + ((double) sumX / cells + 0.5) * step, grid.minZ() + ((double) sumZ / cells + 0.5) * step,
						new int[]{grid.minX() + minIx * step, grid.minZ() + minIz * step,
								grid.minX() + (maxIx + 1) * step - 1, grid.minZ() + (maxIz + 1) * step - 1}, edge));
			}
		}
		regions.sort(Comparator.comparingInt(Region::cells).reversed());
		return regions;
	}

	/** Mobs of one type that stand close together, largest group first. */
	public static List<EntityGroup> groups(List<Entity> entities) {
		Map<String, List<double[]>> byType = new LinkedHashMap<>();
		for (Entity entity : entities) {
			// Each group is [count, sumX, sumY, sumZ].
			List<double[]> groups = byType.computeIfAbsent(entity.type(), type -> new ArrayList<>());
			double[] nearest = null;
			for (double[] group : groups) {
				double dx = group[1] / group[0] - entity.x();
				double dz = group[3] / group[0] - entity.z();
				if (Math.hypot(dx, dz) <= ENTITY_GROUP_RADIUS) {
					nearest = group;
					break;
				}
			}
			if (nearest == null) {
				nearest = new double[4];
				groups.add(nearest);
			}
			nearest[0]++;
			nearest[1] += entity.x();
			nearest[2] += entity.y();
			nearest[3] += entity.z();
		}
		List<EntityGroup> result = new ArrayList<>();
		byType.forEach((type, groups) -> groups.forEach(g ->
				result.add(new EntityGroup(type, (int) g[0], g[1] / g[0], g[2] / g[0], g[3] / g[0]))));
		result.sort(Comparator.comparingInt(EntityGroup::count).reversed());
		return result;
	}
}
