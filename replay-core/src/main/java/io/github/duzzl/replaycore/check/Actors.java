package io.github.duzzl.replaycore.check;

import io.github.duzzl.mcpcore.tools.ToolException;
import io.github.duzzl.replaycore.analysis.AnalysisPaths;
import io.github.duzzl.replaycore.analysis.ReplayAnalysis;
import io.github.duzzl.replaycore.shots.ShotMath;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Players and moving entities of an analysis as actors of follow, over_shoulder and track shots. */
public final class Actors {
	private Actors() {
	}

	/** {@link #resolve(ReplayAnalysis, String, Long, Long)} without a time range to tell entities apart. */
	public static String resolve(ReplayAnalysis analysis, String actor) throws ToolException {
		return resolve(analysis, actor, null, null);
	}

	/**
	 * The actor a tool argument means: a player by name or UUID, else a tracked moving entity by actor_id, UUID, "#id",
	 * number or custom name.
	 *
	 * @param fromMs replay time range that decides between entities which share an ID or a name; null = open
	 * @return the player's UUID or the entity's actor_id, as {@link #paths} knows it
	 */
	public static String resolve(ReplayAnalysis analysis, String actor, Long fromMs, Long toMs) throws ToolException {
		for (ReplayAnalysis.Player player : analysis.players) {
			if (player.uuid.equals(actor) || actor.equals(player.name)) {
				return player.uuid;
			}
		}
		List<ReplayAnalysis.Player> ciPlayers = analysis.players.stream()
				.filter(p -> p.name != null && p.name.equalsIgnoreCase(actor)).toList();
		if (ciPlayers.size() == 1) {
			return ciPlayers.getFirst().uuid;
		}
		for (ReplayAnalysis.EntityTrack track : analysis.entityPaths) {
			if (actor.equals(track.actorId) || actor.equals(track.uuid)) {
				return track.actorId;
			}
		}
		List<ReplayAnalysis.EntityTrack> byId = analysis.entityPaths.stream()
				.filter(t -> actor.equals("#" + t.entityId) || actor.equals(Integer.toString(t.entityId))).toList();
		if (!byId.isEmpty()) {
			return disambiguateEntityTracks("actor '" + actor + "'", byId, fromMs, toMs);
		}
		List<ReplayAnalysis.EntityTrack> byName = analysis.entityPaths.stream()
				.filter(t -> t.name != null && t.name.equalsIgnoreCase(actor)).toList();
		if (!byName.isEmpty()) {
			return disambiguateEntityTracks("actor '" + actor + "'", byName, fromMs, toMs);
		}
		throw new ToolException("Unknown actor '" + actor
				+ "'. Use a player name or UUID, or the actor_id or UUID of an entity that moved (see get_overview and get_entities_at).");
	}

	/** {@link #resolveEntityId(ReplayAnalysis, int, Long, Long)} without a time range. */
	public static String resolveEntityId(ReplayAnalysis analysis, int entityId) throws ToolException {
		return resolveEntityId(analysis, entityId, null, null);
	}

	/** The actor_id of the tracked moving entity with this numeric ID; IDs can be reused, so a time range may be needed. */
	public static String resolveEntityId(ReplayAnalysis analysis, int entityId, Long fromMs, Long toMs) throws ToolException {
		List<ReplayAnalysis.EntityTrack> matches = analysis.entityPaths.stream()
				.filter(t -> t.entityId == entityId).toList();
		if (matches.isEmpty()) {
			throw new ToolException("No tracked moving entity with entity_id " + entityId
					+ ". Use get_entities_at to list the entities; only those that moved are tracked.");
		}
		return disambiguateEntityTracks("entity_id " + entityId, matches, fromMs, toMs);
	}

	private static String disambiguateEntityTracks(String label, List<ReplayAnalysis.EntityTrack> matches,
												   Long fromMs, Long toMs) throws ToolException {
		if (matches.size() == 1) {
			return matches.getFirst().actorId;
		}
		List<ReplayAnalysis.EntityTrack> reported = matches;
		if (fromMs != null || toMs != null) {
			long minMs = fromMs != null ? fromMs : Long.MIN_VALUE;
			long maxMs = toMs != null ? toMs : Long.MAX_VALUE;
			List<ReplayAnalysis.EntityTrack> overlapping = matches.stream()
					.filter(t -> overlapsTimeRange(t, minMs, maxMs)).toList();
			if (overlapping.size() == 1) {
				return overlapping.getFirst().actorId;
			}
			if (!overlapping.isEmpty()) {
				reported = overlapping;
			}
		}
		String candidates = reported.stream()
				.map(t -> String.format(Locale.ROOT, "%s (%.1f-%.1fs)", t.actorId, t.firstSeenMs / 1000.0, t.lastSeenMs / 1000.0))
				.collect(java.util.stream.Collectors.joining(", "));
		throw new ToolException("Ambiguous " + label + " matches multiple tracked entities: " + candidates
				+ ". Pass the exact actor_id instead.");
	}

	private static boolean overlapsTimeRange(ReplayAnalysis.EntityTrack track, long fromMs, long toMs) {
		if (track.presence != null && !track.presence.isEmpty()) {
			for (int[] interval : track.presence) {
				if (interval[1] >= fromMs && interval[0] <= toMs) {
					return true;
				}
			}
			return false;
		}
		return track.lastSeenMs >= fromMs && track.firstSeenMs <= toMs;
	}

	/**
	 * Player and tracked moving non-player entity positions from the analysis, interpolated within active presence
	 * intervals only (never linearly interpolated across despawn gaps).
	 */
	public static ShotMath.ActorPaths paths(ReplayAnalysis analysis) {
		Map<String, ReplayAnalysis.Player> playersByUuid = new HashMap<>();
		Map<String, ReplayAnalysis.EntityTrack> entitiesByKey = new HashMap<>();
		if (analysis != null) {
			for (ReplayAnalysis.Player p : analysis.players) {
				if (p.uuid != null) {
					playersByUuid.put(p.uuid, p);
				}
			}
			for (ReplayAnalysis.EntityTrack t : analysis.entityPaths) {
				if (t.actorId != null) {
					entitiesByKey.put(t.actorId, t);
				}
				if (t.uuid != null && !t.uuid.isEmpty()) {
					entitiesByKey.putIfAbsent(t.uuid, t);
				}
			}
		}
		return new ShotMath.ActorPaths() {
			@Override
			public double[] at(String actor, long replayMs) {
				if (analysis == null || actor == null) {
					return null;
				}
				List<double[]> playerPath = analysis.playerPaths.get(actor);
				if (playerPath != null) {
					ReplayAnalysis.Player player = playersByUuid.get(actor);
					return AnalysisPaths.interpolate(playerPath, player == null ? null : player.presence, replayMs);
				}
				ReplayAnalysis.EntityTrack track = entitiesByKey.get(actor);
				if (track != null) {
					return AnalysisPaths.interpolate(track.samples, track.presence, replayMs);
				}
				return null;
			}

			@Override
			public String gapAt(String actor, long replayMs) {
				if (analysis == null || actor == null) {
					return null;
				}
				ReplayAnalysis.Player player = playersByUuid.get(actor);
				if (player != null) {
					return AnalysisPaths.describeGap(player.presence, replayMs);
				}
				ReplayAnalysis.EntityTrack track = entitiesByKey.get(actor);
				if (track != null) {
					return AnalysisPaths.describeGap(track.presence, replayMs);
				}
				return null;
			}

			@Override
			public Double heading(String actor, long replayMs) {
				// Try centered windows first, then one-sided windows near spawn/despawn boundaries.
				long[][] windows = {
						{-1000, 1000}, {-500, 500}, {-250, 250}, {0, 500}, {-500, 0}, {0, 250}, {-250, 0}
				};
				for (long[] w : windows) {
					double[] a = at(actor, replayMs + w[0]);
					double[] b = at(actor, replayMs + w[1]);
					if (a == null || b == null) {
						continue;
					}
					double dx = b[0] - a[0];
					double dz = b[2] - a[2];
					double minMove = Math.max(0.2, 0.5 * (w[1] - w[0]) / 2000.0);
					if (Math.hypot(dx, dz) >= minMove) {
						return Math.toDegrees(Math.atan2(-dx, dz));
					}
					// Centered full window was valid and entity barely moved: treat as still.
					if (w[0] == -1000 && w[1] == 1000) {
						return null;
					}
				}
				return null;
			}

			@Override
			public double eyeHeight(String actor) {
				if (analysis == null || actor == null || analysis.playerPaths.containsKey(actor)) {
					return ShotMath.EYE_HEIGHT;
				}
				ReplayAnalysis.EntityTrack track = entitiesByKey.get(actor);
				if (track == null) {
					return ShotMath.EYE_HEIGHT;
				}
				if (!track.living) {
					return 0.5;
				}
				String type = track.type == null ? "" : track.type.toLowerCase(Locale.ROOT);
				if (type.contains("slime") || type.contains("magma_cube") || type.contains("silverfish")
						|| type.contains("endermite") || type.contains("chicken") || type.contains("rabbit")
						|| type.contains("cat") || type.contains("wolf") || type.contains("frog")
						|| type.contains("bee") || type.contains("bat")) {
					return 0.5;
				}
				return 1.2;
			}
		};
	}
}
