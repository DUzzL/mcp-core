package io.github.duzzl.replaycore.spatial;

import java.util.Map;

/**
 * Raw environment statistics around a point, read from the replay world.
 *
 * @param groundY         y of the first solid block at or below the point (null if none within 64 or unloaded)
 * @param ceilingDistance blocks to the first solid block above (null if none within 64)
 * @param rays            rays cast in 26 directions (16 blocks long)
 * @param samples         sampled block positions in the cube around the point
 * @param blocks          block id to count among sampled non-air, non-fluid blocks
 */
public record EnvironmentSample(String dimension, String biome, int minY, int maxY, boolean loaded, Integer groundY,
								Integer ceilingDistance, boolean skyVisible, int rays, int raysBlocked, int raysUnknown,
								int samples, int unloadedSamples, int water, int lava, int air, Map<String, Integer> blocks) {
}
