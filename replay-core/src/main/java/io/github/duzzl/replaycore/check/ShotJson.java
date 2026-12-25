package io.github.duzzl.replaycore.check;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.duzzl.replaycore.brief.Brief;
import io.github.duzzl.replaycore.shots.CameraKey;
import io.github.duzzl.replaycore.shots.Shot;
import io.github.duzzl.replaycore.spatial.CameraCandidates;
import io.github.duzzl.replaycore.spatial.CameraFraming;

import java.util.List;
import java.util.Map;

/** Planned shots as JSON for the model. */
public final class ShotJson {
	private ShotJson() {
	}

	/**
	 * One shot as add_shot and get_plan return it.
	 *
	 * @param videoStarts shot ID to its video start in ms; shots without an entry get no video_start_seconds
	 * @param brief       its field of view and frame size are used for {@code framing}; null = defaults
	 */
	public static JsonObject of(Shot shot, Map<String, Long> videoStarts, Brief brief) {
		JsonObject json = new JsonObject();
		json.addProperty("shot_id", shot.id);
		if (shot.replayId != null) {
			json.addProperty("replay_id", shot.replayId);
		}
		json.addProperty("revision", shot.revision);
		json.addProperty("type", shot.type);
		json.addProperty("transition", shot.transition);
		if (videoStarts != null && videoStarts.containsKey(shot.id)) {
			json.addProperty("video_start_seconds", videoStarts.get(shot.id) / 1000.0);
		}
		json.addProperty("duration_seconds", shot.durationMs / 1000.0);
		json.addProperty("replay_start_seconds", shot.replayStartMs / 1000.0);
		json.addProperty("replay_end_seconds", shot.replayEndMs / 1000.0);
		json.addProperty("speed", Math.round(shot.speed() * 1000) / 1000.0);
		if (shot.sceneId != null) {
			json.addProperty("scene_id", shot.sceneId);
		}
		if (shot.actor != null) {
			json.addProperty("actor_id", shot.actor);
		}
		if (shot.hidePlayers != null) {
			json.addProperty("hide_players", shot.hidePlayers);
		}
		if (shot.fov != null) {
			json.addProperty("fov", shot.fov);
		}
		if (shot.keys != null && !shot.keys.isEmpty()) {
			json.add("first_camera", pose(shot.keys.getFirst()));
			json.add("last_camera", pose(shot.keys.getLast()));
		}
		// Empty lists are left out: no entry means nothing was found.
		if (shot.problems != null && !shot.problems.isEmpty()) {
			JsonArray problems = new JsonArray();
			shot.problems.forEach(problems::add);
			json.add("problems", problems);
		}
		if (shot.warnings != null && !shot.warnings.isEmpty()) {
			JsonArray warnings = new JsonArray();
			shot.warnings.forEach(warnings::add);
			json.add("warnings", warnings);
		}
		double framingFov = brief != null && brief.fov() != null ? brief.fov() : CameraCandidates.DEFAULT_FOV;
		List<CameraFraming.Aspect> framingAspects = brief != null
				? brief.aspects() : List.of(CameraFraming.SIXTEEN_BY_NINE);
		ShotChecks.ShotFraming framing = ShotChecks.evaluateFraming(shot, framingFov, framingAspects);
		if (framing != null) {
			json.add("framing", ShotChecks.framingJson(framing, shot.keys != null && shot.keys.size() > 1));
		}
		return json;
	}

	/** Camera position and direction, rounded for the model. */
	public static JsonObject pose(CameraKey key) {
		JsonObject json = new JsonObject();
		json.addProperty("x", Math.round(key.x() * 100) / 100.0);
		json.addProperty("y", Math.round(key.y() * 100) / 100.0);
		json.addProperty("z", Math.round(key.z() * 100) / 100.0);
		json.addProperty("yaw", Math.round(key.yaw() * 10) / 10.0);
		json.addProperty("pitch", Math.round(key.pitch() * 10) / 10.0);
		return json;
	}
}
