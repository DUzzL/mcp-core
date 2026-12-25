package io.github.duzzl.replaycore.brief;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.github.duzzl.replaycore.spatial.CameraFraming;

import java.util.ArrayList;
import java.util.List;

/**
 * A validated brief merged over its preset's defaults, with typed accessors. "auto" values are returned as
 * null and resolved by the planner from the analysis.
 */
public final class Brief {
	private final JsonObject json;

	public Brief(JsonObject json) {
		this.json = json;
	}

	public JsonObject json() {
		return json.deepCopy();
	}

	public String preset() {
		return json.get("preset").getAsString();
	}

	/** One entry of replays: a working copy ID (null = "auto", the open replay) and a time range (null = "auto"). */
	public record Clip(String replayId, double[] timeRange) {
	}

	/** The replays in video order. */
	public List<Clip> clips() {
		List<Clip> clips = new ArrayList<>();
		for (JsonElement element : json.getAsJsonArray("replays")) {
			JsonObject entry = element.getAsJsonObject();
			JsonElement id = entry.get("id");
			JsonElement range = entry.get("time_range");
			clips.add(new Clip(id == null || "auto".equals(id.getAsString()) ? null : id.getAsString(),
					range == null || !range.isJsonArray() ? null
							: new double[]{range.getAsJsonArray().get(0).getAsDouble(), range.getAsJsonArray().get(1).getAsDouble()}));
		}
		return clips;
	}

	/**
	 * The brief for one clip of a multi-replay brief: only that replay, the given share of the duration, and only
	 * the scene IDs meant for it ("r2/s3" applies to r2 only, a plain "s3" to every replay).
	 */
	public Brief forClip(int index, double durationSeconds) {
		JsonObject copy = json.deepCopy();
		JsonArray replays = new JsonArray();
		replays.add(json.getAsJsonArray("replays").get(index).deepCopy());
		copy.add("replays", replays);
		copy.addProperty("duration", durationSeconds);
		String replayId = clips().get(index).replayId();
		if (copy.has("focus") && copy.getAsJsonObject("focus").has("scene_ids")) {
			JsonArray ids = new JsonArray();
			for (String id : focusSceneIds()) {
				int slash = id.indexOf('/');
				if (slash < 0) {
					ids.add(id);
				} else if (id.substring(0, slash).equals(replayId)) {
					ids.add(id.substring(slash + 1));
				}
			}
			copy.getAsJsonObject("focus").add("scene_ids", ids);
		}
		return new Brief(copy);
	}

	/** Working copy ID of the first replay, or null for "auto" (the open replay). */
	public String replayId() {
		JsonObject first = json.getAsJsonArray("replays").get(0).getAsJsonObject();
		JsonElement id = first.get("id");
		return id == null || "auto".equals(id.getAsString()) ? null : id.getAsString();
	}

	/** [start, end] in seconds, or null for "auto". */
	public double[] timeRange() {
		JsonObject first = json.getAsJsonArray("replays").get(0).getAsJsonObject();
		JsonElement range = first.get("time_range");
		if (range == null || !range.isJsonArray()) {
			return null;
		}
		JsonArray array = range.getAsJsonArray();
		return new double[]{array.get(0).getAsDouble(), array.get(1).getAsDouble()};
	}

	public double duration() {
		return json.get("duration").getAsDouble();
	}

	/** Replay seconds per video second, or null for "auto". */
	public Double timeSpeed() {
		JsonElement speed = json.get("time_speed");
		return speed == null || !speed.getAsJsonPrimitive().isNumber() ? null : speed.getAsDouble();
	}

	public String cameraStyle() {
		return string("camera_style", "mixed");
	}

	public String pacing() {
		return string("pacing", "steady");
	}

	public JsonObject focus() {
		return json.has("focus") ? json.getAsJsonObject("focus") : new JsonObject();
	}

	public String focusMode() {
		JsonElement mode = focus().get("mode");
		return mode == null ? "top_scenes" : mode.getAsString();
	}

	public double minScore() {
		JsonElement value = focus().get("min_score");
		return value == null ? 0 : value.getAsDouble();
	}

	public int maxScenes() {
		JsonElement value = focus().get("max_scenes");
		return value == null ? 8 : value.getAsInt();
	}

	public List<String> focusTypes() {
		return strings(focus().get("types"));
	}

	/** Player names, empty for "auto" (all). */
	public List<String> focusActors() {
		JsonElement actors = focus().get("actors");
		return actors == null || !actors.isJsonArray() ? List.of() : strings(actors);
	}

	public List<String> focusSceneIds() {
		return strings(focus().get("scene_ids"));
	}

	public Double orbitRadius() {
		return cameraNumber("orbit_radius");
	}

	public Double orbitDegrees() {
		return cameraNumber("orbit_degrees");
	}

	public Double heightOffset() {
		return cameraNumber("height_offset");
	}

	public double shotLengthMin() {
		return json.has("shot_length") ? json.getAsJsonObject("shot_length").get("min").getAsDouble() : 3;
	}

	public double shotLengthMax() {
		return json.has("shot_length") ? json.getAsJsonObject("shot_length").get("max").getAsDouble() : 8;
	}

	public List<String> allowedShots() {
		List<String> shots = new ArrayList<>(strings(json.get("allowed_shots")));
		shots.remove("cut");
		return shots;
	}

	public String openWith() {
		JsonElement value = json.get("open_with");
		return value == null || value.isJsonNull() ? null : value.getAsString();
	}

	public List<String> slowMotionOn() {
		return json.has("slow_motion") ? strings(json.getAsJsonObject("slow_motion").get("on")) : List.of();
	}

	public double slowMotionFactor() {
		return json.has("slow_motion") ? json.getAsJsonObject("slow_motion").get("factor").getAsDouble() : 1;
	}

	public double[] slowMotionWindow() {
		if (!json.has("slow_motion")) {
			return new double[]{0, 0};
		}
		JsonArray window = json.getAsJsonObject("slow_motion").getAsJsonArray("window");
		return new double[]{window.get(0).getAsDouble(), window.get(1).getAsDouble()};
	}

	public List<String> hide() {
		return strings(json.get("hide"));
	}

	public Long fixedDaytime() {
		JsonElement value = json.get("fixed_daytime");
		return value == null || value.isJsonNull() ? null : value.getAsLong();
	}

	public String renderPreset() {
		return string("render_preset", "default");
	}

	/** Output width in pixels, or null to keep the replay mod's setting. */
	public Integer width() {
		return integer("width");
	}

	public Integer height() {
		return integer("height");
	}

	/** Output aspect ratio(s) this brief renders (defaults to 16:9 when width/height are unset). */
	public List<CameraFraming.Aspect> aspects() {
		return CameraFraming.aspectsForSize(width(), height());
	}

	public Integer fps() {
		return integer("fps");
	}

	public Integer bitrateKbps() {
		return integer("bitrate_kbps");
	}

	/** Vertical field of view in degrees, or null to keep the game's setting. */
	public Integer fov() {
		return integer("fov");
	}

	/** An optional integer field of the mod's {@link OutputFields}, null if left out. */
	public Integer integer(String key) {
		JsonElement value = json.get(key);
		return value == null || value.isJsonNull() ? null : Integer.valueOf(value.getAsInt());
	}

	/** An optional boolean field of the mod's {@link OutputFields}, null if left out. */
	public Boolean bool(String key) {
		JsonElement value = json.get(key);
		return value == null || value.isJsonNull() ? null : Boolean.valueOf(value.getAsBoolean());
	}

	/** Output name or null for "auto". */
	public String outputPath() {
		String value = string("output_path", "auto");
		return "auto".equals(value) ? null : value;
	}

	private Double cameraNumber(String key) {
		if (!json.has("camera")) {
			return null;
		}
		JsonElement value = json.getAsJsonObject("camera").get(key);
		return value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber() ? null : value.getAsDouble();
	}

	/** An optional text field of the mod's {@link OutputFields}, {@code fallback} if left out. */
	public String string(String key, String fallback) {
		JsonElement value = json.get(key);
		return value == null || value.isJsonNull() ? fallback : value.getAsString();
	}

	private static List<String> strings(JsonElement value) {
		List<String> list = new ArrayList<>();
		if (value != null && value.isJsonArray()) {
			value.getAsJsonArray().forEach(e -> list.add(e.getAsString()));
		}
		return list;
	}
}
