package io.github.duzzl.replaycore.config;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The {@code analysis} section of the config file: how a recording is condensed and how its scenes are scored. */
public class AnalysisConfig {
	/** Interval for sampling entity positions, in seconds of replay time. */
	public double positionSampleSeconds = 0.5;
	/** Block changes closer than this (blocks) are merged into one cluster. */
	public int blockClusterRadius = 16;
	/** Block changes further apart than this (seconds) start a new cluster. */
	public double blockClusterGapSeconds = 30.0;
	/** Weight of each event kind when scoring scenes. */
	public Map<String, Double> eventWeights = defaultEventWeights();
	/** Multiplier per scene type applied after event scoring. */
	public Map<String, Double> sceneTypeWeights = defaultSceneTypeWeights();

	/** Replaces invalid values by those of {@code defaults} and adds a warning for each. */
	public void validate(AnalysisConfig defaults, List<String> warnings) {
		if (!(positionSampleSeconds >= 0.05 && positionSampleSeconds <= 10)) {
			warnings.add("analysis.positionSampleSeconds must be between 0.05 and 10, using " + defaults.positionSampleSeconds);
			positionSampleSeconds = defaults.positionSampleSeconds;
		}
		if (blockClusterRadius < 1 || blockClusterRadius > 256) {
			warnings.add("analysis.blockClusterRadius must be between 1 and 256, using " + defaults.blockClusterRadius);
			blockClusterRadius = defaults.blockClusterRadius;
		}
		if (!(blockClusterGapSeconds > 0 && blockClusterGapSeconds <= 3600)) {
			warnings.add("analysis.blockClusterGapSeconds must be between 0 and 3600, using " + defaults.blockClusterGapSeconds);
			blockClusterGapSeconds = defaults.blockClusterGapSeconds;
		}
		eventWeights = validWeights("analysis.eventWeights", eventWeights, defaults.eventWeights, warnings);
		sceneTypeWeights = validWeights("analysis.sceneTypeWeights", sceneTypeWeights, defaults.sceneTypeWeights, warnings);
	}

	/** Keeps known keys with finite, non-negative values; missing keys fall back to their defaults. */
	private static Map<String, Double> validWeights(String name, Map<String, Double> weights, Map<String, Double> defaults, List<String> warnings) {
		Map<String, Double> result = new LinkedHashMap<>(defaults);
		if (weights == null) {
			return result;
		}
		for (Map.Entry<String, Double> entry : weights.entrySet()) {
			String key = entry.getKey();
			Double value = entry.getValue();
			if (!defaults.containsKey(key)) {
				warnings.add(name + "." + key + " is unknown, valid keys: " + defaults.keySet());
			} else if (value == null || !Double.isFinite(value) || value < 0) {
				warnings.add(name + "." + key + " must be a non-negative number, using " + defaults.get(key));
			} else {
				result.put(key, value);
			}
		}
		return result;
	}

	public static Map<String, Double> defaultEventWeights() {
		Map<String, Double> weights = new LinkedHashMap<>();
		weights.put("kill", 1.0);
		weights.put("death", 0.8);
		weights.put("explosion", 0.6);
		weights.put("advancement", 0.5);
		weights.put("damage", 0.3);
		weights.put("dimension_change", 0.3);
		weights.put("chat", 0.1);
		weights.put("join_leave", 0.05);
		weights.put("block_change", 0.02);
		weights.put("item_pickup", 0.02);
		return weights;
	}

	public static Map<String, Double> defaultSceneTypeWeights() {
		Map<String, Double> weights = new LinkedHashMap<>();
		weights.put("combat", 1.0);
		weights.put("building", 0.8);
		weights.put("exploration", 0.5);
		weights.put("social", 0.4);
		weights.put("travel", 0.3);
		weights.put("machinery", 0.1);
		return weights;
	}
}
