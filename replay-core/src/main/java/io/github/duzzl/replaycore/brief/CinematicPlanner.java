package io.github.duzzl.replaycore.brief;

/**
 * Cinematic: few long, slow moves (camera at most about 4 blocks per second), opening with an establishing shot.
 */
final class CinematicPlanner extends SceneSequencePlanner {
	static final double MAX_SPEED = 4.0;

	@Override
	double maxCameraSpeed() {
		return MAX_SPEED;
	}
}
