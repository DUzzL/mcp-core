package io.github.duzzl.replaycore.brief;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.github.duzzl.replaycore.project.SafePaths;
import io.github.duzzl.replaycore.shots.ShotMath;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.github.duzzl.replaycore.brief.FieldChecks.given;
import static io.github.duzzl.replaycore.brief.FieldChecks.number;
import static io.github.duzzl.replaycore.brief.FieldChecks.range;

/**
 * Validates a brief against the schema and merges it over its preset's defaults. Unknown fields are errors
 * that list the valid fields (at every nesting level); fields that have no effect with the chosen preset and focus are
 * warnings. The output settings differ between the mods, so each passes its {@link OutputFields}.
 */
public final class BriefValidator {
	public static final int MIN_FOV = 30;
	public static final int MAX_FOV = 110;
	static final Set<String> FOCUS_FIELDS = Set.of("mode", "region", "min_score", "max_scenes", "types", "actors", "scene_ids");
	static final Set<String> FOCUS_MODES = Set.of("largest_build_cluster", "top_scenes", "scene_type", "scene_ids");
	static final Set<String> REPLAY_FIELDS = Set.of("id", "time_range");
	static final int MAX_REPLAYS = 20;
	static final Set<String> CAMERA_FIELDS = Set.of("orbit_radius", "orbit_degrees", "height_offset");
	static final Set<String> SHOT_LENGTH_FIELDS = Set.of("min", "max");
	static final Set<String> SLOW_MOTION_FIELDS = Set.of("on", "factor", "window");
	static final Set<String> PACING = Set.of("steady", "fast", "slow");
	static final Set<String> CAMERA_STYLES = Set.of("slow_orbit", "static", "mixed", "smooth", "dynamic");
	static final Set<String> SCENE_TYPES = Set.of("combat", "building", "machinery", "social", "travel", "exploration");

	public record Result(Brief brief, List<String> errors, List<String> warnings) {
		public boolean ok() {
			return errors.isEmpty();
		}
	}

	private BriefValidator() {
	}

	/** All top-level fields any preset understands. */
	public static Set<String> validFields(OutputFields output) {
		Set<String> fields = new LinkedHashSet<>();
		Presets.all().values().forEach(p -> fields.addAll(p.defaults().keySet()));
		fields.addAll(output.names());
		fields.add("fov");
		return fields;
	}

	public static Result validate(JsonObject input, OutputFields output) {
		List<String> errors = new ArrayList<>();
		List<String> warnings = new ArrayList<>();
		Set<String> valid = validFields(output);
		for (String key : input.keySet()) {
			if (!valid.contains(key)) {
				errors.add("Unknown field '" + key + "'. Valid fields: " + valid);
			}
		}
		String presetName = input.has("preset") && input.get("preset").isJsonPrimitive() ? input.get("preset").getAsString() : null;
		Presets.Preset preset = presetName == null ? null : Presets.get(presetName);
		if (preset == null) {
			errors.add("preset is required and must be one of " + Presets.all().keySet());
			return new Result(null, errors, warnings);
		}
		for (String key : input.keySet()) {
			if (valid.contains(key) && !preset.defaults().has(key) && !"fov".equals(key) && !output.names().contains(key)
					&& !preset.planner().optionalFields().contains(key)) {
				warnings.add("Field '" + key + "' is ignored by the " + presetName + " preset.");
			}
		}
		JsonObject merged = merge(preset.defaults(), input);
		checkTypes(merged, output, errors);
		Brief brief = new Brief(merged);
		if (errors.isEmpty()) {
			checkDuration(brief, errors);
			warnWithoutEffect(preset, input, brief, warnings);
		}
		return new Result(errors.isEmpty() ? brief : null, errors, warnings);
	}

	/** Deep merge: objects merge recursively, everything else (arrays, values, null) replaces. */
	static JsonObject merge(JsonObject defaults, JsonObject override) {
		JsonObject result = defaults.deepCopy();
		for (Map.Entry<String, JsonElement> entry : override.entrySet()) {
			JsonElement base = result.get(entry.getKey());
			if (base != null && base.isJsonObject() && entry.getValue().isJsonObject()) {
				result.add(entry.getKey(), merge(base.getAsJsonObject(), entry.getValue().getAsJsonObject()));
			} else {
				result.add(entry.getKey(), entry.getValue().deepCopy());
			}
		}
		return result;
	}

	private static void checkTypes(JsonObject b, OutputFields output, List<String> errors) {
		// replays
		JsonElement replays = b.get("replays");
		if (replays == null || !replays.isJsonArray() || replays.getAsJsonArray().isEmpty()) {
			errors.add("replays must be a non-empty list of {id, time_range}");
		} else {
			JsonArray list = replays.getAsJsonArray();
			if (list.size() > MAX_REPLAYS) {
				errors.add("replays has " + list.size() + " entries; at most " + MAX_REPLAYS + " clips are supported");
			}
			Set<String> seen = new java.util.HashSet<>();
			for (int i = 0; i < list.size(); i++) {
				if (list.size() > 1 && list.get(i).isJsonObject()) {
					JsonElement id = list.get(i).getAsJsonObject().get("id");
					if (id == null || isString(id, "auto")) {
						errors.add("replays[" + i + "].id must name a working copy (e.g. \"r2\"): \"auto\" is only allowed with one replay");
					} else if (id.isJsonPrimitive() && !seen.add(id.getAsString())) {
						errors.add("replays[" + i + "].id " + id.getAsString() + " is listed twice; use one entry per replay (one clip each)");
					}
				}
				if (!list.get(i).isJsonObject()) {
					errors.add("replays[" + i + "] must be an object {id, time_range}");
					continue;
				}
				JsonObject r = list.get(i).getAsJsonObject();
				unknown("replays[" + i + "]", r, REPLAY_FIELDS, errors);
				JsonElement id = r.get("id");
				if (id != null && !(isString(id, "auto") || (id.isJsonPrimitive() && id.getAsString().matches("^r[0-9]{1,6}$")))) {
					errors.add("replays[" + i + "].id must be \"auto\" (the open replay) or a working copy ID like \"r1\"");
				}
				JsonElement range = r.get("time_range");
				if (range != null && !isString(range, "auto")) {
					if (!range.isJsonArray() || range.getAsJsonArray().size() != 2 || !number(range.getAsJsonArray().get(0))
							|| !number(range.getAsJsonArray().get(1))
							|| range.getAsJsonArray().get(1).getAsDouble() <= range.getAsJsonArray().get(0).getAsDouble()
							|| range.getAsJsonArray().get(0).getAsDouble() < 0) {
						errors.add("replays[" + i + "].time_range must be \"auto\" or [start_seconds, end_seconds] with end > start >= 0");
					}
				}
			}
		}
		range("", b, "duration", 1, 3600, false, errors);
		enumValue(b, "pacing", PACING, errors);
		enumValue(b, "camera_style", CAMERA_STYLES, errors);
		JsonElement speed = b.get("time_speed");
		if (speed != null && !isString(speed, "auto") && !(number(speed) && speed.getAsDouble() >= 0.05 && speed.getAsDouble() <= 1000)) {
			errors.add("time_speed must be \"auto\" or a number from 0.05 to 1000 (replay seconds per video second)");
		}
		JsonElement daytime = b.get("fixed_daytime");
		if (daytime != null && !daytime.isJsonNull() && !(number(daytime) && daytime.getAsDouble() >= 0 && daytime.getAsDouble() <= 24000)) {
			errors.add("fixed_daytime must be null or ticks from 0 to 24000 (6000 = noon, 18000 = midnight)");
		}
		JsonElement hide = b.get("hide");
		if (hide != null) {
			if (!hide.isJsonArray()) {
				errors.add("hide must be a list, valid values: " + output.hideValues());
			} else {
				for (JsonElement value : hide.getAsJsonArray()) {
					if (!value.isJsonPrimitive() || !output.hideValues().contains(value.getAsString())) {
						errors.add("hide contains '" + value + "', valid values: " + output.hideValues());
					}
				}
			}
		}
		output.check(b, errors);
		if (given(b, "fov")) {
			range("", b, "fov", MIN_FOV, MAX_FOV, true, errors);
		}
		JsonElement outputPath = b.get("output_path");
		if (outputPath != null && !isString(outputPath, "auto")) {
			String problem = outputPath.isJsonPrimitive() ? SafePaths.checkName("output_path", outputPath.getAsString()) : "output_path must be a string";
			if (problem != null) {
				errors.add(problem + " (output_path is a file name inside the project's output folder, or \"auto\")");
			}
		}
		JsonElement focus = b.get("focus");
		if (focus != null) {
			if (!focus.isJsonObject()) {
				errors.add("focus must be an object with fields " + FOCUS_FIELDS);
			} else {
				JsonObject f = focus.getAsJsonObject();
				unknown("focus", f, FOCUS_FIELDS, errors);
				enumValue(f, "mode", FOCUS_MODES, errors);
				JsonElement region = f.get("region");
				if (region != null && !isString(region, "auto")) {
					errors.add("focus.region only supports \"auto\": the presets choose the place from the analysis. To film a certain place, "
							+ "add the shot with add_shot or set_plan and give it a target.");
				}
				range("focus.", f, "min_score", 0, 1, false, errors);
				range("focus.", f, "max_scenes", 1, 50, true, errors);
				stringList(f, "types", SCENE_TYPES, errors);
				JsonElement actors = f.get("actors");
				if (actors != null && !isString(actors, "auto") && !isStringArray(actors)) {
					errors.add("focus.actors must be \"auto\" or a list of player names");
				}
				JsonElement ids = f.get("scene_ids");
				if (ids != null && !ids.isJsonArray()) {
					errors.add("focus.scene_ids must be a list like [\"s1\", \"s4\"] (with several replays \"r2/s4\" means scene s4 of r2)");
				} else if (ids != null) {
					for (JsonElement id : ids.getAsJsonArray()) {
						if (!id.isJsonPrimitive() || !id.getAsString().matches("^(r[0-9]{1,6}/)?s[0-9]{1,6}$")) {
							errors.add("focus.scene_ids entries must look like \"s4\" or \"r2/s4\"");
							break;
						}
					}
				}
			}
		}
		// A null or another type in place of one of these objects would replace the preset's defaults as a whole and fail
		// later, while planning; so it is an error here.
		JsonElement camera = b.get("camera");
		if (object("camera", camera, CAMERA_FIELDS, "", errors)) {
			unknown("camera", camera.getAsJsonObject(), CAMERA_FIELDS, errors);
			JsonElement radius = camera.getAsJsonObject().get("orbit_radius");
			if (radius != null && !isString(radius, "auto") && !(number(radius) && radius.getAsDouble() >= 2 && radius.getAsDouble() <= 512)) {
				errors.add("camera.orbit_radius must be \"auto\" or 2..512 blocks");
			}
			if (given(camera.getAsJsonObject(), "orbit_degrees")) {
				range("camera.", camera.getAsJsonObject(), "orbit_degrees", -720, 720, false, errors);
			}
			if (given(camera.getAsJsonObject(), "height_offset")) {
				range("camera.", camera.getAsJsonObject(), "height_offset", -64, 256, false, errors);
			}
		}
		JsonElement length = b.get("shot_length");
		if (object("shot_length", length, SHOT_LENGTH_FIELDS, "", errors)) {
			JsonObject l = length.getAsJsonObject();
			unknown("shot_length", l, SHOT_LENGTH_FIELDS, errors);
			range("shot_length.", l, "min", 0.5, 120, false, errors);
			range("shot_length.", l, "max", 0.5, 300, false, errors);
			if (number(l.get("min")) && number(l.get("max")) && l.get("min").getAsDouble() > l.get("max").getAsDouble()) {
				errors.add("shot_length.min must not exceed shot_length.max");
			}
		}
		JsonElement slow = b.get("slow_motion");
		if (object("slow_motion", slow, SLOW_MOTION_FIELDS, "; to turn slow motion off, use {\"on\": []}", errors)) {
			JsonObject s = slow.getAsJsonObject();
			unknown("slow_motion", s, SLOW_MOTION_FIELDS, errors);
			range("slow_motion.", s, "factor", 0.05, 1, false, errors);
			JsonElement window = s.get("window");
			if (window != null && (!window.isJsonArray() || window.getAsJsonArray().size() != 2 || !number(window.getAsJsonArray().get(0))
					|| !number(window.getAsJsonArray().get(1)) || window.getAsJsonArray().get(0).getAsDouble() > 0
					|| window.getAsJsonArray().get(1).getAsDouble() < 0)) {
				errors.add("slow_motion.window must be [seconds_before (<= 0), seconds_after (>= 0)] relative to the event");
			}
			stringList(s, "on", Set.of("kill", "death", "explosion"), errors);
		}
		JsonElement allowed = b.get("allowed_shots");
		if (allowed != null) {
			Set<String> shotTypes = new LinkedHashSet<>(ShotMath.TYPES);
			shotTypes.add("cut");
			stringList(b, "allowed_shots", shotTypes, errors);
		}
		JsonElement open = b.get("open_with");
		if (open != null && !open.isJsonNull() && !(open.isJsonPrimitive() && ShotMath.TYPES.contains(open.getAsString()))) {
			errors.add("open_with must be null or a shot type: " + ShotMath.TYPES);
		}
	}

	/**
	 * Spec: the video cannot be longer than the selected replay time allows. With time_speed = replay seconds per
	 * video second (as in the Timelapse rule), the longest possible video is range / time_speed.
	 */
	private static void checkDuration(Brief brief, List<String> errors) {
		List<Brief.Clip> clips = brief.clips();
		if (brief.duration() < clips.size()) {
			errors.add("duration must be at least 1 s per replay (" + clips.size() + " replays)");
		}
		Double speed = brief.timeSpeed();
		if (speed == null || clips.stream().anyMatch(c -> c.timeRange() == null)) {
			return;
		}
		double selected = clips.stream().mapToDouble(c -> c.timeRange()[1] - c.timeRange()[0]).sum();
		double max = selected / speed;
		if (brief.duration() > max + 1e-6) {
			errors.add(String.format(java.util.Locale.ROOT, "duration %.1f s is longer than the selected replay time allows: "
							+ "%.1f s of replay at time_speed %s gives at most %.1f s of video. Shorten duration or widen time_range.",
					brief.duration(), selected, speed, max));
		}
	}

	/**
	 * Warns about valid fields that change nothing for this preset and focus, so a wish is never dropped silently. Values
	 * equal to the preset's default are not worth a warning.
	 */
	private static void warnWithoutEffect(Presets.Preset preset, JsonObject input, Brief brief, List<String> warnings) {
		JsonObject defaults = preset.defaults();
		boolean timelapse = preset.planner() instanceof TimelapsePlanner;
		if (changed(input, defaults, "pacing")) {
			warnings.add("Field 'pacing' has no effect. The pace of the video comes from duration and time_speed"
					+ (timelapse ? "" : ", and shot_length") + "; set those instead.");
		}
		if (changed(input, defaults, "camera_style")) {
			if (!timelapse) {
				warnings.add("Field 'camera_style' has no effect with the " + preset.name() + " preset; choose the shot types with "
						+ "allowed_shots.");
			} else if (!Set.of("slow_orbit", "static").contains(brief.cameraStyle())) {
				warnings.add("camera_style '" + brief.cameraStyle() + "' does not exist for a timelapse, which uses slow_orbit or "
						+ "static; slow_orbit is used.");
			}
		}
		for (String field : List.of("allowed_shots", "open_with")) {
			List<String> types = "open_with".equals(field) ? brief.openWith() == null ? List.of() : List.of(brief.openWith()) : brief.allowedShots();
			List<String> unplanned = types.stream().filter(t -> !PlannerSupport.PLANNED_TYPES.contains(t)).toList();
			if (changed(input, defaults, field) && !unplanned.isEmpty()) {
				warnings.add(field + " names " + unplanned + ", which plan_from_brief never builds; add such shots with add_shot.");
			}
		}
		if (input.has("focus")) {
			warnFocusWithoutEffect(preset, input.getAsJsonObject("focus"), brief, timelapse, warnings);
		}
	}

	private static void warnFocusWithoutEffect(Presets.Preset preset, JsonObject focus, Brief brief, boolean timelapse, List<String> warnings) {
		JsonObject defaults = preset.defaults().has("focus") ? preset.defaults().getAsJsonObject("focus") : new JsonObject();
		if (timelapse) {
			List<String> ignored = focus.keySet().stream().filter(key -> changed(focus, defaults, key)).map(key -> "focus." + key).toList();
			if (!ignored.isEmpty()) {
				warnings.add("The timelapse preset ignores " + String.join(", ", ignored) + ": it always films the largest build in "
						+ "time_range (or, without one, the area where the players were). For another place, add the shot with add_shot.");
			}
			return;
		}
		String mode = brief.focusMode();
		if ("largest_build_cluster".equals(mode)) {
			warnings.add("focus.mode largest_build_cluster only exists for the timelapse preset; top_scenes is used instead.");
			mode = "top_scenes";
		}
		// Which modes a field belongs to (see PlannerSupport.select).
		Map<String, Set<String>> modes = Map.of("min_score", Set.of("top_scenes"), "max_scenes", Set.of("top_scenes", "scene_type"),
				"types", Set.of("scene_type"), "actors", Set.of("scene_type"), "scene_ids", Set.of("scene_ids"));
		for (String key : focus.keySet()) {
			// A PvP montage also uses the actors to decide whose kills are shown in slow motion.
			boolean usedAnyway = "actors".equals(key) && preset.planner() instanceof PvpMontagePlanner;
			if (modes.containsKey(key) && !modes.get(key).contains(mode) && !usedAnyway && changed(focus, defaults, key)) {
				warnings.add("focus." + key + " has no effect with focus.mode " + mode + "; it belongs to mode "
						+ String.join(" or ", new java.util.TreeSet<>(modes.get(key))) + ".");
			}
		}
	}

	private static boolean changed(JsonObject input, JsonObject defaults, String key) {
		return input.has(key) && !input.get(key).equals(defaults.get(key));
	}

	private static void unknown(String path, JsonObject object, Set<String> valid, List<String> errors) {
		for (String key : object.keySet()) {
			if (!valid.contains(key)) {
				errors.add("Unknown field '" + path + "." + key + "'. Valid fields: " + valid);
			}
		}
	}

	private static void enumValue(JsonObject object, String key, Set<String> valid, List<String> errors) {
		JsonElement value = object.get(key);
		if (value != null && !(value.isJsonPrimitive() && valid.contains(value.getAsString()))) {
			errors.add(key + " must be one of " + valid);
		}
	}

	/** True if a nested object is there; false if it was left out. Anything else in its place is an error. */
	private static boolean object(String key, JsonElement value, Set<String> fields, String hint, List<String> errors) {
		if (value == null || value.isJsonObject()) {
			return value != null;
		}
		errors.add(key + " must be an object with fields " + fields + hint);
		return false;
	}

	private static boolean isStringArray(JsonElement value) {
		if (!value.isJsonArray()) {
			return false;
		}
		for (JsonElement item : value.getAsJsonArray()) {
			if (!item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) {
				return false;
			}
		}
		return true;
	}

	private static void stringList(JsonObject object, String key, Set<String> valid, List<String> errors) {
		JsonElement value = object.get(key);
		if (value == null) {
			return;
		}
		if (!value.isJsonArray()) {
			errors.add(key + " must be a list, valid values: " + valid);
			return;
		}
		for (JsonElement item : value.getAsJsonArray()) {
			if (!item.isJsonPrimitive() || !valid.contains(item.getAsString())) {
				errors.add(key + " contains '" + item + "', valid values: " + valid);
			}
		}
	}

	private static boolean isString(JsonElement value, String expected) {
		return value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() && expected.equals(value.getAsString());
	}
}
