package io.github.duzzl.replaycore.brief;

/**
 * Highlight Reel: top-scored scenes, chronological, fast cuts, varied shot types.
 */
final class HighlightReelPlanner extends SceneSequencePlanner {
	@Override
	double maxCameraSpeed() {
		return 0;
	}
}
