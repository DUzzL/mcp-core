package io.github.duzzl.replaycore.analysis;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Set;
import java.util.TreeSet;

/**
 * Derives scenes from a {@link ReplayAnalysis}: combat, building, machinery, social, travel and exploration.
 * Pure and deterministic; scores use the configured weights and are normalized to 0..1 per replay.
 */
public final class SceneBuilder {
	static final int COMBAT_GAP_MS = 10_000;
	static final int SOCIAL_GAP_MS = 30_000;
	static final int MIN_BUILD_CHANGES = 16;
	static final double MIN_PLAYER_RATIO = 0.5;
	static final int MOVE_WINDOW_MS = 10_000;
	static final double TRAVEL_SPEED = 4.0;
	static final double EXPLORE_SPEED = 1.0;
	static final int MIN_MOVE_SCENE_MS = 15_000;
	/** Blocks per second nothing reaches by moving (elytra dives and boats on blue ice stay below 80). */
	static final double MAX_MOVE_SPEED = 100;
	static final int MAX_SCENE_ACTORS = 500;
	static final int MAX_SCENES = 2_000;

	public record Scene(String id, String type, int startMs, int endMs, List<String> actors, double[] center, int[] bounds,
						double score, String summary, Map<String, Integer> counts, String dimension, int totalActors) {
		public Scene(String id, String type, int startMs, int endMs, List<String> actors, double[] center, int[] bounds,
					 double score, String summary, Map<String, Integer> counts, String dimension) {
			this(id, type, startMs, endMs, actors, center, bounds, score, summary, counts, dimension, actors.size());
		}
	}

	private final Map<String, Double> eventWeights;
	private final Map<String, Double> sceneTypeWeights;

	public SceneBuilder(Map<String, Double> eventWeights, Map<String, Double> sceneTypeWeights) {
		this.eventWeights = eventWeights;
		this.sceneTypeWeights = sceneTypeWeights;
	}

	/** Scenes in chronological order with ids s1, s2, ... */
	public List<Scene> build(ReplayAnalysis analysis) {
		Map<String, String> playerNames = playerNames(analysis);
		List<Draft> drafts = new ArrayList<>();
		drafts.addAll(groupEvents(analysis, Set.of("damage", "death", "kill", "explosion", "death_message"),
				COMBAT_GAP_MS, "combat", playerNames));
		drafts.addAll(groupEvents(analysis, Set.of("chat", "join", "leave", "advancement"),
				SOCIAL_GAP_MS, "social", playerNames));
		for (ReplayAnalysis.BlockCluster cluster : analysis.blockClusters) {
			if (cluster.changes() >= MIN_BUILD_CHANGES) {
				drafts.add(fromCluster(cluster, playerNames));
			}
		}
		drafts.addAll(movement(analysis));

		double max = drafts.stream().mapToDouble(d -> d.rawScore).max().orElse(1);
		if (drafts.size() > MAX_SCENES) {
			drafts.sort(Comparator.comparingDouble((Draft d) -> d.rawScore).reversed()
					.thenComparingInt(d -> d.startMs).thenComparing(d -> d.type));
			drafts = new ArrayList<>(drafts.subList(0, MAX_SCENES));
		}
		drafts.sort(Comparator.comparingInt((Draft d) -> d.startMs).thenComparing(d -> d.type));
		List<Scene> scenes = new ArrayList<>(drafts.size());
		int index = 1;
		for (Draft draft : drafts) {
			double score = max <= 0 ? 0 : Math.round(draft.rawScore / max * 100) / 100.0;
			scenes.add(new Scene("s" + index++, draft.type, draft.startMs, draft.endMs, List.copyOf(draft.actors),
					draft.center, draft.bounds, score, summary(draft, playerNames), draft.counts, draft.dimension,
					draft.totalActors));
		}
		return scenes;
	}

	private static final class Draft {
		String type;
		int startMs;
		int endMs;
		final Set<String> actors = new LinkedHashSet<>();
		int totalActors;
		double[] center;
		int[] bounds;
		double rawScore;
		final Map<String, Integer> counts = new LinkedHashMap<>();
		String dimension;
		ReplayAnalysis.BlockCluster cluster;
		double distance;
	}

	/**
	 * Caps {@code draft.actors} at {@link #MAX_SCENE_ACTORS}, keeping known player UUIDs ahead of other
	 * non-synthetic identifiers and synthetic {@code entity#}/{@code name:} entries, while storing the exact
	 * deduplicated count in {@code draft.totalActors}.
	 */
	private static void populateActors(Draft draft, Iterable<String> candidates, Map<String, String> playerNames) {
		Set<String> seen = new HashSet<>();
		List<String> players = new ArrayList<>();
		List<String> otherNonSynthetic = new ArrayList<>();
		List<String> synthetic = new ArrayList<>();
		for (String actor : candidates) {
			if (actor == null || !seen.add(actor)) {
				continue;
			}
			if (playerNames.containsKey(actor)) {
				if (players.size() < MAX_SCENE_ACTORS) {
					players.add(actor);
				}
			} else if (actor.startsWith("name:") || actor.indexOf('#') > 0) {
				if (synthetic.size() < MAX_SCENE_ACTORS) {
					synthetic.add(actor);
				}
			} else if (otherNonSynthetic.size() < MAX_SCENE_ACTORS) {
				otherNonSynthetic.add(actor);
			}
		}
		draft.totalActors = seen.size();
		for (String actor : players) {
			if (draft.actors.size() >= MAX_SCENE_ACTORS) {
				return;
			}
			draft.actors.add(actor);
		}
		for (String actor : otherNonSynthetic) {
			if (draft.actors.size() >= MAX_SCENE_ACTORS) {
				return;
			}
			draft.actors.add(actor);
		}
		for (String actor : synthetic) {
			if (draft.actors.size() >= MAX_SCENE_ACTORS) {
				return;
			}
			draft.actors.add(actor);
		}
	}

	private List<Draft> groupEvents(ReplayAnalysis analysis, Set<String> types, int gapMs, String sceneType,
									Map<String, String> playerNames) {
		List<Draft> drafts = new ArrayList<>();
		Draft current = null;
		List<ReplayAnalysis.Event> members = new ArrayList<>();
		for (ReplayAnalysis.Event event : analysis.events) {
			if (!types.contains(event.type)) {
				continue;
			}
			if (current != null && event.timeMs - current.endMs > gapMs) {
				drafts.add(finishGroup(current, members, sceneType, playerNames));
				current = null;
				members = new ArrayList<>();
			}
			if (current == null) {
				current = new Draft();
				current.type = sceneType;
				current.startMs = event.timeMs;
			}
			current.endMs = event.timeMs;
			members.add(event);
		}
		if (current != null) {
			drafts.add(finishGroup(current, members, sceneType, playerNames));
		}
		// A single chat line is not a scene; one advancement or one combat event is.
		drafts.removeIf(d -> "social".equals(d.type) && d.counts.getOrDefault("chat", 0) + d.counts.getOrDefault("join", 0)
				+ d.counts.getOrDefault("leave", 0) < 2 && d.counts.getOrDefault("advancement", 0) == 0);
		return drafts;
	}

	private Draft finishGroup(Draft draft, List<ReplayAnalysis.Event> members, String sceneType,
							  Map<String, String> playerNames) {
		double sx = 0;
		double sy = 0;
		double sz = 0;
		int positioned = 0;
		int[] bounds = null;
		List<String> actorCandidates = new ArrayList<>(members.size());
		for (ReplayAnalysis.Event event : members) {
			draft.counts.merge(event.type, 1, Integer::sum);
			if (event.actor != null) {
				actorCandidates.add(event.actor);
			}
			if (event.target != null) {
				actorCandidates.add(event.target);
			}
			if (event.x != null) {
				sx += event.x;
				sy += event.y;
				sz += event.z;
				positioned++;
				int x = (int) Math.floor(event.x);
				int y = (int) Math.floor(event.y);
				int z = (int) Math.floor(event.z);
				bounds = bounds == null ? new int[]{x, y, z, x, y, z}
						: new int[]{Math.min(bounds[0], x), Math.min(bounds[1], y), Math.min(bounds[2], z),
						Math.max(bounds[3], x), Math.max(bounds[4], y), Math.max(bounds[5], z)};
			}
		}
		if (positioned > 0) {
			draft.center = new double[]{round(sx / positioned), round(sy / positioned), round(sz / positioned)};
			draft.bounds = bounds;
		}
		double raw = 0;
		for (Map.Entry<String, Integer> entry : draft.counts.entrySet()) {
			raw += eventWeight(entry.getKey()) * log2(1 + entry.getValue());
		}
		populateActors(draft, actorCandidates, playerNames);
		draft.rawScore = raw * sceneWeight(sceneType);
		return draft;
	}

	/** Weight of one doubling of block changes in a machinery scene, in block changes of a building scene. */
	static final double MACHINERY_SCALE = 4;

	private Draft fromCluster(ReplayAnalysis.BlockCluster cluster, Map<String, String> playerNames) {
		Draft draft = new Draft();
		draft.type = cluster.playerNearbyRatio >= MIN_PLAYER_RATIO ? "building" : "machinery";
		draft.startMs = cluster.startMs;
		draft.endMs = cluster.endMs;
		draft.cluster = cluster;
		draft.dimension = cluster.dimension;
		if ("building".equals(draft.type)) {
			populateActors(draft, cluster.nearbyPlayers, playerNames);
		}
		draft.center = new double[]{(cluster.minX + cluster.maxX + 1) / 2.0, (cluster.minY + cluster.maxY + 1) / 2.0,
				(cluster.minZ + cluster.maxZ + 1) / 2.0};
		draft.bounds = new int[]{cluster.minX, cluster.minY, cluster.minZ, cluster.maxX, cluster.maxY, cluster.maxZ};
		draft.counts.put("blocks_placed", cluster.placed);
		draft.counts.put("blocks_broken", cluster.broken);
		// Building grows with the work done. Changes without a player (sand falling, a farm, redstone) are counted with
		// a logarithm instead: a large natural cluster would otherwise outrank everything a player did.
		double amount = "building".equals(draft.type) ? cluster.changes() : MACHINERY_SCALE * log2(1 + cluster.changes());
		draft.rawScore = eventWeight("block_change") * amount * sceneWeight(draft.type);
		return draft;
	}

	/**
	 * Travel (fast) and exploration (slower, wide) phases per player from the sampled paths. A jump between two samples
	 * (see {@link #jumped}) is no movement: it ends the phase, and neither distance nor speed is measured across it.
	 */
	private List<Draft> movement(ReplayAnalysis analysis) {
		List<Draft> drafts = new ArrayList<>();
		Map<String, List<int[]>> presence = new HashMap<>();
		analysis.players.forEach(player -> presence.put(player.uuid, player.presence));
		NavigableSet<Integer> dimensionChanges = new TreeSet<>();
		for (ReplayAnalysis.Event event : analysis.events) {
			if ("dimension_change".equals(event.type)) {
				dimensionChanges.add(event.timeMs);
			}
		}
		for (Map.Entry<String, List<double[]>> entry : analysis.playerPaths.entrySet()) {
			List<double[]> path = entry.getValue();
			Draft current = null;
			int windowStart = 0;
			for (int i = 1; i < path.size(); i++) {
				if (jumped(path.get(i - 1), path.get(i), presence.get(entry.getKey()), dimensionChanges)) {
					if (current != null) {
						finishMovement(current, drafts);
						current = null;
					}
					windowStart = i;
					continue;
				}
				while (path.get(i)[0] - path.get(windowStart)[0] > MOVE_WINDOW_MS && windowStart < i - 1) {
					windowStart++;
				}
				double[] a = path.get(windowStart);
				double[] b = path.get(i);
				double seconds = Math.max(1, (b[0] - a[0]) / 1000.0);
				double distance = Math.hypot(b[1] - a[1], b[3] - a[3]);
				double speed = distance / seconds;
				String type = speed >= TRAVEL_SPEED ? "travel" : speed >= EXPLORE_SPEED ? "exploration" : null;
				if (current != null && (type == null || !type.equals(current.type))) {
					finishMovement(current, drafts);
					current = null;
				}
				if (type != null) {
					if (current == null) {
						current = new Draft();
						current.type = type;
						current.startMs = (int) path.get(i - 1)[0];
						current.actors.add(entry.getKey());
						current.totalActors = current.actors.size();
						current.bounds = new int[]{(int) b[1], (int) b[2], (int) b[3], (int) b[1], (int) b[2], (int) b[3]};
					}
					double[] prev = path.get(i - 1);
					current.distance += Math.hypot(b[1] - prev[1], b[3] - prev[3]);
					current.endMs = (int) b[0];
					current.bounds = new int[]{Math.min(current.bounds[0], (int) b[1]), Math.min(current.bounds[1], (int) b[2]),
							Math.min(current.bounds[2], (int) b[3]), Math.max(current.bounds[3], (int) b[1]),
							Math.max(current.bounds[4], (int) b[2]), Math.max(current.bounds[5], (int) b[3])};
				}
			}
			if (current != null) {
				finishMovement(current, drafts);
			}
		}
		for (ReplayAnalysis.Event event : analysis.events) {
			if ("dimension_change".equals(event.type)) {
				Draft draft = new Draft();
				draft.type = "travel";
				draft.startMs = Math.max(0, event.timeMs - 5000);
				draft.endMs = event.timeMs + 5000;
				draft.dimension = event.detail;
				draft.counts.put("dimension_change", 1);
				draft.rawScore = eventWeight("dimension_change") * sceneWeight("travel");
				drafts.add(draft);
			}
		}
		return drafts;
	}

	/**
	 * True if the player did not move from one path sample to the next: it left the recorded range in between, changed
	 * the dimension, or was teleported (a respawn, a portal or a command; faster than anything moves).
	 */
	private static boolean jumped(double[] from, double[] to, List<int[]> presence, NavigableSet<Integer> dimensionChanges) {
		if (!AnalysisPaths.samePresenceInterval(presence, from[0], to[0])) {
			return true;
		}
		Integer change = dimensionChanges.ceiling((int) from[0]);
		if (change != null && change <= to[0]) {
			return true;
		}
		double seconds = Math.max(1, (to[0] - from[0]) / 1000.0);
		return Math.hypot(to[1] - from[1], to[3] - from[3]) / seconds > MAX_MOVE_SPEED;
	}

	private void finishMovement(Draft draft, List<Draft> drafts) {
		if (draft.endMs - draft.startMs < MIN_MOVE_SCENE_MS) {
			return;
		}
		int[] b = draft.bounds;
		draft.center = new double[]{(b[0] + b[3]) / 2.0, (b[1] + b[4]) / 2.0, (b[2] + b[5]) / 2.0};
		draft.counts.put("distance_blocks", (int) Math.round(draft.distance));
		// Movement is worth less than events: one "event unit" per 100 blocks travelled.
		draft.rawScore = log2(1 + draft.distance / 100.0) * sceneWeight(draft.type);
		drafts.add(draft);
	}

	private String summary(Draft draft, Map<String, String> playerNames) {
		String who = describeActors(draft.actors, draft.totalActors, playerNames);
		String where = draft.center == null ? "" : String.format(Locale.ROOT, " around (%d, %d, %d)",
				Math.round(draft.center[0]), Math.round(draft.center[1]), Math.round(draft.center[2]));
		String duration = durationText(draft.endMs - draft.startMs);
		return switch (draft.type) {
			case "building" -> who + " placed " + draft.cluster.placed + " and broke " + draft.cluster.broken + " blocks"
					+ where + " over " + duration + topBlocks(draft.cluster);
			case "machinery" -> draft.cluster.changes() + " block changes without a player nearby (machines, redstone or "
					+ "natural changes)" + where + " over " + duration;
			case "combat" -> "Combat" + (who.isEmpty() ? "" : " involving " + who) + ": " + countsText(draft.counts) + where
					+ " over " + duration;
			case "social" -> "Social activity" + (who.isEmpty() ? "" : " by " + who) + ": " + countsText(draft.counts)
					+ " over " + duration;
			case "travel" -> draft.counts.containsKey("dimension_change")
					? "Dimension change to \"" + draft.dimension + "\""
					: who + " travelled about " + draft.counts.get("distance_blocks") + " blocks over " + duration + where;
			case "exploration" -> who + " explored about " + draft.counts.get("distance_blocks") + " blocks over " + duration + where;
			default -> draft.type;
		};
	}

	/** Player names are quoted: they come from the replay and are untrusted. */
	static String describeActors(Set<String> actors, ReplayAnalysis analysis) {
		return describeActors(actors, playerNames(analysis));
	}

	static String describeActors(Set<String> actors, Map<String, String> playerNames) {
		return describeActors(actors, actors.size(), playerNames);
	}

	static String describeActors(Set<String> actors, int totalActors, Map<String, String> playerNames) {
		List<String> names = new ArrayList<>();
		int others = Math.max(0, totalActors - actors.size());
		for (String actor : actors) {
			String name = displayName(actor, playerNames);
			if (name.startsWith("\"")) {
				if (names.size() < 3) {
					names.add(name);
				} else {
					others++;
				}
			} else {
				others++;
			}
		}
		String text = String.join(", ", names);
		if (others > 0) {
			text += (text.isEmpty() ? "" : " and ") + others + (others == 1 ? " other entity" : " other entities");
		}
		return text.isEmpty() ? "Someone" : text;
	}

	/** Map from player UUID to quoted display name (first entry wins on duplicate UUIDs). */
	public static Map<String, String> playerNames(ReplayAnalysis analysis) {
		Map<String, String> names = new HashMap<>(analysis.players.size() * 2 + 1);
		for (ReplayAnalysis.Player player : analysis.players) {
			names.putIfAbsent(player.uuid, player.name == null ? "\"" + player.uuid + "\"" : "\"" + player.name + "\"");
		}
		return names;
	}

	/** Quoted player name, or the entity type for non-players, using a prebuilt {@link #playerNames} map. */
	public static String displayName(String actor, Map<String, String> playerNames) {
		if (actor == null) {
			return "unknown";
		}
		if (actor.startsWith("name:")) {
			return "\"" + actor.substring(5) + "\"";
		}
		int hash = actor.indexOf('#');
		if (hash > 0) {
			return actor.substring(0, hash).replace("minecraft:", "");
		}
		String name = playerNames.get(actor);
		return name != null ? name : actor;
	}

	/** Quoted player name, or the entity type for non-players. */
	public static String displayName(String actor, ReplayAnalysis analysis) {
		if (actor == null) {
			return "unknown";
		}
		if (actor.startsWith("name:")) {
			return "\"" + actor.substring(5) + "\"";
		}
		int hash = actor.indexOf('#');
		if (hash > 0) {
			return actor.substring(0, hash).replace("minecraft:", "");
		}
		for (ReplayAnalysis.Player player : analysis.players) {
			if (player.uuid.equals(actor)) {
				return player.name == null ? "\"" + actor + "\"" : "\"" + player.name + "\"";
			}
		}
		return actor;
	}

	private static String topBlocks(ReplayAnalysis.BlockCluster cluster) {
		if (cluster.topBlocks.isEmpty()) {
			return "";
		}
		List<String> parts = new ArrayList<>();
		cluster.topBlocks.entrySet().stream().limit(3)
				.forEach(e -> parts.add(e.getKey().replace("minecraft:", "") + " x" + e.getValue()));
		return " (mostly " + String.join(", ", parts) + ")";
	}

	private static String countsText(Map<String, Integer> counts) {
		List<String> parts = new ArrayList<>();
		counts.forEach((type, count) -> parts.add(count + " " + type.replace('_', ' ') + (count == 1 ? "" : "s")));
		return String.join(", ", parts);
	}

	static String durationText(int ms) {
		int seconds = Math.max(1, Math.round(ms / 1000f));
		return seconds < 120 ? seconds + " s" : Math.round(seconds / 60f) + " min";
	}

	private double eventWeight(String type) {
		String key = switch (type) {
			case "join", "leave" -> "join_leave";
			case "death_message" -> "death";
			default -> type;
		};
		return eventWeights.getOrDefault(key, 0.1);
	}

	private double sceneWeight(String type) {
		return sceneTypeWeights.getOrDefault(type, 0.5);
	}

	private static double log2(double value) {
		return Math.log(value) / Math.log(2);
	}

	private static double round(double value) {
		return Math.round(value * 100) / 100.0;
	}
}
