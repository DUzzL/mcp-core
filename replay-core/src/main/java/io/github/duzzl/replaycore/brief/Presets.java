package io.github.duzzl.replaycore.brief;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Preset registry: default brief (spec section 8) and planner per preset. New presets (e.g. Build Showcase,
 * Player POV) are added here without touching the validator or the tools.
 */
public final class Presets {
	public record Preset(String name, String title, String description, JsonObject defaults, PresetPlanner planner) {
	}

	private static final Map<String, Preset> PRESETS = new LinkedHashMap<>();

	static {
		register(new Preset("timelapse", "Timelapse",
				"Long replay range compressed into a short video: one slow orbit (or static view) around the largest build, "
						+ "time speed computed from range and duration, players hidden, fixed daytime.",
				json("""
						{"preset":"timelapse","replays":[{"id":"auto","time_range":"auto"}],"duration":30,
						 "focus":{"mode":"largest_build_cluster","region":"auto"},"pacing":"steady","time_speed":"auto",
						 "camera_style":"slow_orbit","camera":{"orbit_radius":"auto","orbit_degrees":90,"height_offset":15},
						 "hide":["hud","chat","nametags","players"],"fixed_daytime":6000,"render_preset":"default","output_path":"auto"}"""),
				new TimelapsePlanner()));
		register(new Preset("highlight_reel", "Highlight Reel",
				"Top-scored scenes in chronological order with fast cuts and varied shot types (never the same type twice in a row).",
				json("""
						{"preset":"highlight_reel","replays":[{"id":"auto","time_range":"auto"}],"duration":60,
						 "focus":{"mode":"top_scenes","min_score":0.6,"max_scenes":8},"pacing":"fast","time_speed":1.0,
						 "camera_style":"mixed","shot_length":{"min":3,"max":8},
						 "allowed_shots":["follow","over_shoulder","orbit","static","cut"],"hide":["hud","chat"],
						 "fixed_daytime":null,"render_preset":"default","output_path":"auto"}"""),
				new HighlightReelPlanner()));
		register(new Preset("cinematic", "Cinematic",
				"Few long, slow moves (at most about 4 blocks per second), opening with an establishing shot of the first scene.",
				json("""
						{"preset":"cinematic","replays":[{"id":"auto","time_range":"auto"}],"duration":90,
						 "focus":{"mode":"top_scenes","min_score":0.4,"max_scenes":4},"pacing":"slow","time_speed":1.0,
						 "camera_style":"smooth","shot_length":{"min":8,"max":20},
						 "allowed_shots":["establishing","dolly","orbit","follow"],"open_with":"establishing",
						 "hide":["hud","chat","nametags"],"fixed_daytime":null,"render_preset":"default","output_path":"auto"}"""),
				new CinematicPlanner()));
		register(new Preset("pvp_montage", "PvP Montage",
				"Combat scenes only (optionally only those involving given players), follow/over-shoulder shots, slow motion "
						+ "around kills.",
				json("""
						{"preset":"pvp_montage","replays":[{"id":"auto","time_range":"auto"}],"duration":45,
						 "focus":{"mode":"scene_type","types":["combat"],"actors":"auto"},"pacing":"fast","time_speed":1.0,
						 "slow_motion":{"on":["kill"],"factor":0.3,"window":[-1.5,1.0]},"camera_style":"dynamic",
						 "shot_length":{"min":2,"max":6},"allowed_shots":["follow","over_shoulder","orbit","cut"],
						 "hide":["hud","chat"],"fixed_daytime":null,"render_preset":"default","output_path":"auto"}"""),
				new PvpMontagePlanner()));
	}

	private Presets() {
	}

	public static void register(Preset preset) {
		PRESETS.put(preset.name(), preset);
	}

	public static Map<String, Preset> all() {
		return PRESETS;
	}

	public static Preset get(String name) {
		return PRESETS.get(name);
	}

	private static JsonObject json(String text) {
		return JsonParser.parseString(text).getAsJsonObject();
	}
}
