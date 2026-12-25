package io.github.duzzl.replaycore.spatial;

import java.util.List;

/**
 * World queries needed to rank camera candidates. The real implementation raycasts in the replay world;
 * tests use a fake.
 */
public interface RayProbe {
	enum Result {CLEAR, BLOCKED, UNKNOWN}

	/**
	 * @param inWorld  inside the world's height limits
	 * @param loaded   the chunk at the position exists in the replay at this time
	 * @param free     neither the camera block nor the one above is solid or fluid
	 * @param visible  rays to target points that are clear
	 * @param unknown  rays that pass unloaded chunks
	 */
	record CandidateCheck(boolean inWorld, boolean loaded, boolean free, int visible, int unknown, boolean skyVisible) {
	}

	/** One check per position, in order. Targets are the points to look at; bounds are min x,y,z / max x,y,z or null. */
	List<CandidateCheck> check(List<double[]> positions, List<double[]> targets, int[] targetBounds) throws Exception;
}
