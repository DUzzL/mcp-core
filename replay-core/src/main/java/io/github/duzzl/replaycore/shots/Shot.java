package io.github.duzzl.replaycore.shots;

import java.util.ArrayList;
import java.util.List;

/**
 * One planned shot as stored in the plan file. Inputs describe what the shot should show; {@link #keys} are
 * the camera keyframes computed from them (times relative to the shot start, in video milliseconds).
 * IDs are never reused and {@link #revision} increases on every change, so approvals can be invalidated.
 */
public final class Shot {
	public String id;
	public int revision;
	/** Working copy whose replay this shot shows (r1, r2, ...). Shots of several replays share one project plan. */
	public String replayId;
	/** establishing, follow, orbit, over_shoulder, dolly, path, static or track. */
	public String type;
	/** How the shot starts: "cut" (hard cut from the previous shot) or "smooth" (camera continues moving). */
	public String transition = "cut";
	public long replayStartMs;
	public long replayEndMs;
	public long durationMs;

	public double[] target;
	public int[] bounds;
	public String sceneId;
	/** Player UUID or tracked non-player entity actor_id/UUID for track/follow/over_shoulder. */
	public String actor;
	public double[] position;
	public double[] lookAt;
	public double[] from;
	public double[] to;
	public Double radius;
	public Double degrees;
	public Double startAngle;
	public Double height;
	public Double distance;
	public String side;
	/** path: points [x, y, z] the camera flies through, at constant speed along a smooth curve. */
	public List<double[]> waypoints;
	/** dolly/path without a look target: fixed pitch in degrees while looking along the travel direction. */
	public Double pitch;
	/** dolly/path: "none", "in", "out" or "in_out" (slow start and/or end); null = none. */
	public String ease;
	/** Overrides the brief's player hiding for this shot; null = as the brief or render says. */
	public Boolean hidePlayers;
	/** Vertical field of view in degrees for this shot; null = as the brief or render says, else the game setting. */
	public Integer fov;
	/** track/follow/over_shoulder: minimum pitch in degrees (-90 = straight up). Null = default (-60). */
	public Double minPitch;
	/** track/follow/over_shoulder: maximum pitch in degrees (+90 = straight down). Null = default (60). */
	public Double maxPitch;
	/** track/follow/over_shoulder: optional angular turn-rate cap in degrees per video second. */
	public Double maxTurnDegPerSec;
	/** track/follow/over_shoulder: time-based smoothing window in video seconds (null = default 0.4, 0 disables). */
	public Double lookSmoothingSeconds;
	/** track/follow/over_shoulder: optional look-ahead time in replay seconds along target motion (null = 0). */
	public Double leadSeconds;

	public List<CameraKey> keys = new ArrayList<>();
	public List<String> warnings = new ArrayList<>();
	/** Problems found by the collision check, as text with time ranges. */
	public List<String> problems = new ArrayList<>();

	/** Replay seconds per video second. */
	public double speed() {
		return durationMs <= 0 ? 0 : (double) (replayEndMs - replayStartMs) / durationMs;
	}
}
