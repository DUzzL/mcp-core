package io.github.duzzl.replaycore.shots;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Compiles a plan into generic video-time timelines: time keyframes (video ms to replay ms), camera keyframes
 * and cut positions. A cut is marked by a 1 ms boundary between adjacent shots in video time so shots remain
 * distinct during previews and checks. A plan whose shots jump backwards in replay time, change look or show
 * several replays is split into {@link Segment}s; backend-specific compilers (such as {@code TimelineCompiler})
 * may split further according to export rules.
 */
public final class PlanCompiler {
	/** Replay time may differ by this much at a smooth transition. */
	static final long SMOOTH_TOLERANCE_MS = 100;

	public record TimeKey(long videoMs, long replayMs) {
	}

	/** @param shotStarts shot ID to its video start time */
	public record Compiled(List<TimeKey> timeKeys, List<CameraKey> cameraKeys, List<Long> cutTimes, long totalMs,
						   Map<String, Long> shotStarts) {
	}

	public static final class PlanException extends Exception {
		public PlanException(String message) {
			super(message);
		}
	}

	private PlanCompiler() {
	}

	/**
	 * A contiguous part of the plan in video time: all of its shots show the same replay, replay time never goes
	 * backwards inside it and they share the same look (hidden players, field of view).
	 *
	 * @param compiled the segment's own timeline, starting at video time 0
	 */
	public record Segment(int index, List<Shot> shots, Compiled compiled) {
		public Shot first() {
			return shots.getFirst();
		}

		/** The replay of the segment's shots (null for shots of plans that name none). */
		public String replayId() {
			return first().replayId;
		}
	}

	/**
	 * The whole plan as one timeline, for previews, collision checks and video times. Replay time may jump back
	 * at a cut; such a plan renders as several {@link #segments}.
	 */
	public static Compiled compile(Plan plan) throws PlanException {
		if (plan.shots.isEmpty()) {
			throw new PlanException("The plan has no shots. Add shots with add_shot.");
		}
		return compile(plan.shots, true);
	}

	/**
	 * Splits the plan into the parts that render separately: at every cut to another replay, where replay time goes
	 * backwards or the look changes, and at every cut if {@code everyCut} (one output file per shot).
	 */
	public static List<Segment> segments(Plan plan, boolean everyCut) throws PlanException {
		// Validates the plan as a whole first (smooth transitions, camera paths).
		compile(plan);
		List<Segment> segments = new ArrayList<>();
		List<Shot> current = new ArrayList<>();
		Shot previous = null;
		for (Shot shot : plan.shots) {
			boolean smooth = previous != null && "smooth".equals(shot.transition);
			if (previous != null && !smooth
					&& (everyCut || !sameReplay(previous, shot) || shot.replayStartMs < previous.replayEndMs || !sameLook(previous, shot))) {
				segments.add(new Segment(segments.size(), current, compile(current, false)));
				current = new ArrayList<>();
			}
			current.add(shot);
			previous = shot;
		}
		segments.add(new Segment(segments.size(), current, compile(current, false)));
		return segments;
	}

	private static boolean sameReplay(Shot a, Shot b) {
		return java.util.Objects.equals(a.replayId, b.replayId);
	}

	private static boolean sameLook(Shot a, Shot b) {
		return java.util.Objects.equals(a.hidePlayers, b.hidePlayers) && java.util.Objects.equals(a.fov, b.fov);
	}

	private static Compiled compile(List<Shot> shots, boolean allowBackwardCuts) throws PlanException {
		List<TimeKey> timeKeys = new ArrayList<>();
		List<CameraKey> cameraKeys = new ArrayList<>();
		List<Long> cuts = new ArrayList<>();
		Map<String, Long> starts = new LinkedHashMap<>();
		long video = 0;
		Shot previous = null;
		for (Shot shot : shots) {
			if (shot.keys == null || shot.keys.size() < 2) {
				throw new PlanException("Shot " + shot.id + " has no camera path. Update it with update_shot.");
			}
			long start;
			boolean smooth = previous != null && "smooth".equals(shot.transition);
			if (previous != null && !smooth && !allowBackwardCuts && sameReplay(previous, shot) && shot.replayStartMs < previous.replayEndMs) {
				throw new PlanException("Shot " + shot.id + " starts at replay time " + shot.replayStartMs / 1000.0 + " s, before the "
						+ "previous shot " + previous.id + " ends (" + previous.replayEndMs / 1000.0 + " s).");
			}
			if (previous == null) {
				start = 0;
			} else if (smooth) {
				if (!sameReplay(previous, shot)) {
					throw new PlanException("Shot " + shot.id + " has a smooth transition but shows another replay (" + shot.replayId
							+ ") than " + previous.id + " (" + previous.replayId + "). Use transition 'cut' between replays.");
				}
				if (Math.abs(shot.replayStartMs - previous.replayEndMs) > SMOOTH_TOLERANCE_MS) {
					throw new PlanException("Shot " + shot.id + " has a smooth transition but its replay time does not continue from "
							+ previous.id + " (" + previous.replayEndMs / 1000.0 + " s vs " + shot.replayStartMs / 1000.0
							+ " s). Use transition 'cut' or start it where the previous shot ends.");
				}
				if (!sameLook(previous, shot)) {
					throw new PlanException("Shot " + shot.id + " has a smooth transition but another hide_players or fov than "
							+ previous.id + ". These can only change at a cut.");
				}
				start = video;
				// The previous shot's last camera key is replaced by this shot's first one.
				cameraKeys.removeLast();
			} else {
				cuts.add(video);
				start = video + 1;
			}
			starts.put(shot.id, start);
			if (!smooth) {
				timeKeys.add(new TimeKey(start, shot.replayStartMs));
			}
			timeKeys.add(new TimeKey(start + shot.durationMs, shot.replayEndMs));
			for (CameraKey key : shot.keys) {
				cameraKeys.add(key.withTime(start + key.timeMs()));
			}
			video = start + shot.durationMs;
			previous = shot;
		}
		cameraKeys = PathTools.unwrapYaw(cameraKeys);
		checkDistinct(cameraKeys);
		return new Compiled(timeKeys, cameraKeys, cuts, video, starts);
	}

	private static void checkDistinct(List<CameraKey> keys) throws PlanException {
		for (int i = 1; i < keys.size(); i++) {
			if (keys.get(i).timeMs() <= keys.get(i - 1).timeMs()) {
				throw new PlanException("Two camera keyframes at video time " + keys.get(i).timeMs() / 1000.0
						+ " s; shots must be at least a few milliseconds long.");
			}
		}
	}
}
