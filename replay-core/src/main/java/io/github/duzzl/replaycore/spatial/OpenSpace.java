package io.github.duzzl.replaycore.spatial;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.List;

/**
 * Free air volumes in a box of the replay world (caves, an ancient city, a hall): connected air with at least
 * {@link #MIN_CLEARANCE} blocks of room in every direction, each with the place that has the most room as a camera
 * position. Pure; the world probe fills the air mask.
 */
public final class OpenSpace {
	/** Room in blocks a camera needs around it (Chebyshev distance to the nearest non-air block). */
	public static final int MIN_CLEARANCE = 2;
	/** Room is measured up to this many blocks. */
	static final int MAX_CLEARANCE = 6;

	public final int[] origin;
	public final int sizeX;
	public final int sizeY;
	public final int sizeZ;
	/** Air that can hold a camera: no solid block, no fluid, and (if asked) no sky above. */
	public final BitSet air;
	public int chunkColumns;
	public int unloadedColumns;

	public OpenSpace(int[] origin, int sizeX, int sizeY, int sizeZ) {
		this.origin = origin;
		this.sizeX = sizeX;
		this.sizeY = sizeY;
		this.sizeZ = sizeZ;
		this.air = new BitSet(sizeX * sizeY * sizeZ);
	}

	public int index(int x, int y, int z) {
		return (y * sizeZ + z) * sizeX + x;
	}

	public void setAir(int x, int y, int z) {
		air.set(index(x, y, z));
	}

	/**
	 * @param center     middle of the space (blocks)
	 * @param bounds     min x, y, z, max x, y, z of the space's roomy part
	 * @param volume     air blocks with enough room
	 * @param camera     block center with the most room
	 * @param clearance  room at the camera in blocks (at most {@link #MAX_CLEARANCE})
	 * @param lookAt     the far end of the space as seen from the camera
	 */
	public record Space(double[] center, int[] bounds, int volume, double[] camera, int clearance, double[] lookAt) {
	}

	/** Spaces with at least {@code minVolume} roomy blocks, largest first. */
	public List<Space> spaces(int minVolume, int limit) {
		int[] room = clearance();
		BitSet seen = new BitSet(room.length);
		List<Space> spaces = new ArrayList<>();
		int[] stack = new int[64];
		for (int start = 0; start < room.length; start++) {
			if (room[start] < MIN_CLEARANCE || seen.get(start)) {
				continue;
			}
			int top = 0;
			stack[top++] = start;
			seen.set(start);
			int[] members = new int[64];
			int count = 0;
			while (top > 0) {
				int i = stack[--top];
				if (count == members.length) {
					members = java.util.Arrays.copyOf(members, count * 2);
				}
				members[count++] = i;
				int x = i % sizeX;
				int z = (i / sizeX) % sizeZ;
				int y = i / (sizeX * sizeZ);
				int[][] steps = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
				for (int[] d : steps) {
					int nx = x + d[0];
					int ny = y + d[1];
					int nz = z + d[2];
					if (nx < 0 || ny < 0 || nz < 0 || nx >= sizeX || ny >= sizeY || nz >= sizeZ) {
						continue;
					}
					int n = index(nx, ny, nz);
					if (room[n] >= MIN_CLEARANCE && !seen.get(n)) {
						seen.set(n);
						if (top == stack.length) {
							stack = java.util.Arrays.copyOf(stack, top * 2);
						}
						stack[top++] = n;
					}
				}
			}
			if (count >= minVolume) {
				spaces.add(space(java.util.Arrays.copyOf(members, count), room));
			}
		}
		spaces.sort(Comparator.comparingInt(Space::volume).reversed());
		return spaces.subList(0, Math.min(limit, spaces.size()));
	}

	private Space space(int[] members, int[] room) {
		int[] bounds = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
		double sx = 0;
		double sy = 0;
		double sz = 0;
		for (int i : members) {
			int[] p = world(i);
			for (int a = 0; a < 3; a++) {
				bounds[a] = Math.min(bounds[a], p[a]);
				bounds[a + 3] = Math.max(bounds[a + 3], p[a]);
			}
			sx += p[0] + 0.5;
			sy += p[1] + 0.5;
			sz += p[2] + 0.5;
		}
		int n = members.length;
		double[] center = {sx / n, sy / n, sz / n};
		// Camera: most room; among those, closest to the middle.
		int best = members[0];
		double bestDistance = Double.MAX_VALUE;
		for (int i : members) {
			double d = distance(world(i), center);
			if (room[i] > room[best] || (room[i] == room[best] && d < bestDistance)) {
				best = i;
				bestDistance = d;
			}
		}
		int[] c = world(best);
		double[] camera = {c[0] + 0.5, c[1] + 0.5, c[2] + 0.5};
		// Look at the roomy block farthest from the camera: the shot shows the depth of the space.
		int far = best;
		double farDistance = -1;
		for (int i : members) {
			double d = distance(world(i), camera);
			if (d > farDistance) {
				far = i;
				farDistance = d;
			}
		}
		int[] f = world(far);
		return new Space(new double[]{round(center[0]), round(center[1]), round(center[2])},
				bounds, n, camera, room[best], new double[]{f[0] + 0.5, f[1] + 0.5, f[2] + 0.5});
	}

	/** Room per cell: how many times it survives shrinking the air by one block in every direction (0 = not air). */
	int[] clearance() {
		int total = sizeX * sizeY * sizeZ;
		int[] room = new int[total];
		BitSet current = (BitSet) air.clone();
		for (int i = current.nextSetBit(0); i >= 0; i = current.nextSetBit(i + 1)) {
			room[i] = 1;
		}
		for (int level = 2; level <= MAX_CLEARANCE + 1; level++) {
			current = erode(current);
			if (current.isEmpty()) {
				break;
			}
			for (int i = current.nextSetBit(0); i >= 0; i = current.nextSetBit(i + 1)) {
				room[i] = level;
			}
		}
		// A cell that survived k-1 erosions has k-1 blocks of air around it.
		for (int i = 0; i < total; i++) {
			room[i] = Math.max(0, room[i] - 1);
		}
		return room;
	}

	/** Keeps cells whose 3x3x3 neighbourhood is all set (the box edge counts as not set). */
	private BitSet erode(BitSet in) {
		BitSet x = shrinkAxis(in, 1, sizeX, 0);
		BitSet z = shrinkAxis(x, sizeX, sizeZ, 1);
		return shrinkAxis(z, sizeX * sizeZ, sizeY, 2);
	}

	private BitSet shrinkAxis(BitSet in, int stride, int length, int axis) {
		BitSet out = new BitSet(in.size());
		for (int i = in.nextSetBit(0); i >= 0; i = in.nextSetBit(i + 1)) {
			int coordinate = (i / stride) % length;
			if (coordinate == 0 || coordinate == length - 1) {
				continue;
			}
			if (in.get(i - stride) && in.get(i + stride)) {
				out.set(i);
			}
		}
		return out;
	}

	private int[] world(int i) {
		int x = i % sizeX;
		int z = (i / sizeX) % sizeZ;
		int y = i / (sizeX * sizeZ);
		return new int[]{origin[0] + x, origin[1] + y, origin[2] + z};
	}

	private static double distance(int[] p, double[] q) {
		double dx = p[0] + 0.5 - q[0];
		double dy = p[1] + 0.5 - q[1];
		double dz = p[2] + 0.5 - q[2];
		return Math.sqrt(dx * dx + dy * dy + dz * dz);
	}

	public double unloadedShare() {
		return chunkColumns == 0 ? 0 : (double) unloadedColumns / chunkColumns;
	}

	private static double round(double value) {
		return Math.round(value * 10) / 10.0;
	}
}
