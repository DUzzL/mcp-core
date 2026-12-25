package io.github.duzzl.replaycore.config;

import java.util.List;

/** The {@code vision} section of the config file: images returned to the model. */
public class VisionConfig {
	/** Size of screenshots and preview frames in pixels. Kept small to save model context. */
	public int previewWidth = 480;
	public int previewHeight = 270;
	/** Upper limit for frames in one contact sheet. */
	public int contactSheetMaxFrames = 16;
	/** JPEG quality for returned images, 0.1 to 1.0. */
	public double jpegQuality = 0.8;

	/** Replaces invalid values by those of {@code defaults} and adds a warning for each. */
	public void validate(VisionConfig defaults, List<String> warnings) {
		if (previewWidth < 64 || previewWidth > 3840 || previewHeight < 64 || previewHeight > 2160) {
			warnings.add("vision.previewWidth/previewHeight must be within 64x64 and 3840x2160, using "
					+ defaults.previewWidth + "x" + defaults.previewHeight);
			previewWidth = defaults.previewWidth;
			previewHeight = defaults.previewHeight;
		}
		if (contactSheetMaxFrames < 1 || contactSheetMaxFrames > 64) {
			warnings.add("vision.contactSheetMaxFrames must be between 1 and 64, using " + defaults.contactSheetMaxFrames);
			contactSheetMaxFrames = defaults.contactSheetMaxFrames;
		}
		if (!(jpegQuality >= 0.1 && jpegQuality <= 1.0)) {
			warnings.add("vision.jpegQuality must be between 0.1 and 1.0, using " + defaults.jpegQuality);
			jpegQuality = defaults.jpegQuality;
		}
	}
}
