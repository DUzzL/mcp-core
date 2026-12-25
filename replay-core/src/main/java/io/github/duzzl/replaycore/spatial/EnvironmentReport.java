package io.github.duzzl.replaycore.spatial;

import com.google.gson.JsonObject;
import io.github.duzzl.replaycore.analysis.TextSanitizer;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Turns an {@link EnvironmentSample} into JSON plus a one-line English description.
 */
public final class EnvironmentReport {
	/** Blocks worth mentioning even in small numbers. */
	static final Set<String> NOTABLE = Set.of("chest", "trapped_chest", "barrel", "ender_chest", "shulker_box", "spawner",
			"trial_spawner", "vault", "nether_portal", "end_portal", "end_portal_frame", "end_gateway", "beacon", "conduit",
			"enchanting_table", "anvil", "brewing_stand", "crafting_table", "furnace", "blast_furnace", "smoker", "lectern",
			"bell", "respawn_anchor", "lodestone", "jukebox", "note_block", "piston", "sticky_piston", "observer", "hopper",
			"dispenser", "dropper", "redstone_wire", "repeater", "comparator", "tnt", "obsidian", "crying_obsidian", "glowstone",
			"sea_lantern", "torch", "lantern", "campfire", "composter", "farmland", "rail", "powered_rail", "sculk_shrieker",
			"sculk_sensor", "budding_amethyst", "ancient_debris", "diamond_ore", "deepslate_diamond_ore", "emerald_ore");

	private EnvironmentReport() {
	}

	public static JsonObject toJson(EnvironmentSample s) {
		JsonObject json = new JsonObject();
		// Dimension and biome names come from the recording's registries (data packs can define any).
		json.addProperty("dimension_untrusted", TextSanitizer.identifier(s.dimension()));
		json.addProperty("biome_untrusted", TextSanitizer.identifier(s.biome()));
		json.addProperty("loaded", s.loaded());
		json.addProperty("unloaded_fraction", s.samples() == 0 ? 1.0 : round((double) s.unloadedSamples() / s.samples()));
		if (s.groundY() != null) {
			json.addProperty("ground_y", s.groundY());
		}
		if (s.ceilingDistance() != null) {
			json.addProperty("ceiling_distance_blocks", s.ceilingDistance());
		}
		json.addProperty("sky_visible", s.skyVisible());
		double known = Math.max(1, s.rays() - s.raysUnknown());
		json.addProperty("enclosure", round(s.raysBlocked() / known));
		json.addProperty("setting", setting(s));
		int loadedSamples = Math.max(1, s.samples() - s.unloadedSamples());
		json.addProperty("water_fraction", round((double) s.water() / loadedSamples));
		json.addProperty("lava_fraction", round((double) s.lava() / loadedSamples));
		json.addProperty("air_fraction", round((double) s.air() / loadedSamples));
		JsonObject notable = new JsonObject();
		notable(s).forEach(notable::addProperty);
		json.add("notable_blocks", notable);
		JsonObject common = new JsonObject();
		s.blocks().entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(10)
				.forEach(e -> common.addProperty(e.getKey(), e.getValue()));
		json.add("most_common_blocks", common);
		json.addProperty("summary", summary(s));
		return json;
	}

	/** open, partly_enclosed, enclosed, underground or underwater. */
	static String setting(EnvironmentSample s) {
		int loadedSamples = Math.max(1, s.samples() - s.unloadedSamples());
		if ((double) s.water() / loadedSamples > 0.5) {
			return "underwater";
		}
		double known = Math.max(1, s.rays() - s.raysUnknown());
		double enclosure = s.raysBlocked() / known;
		if (!s.skyVisible() && enclosure > 0.7 && s.groundY() != null && s.ceilingDistance() != null) {
			return "underground";
		}
		if (enclosure > 0.7) {
			return "enclosed";
		}
		if (enclosure > 0.4 || !s.skyVisible()) {
			return "partly_enclosed";
		}
		return "open";
	}

	static Map<String, Integer> notable(EnvironmentSample s) {
		Map<String, Integer> result = new java.util.TreeMap<>();
		s.blocks().forEach((block, count) -> {
			String name = block.startsWith("minecraft:") ? block.substring(10) : block;
			if (NOTABLE.contains(name) || name.endsWith("_bed") || name.endsWith("shulker_box") || name.endsWith("_sign")) {
				result.put(block, count);
			}
		});
		return result;
	}

	static String summary(EnvironmentSample s) {
		if (!s.loaded()) {
			return "This area is not loaded in the replay at this time (the recording player was too far away).";
		}
		List<String> parts = new ArrayList<>();
		parts.add("biome \"" + pretty(TextSanitizer.identifier(s.biome())) + "\" in dimension \""
				+ pretty(TextSanitizer.identifier(s.dimension())) + "\"");
		parts.add(setting(s).replace('_', ' '));
		if (s.groundY() != null) {
			parts.add("ground at y=" + s.groundY());
		}
		if (s.ceilingDistance() != null) {
			parts.add("ceiling " + s.ceilingDistance() + " blocks up");
		}
		int loadedSamples = Math.max(1, s.samples() - s.unloadedSamples());
		if (s.water() * 10 > loadedSamples) {
			parts.add("water nearby");
		}
		if (s.lava() * 50 > loadedSamples) {
			parts.add("lava nearby");
		}
		Map<String, Integer> notable = notable(s);
		if (!notable.isEmpty()) {
			List<String> items = new ArrayList<>();
			notable.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(5)
					.forEach(e -> items.add(e.getValue() + " " + pretty(e.getKey())));
			parts.add("notable: " + String.join(", ", items));
		}
		if (s.unloadedSamples() * 4 > s.samples()) {
			parts.add("partly unloaded");
		}
		String text = String.join(", ", parts);
		return text.substring(0, 1).toUpperCase(Locale.ROOT) + text.substring(1);
	}

	private static String pretty(String id) {
		String name = id.contains(":") ? id.substring(id.indexOf(':') + 1) : id;
		return name.replace('_', ' ');
	}

	private static double round(double value) {
		return Math.round(value * 100) / 100.0;
	}
}
