package io.github.duzzl.replaycore.config;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigSectionsTest {
	@Test
	void defaultsAreValid() {
		List<String> warnings = new ArrayList<>();
		new AnalysisConfig().validate(new AnalysisConfig(), warnings);
		new VisionConfig().validate(new VisionConfig(), warnings);
		assertEquals(List.of(), warnings);
	}

	@Test
	void invalidValuesFallBackToTheDefaultsWithAWarningEach() {
		AnalysisConfig analysis = new AnalysisConfig();
		analysis.positionSampleSeconds = Double.NaN;
		analysis.blockClusterRadius = 0;
		analysis.blockClusterGapSeconds = -1;
		analysis.eventWeights = new LinkedHashMap<>(Map.of("kill", 3.0));
		analysis.eventWeights.put("death", -1.0);
		analysis.eventWeights.put("dance", 1.0);
		analysis.sceneTypeWeights = null;
		VisionConfig vision = new VisionConfig();
		vision.previewWidth = 1;
		vision.contactSheetMaxFrames = 100;
		vision.jpegQuality = 7;
		List<String> warnings = new ArrayList<>();
		analysis.validate(new AnalysisConfig(), warnings);
		vision.validate(new VisionConfig(), warnings);

		assertEquals(0.5, analysis.positionSampleSeconds);
		assertEquals(16, analysis.blockClusterRadius);
		assertEquals(30.0, analysis.blockClusterGapSeconds);
		assertEquals(3.0, analysis.eventWeights.get("kill"), "valid entries are kept");
		assertEquals(0.8, analysis.eventWeights.get("death"));
		assertEquals(AnalysisConfig.defaultEventWeights().keySet(), analysis.eventWeights.keySet());
		assertEquals(AnalysisConfig.defaultSceneTypeWeights(), analysis.sceneTypeWeights);
		assertEquals(480, vision.previewWidth);
		assertEquals(270, vision.previewHeight);
		assertEquals(16, vision.contactSheetMaxFrames);
		assertEquals(0.8, vision.jpegQuality);
		assertEquals(8, warnings.size(), warnings.toString());
		assertTrue(warnings.stream().allMatch(w -> w.startsWith("analysis.") || w.startsWith("vision.")), warnings.toString());
	}
}
