package io.github.duzzl.replaycore.analysis;

import io.github.duzzl.replaycore.spatial.WorldLimits;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Turns decoded packet facts into a {@link ReplayAnalysis}. Pure Java: the decoder calls these methods in
 * stream order. Keeps memory bounded: block changes are clustered on the fly, events and samples are capped.
 */
public final class EventCollector {
	/** Max distance (blocks) between a player and a block change to count the player as probable author. */
	static final double REACH = 8.0;
	/** A death within this time after damage from an entity counts as a kill by that entity. */
	static final int KILL_WINDOW_MS = 10_000;
	static final int MAX_TOP_BLOCKS = 8;
	static final int MAX_SOUND_EVENTS = 50_000;
	/** Players kept per block cluster, most changes first. */
	static final int MAX_NEARBY_PLAYERS = 16;
	/**
	 * Clusters open at the same time, and block and player entries they hold together. Clusters stay open while changes
	 * keep coming, so a recording with all its changes at one moment would otherwise keep every cluster with its maps;
	 * at a cap the cluster that changed longest ago is closed early (it is kept like any other).
	 */
	static final int MAX_OPEN_CLUSTERS = 2_048;
	static final int MAX_OPEN_ENTRIES = 500_000;
	/** Cumulative distance (blocks) a non-player entity must move before its path is recorded. */
	public static final double ENTITY_MOVE_THRESHOLD = 1.0;
	/** Maximum sampling interval (ms) for moving non-player entities; finer intervals capture fast pucks/projectiles. */
	public static final int ENTITY_SAMPLE_INTERVAL_MS = 250;
	/** Maximum presence intervals kept per player or tracked entity. */
	static final int MAX_PRESENCE_INTERVALS = 4_096;

	/**
	 * Caps on what one analysis keeps, so a huge or crafted recording cannot exhaust the game's memory. Reaching
	 * one marks the analysis as truncated.
	 */
	public record Limits(int maxEvents, int maxClusters, int maxSamplesPerPlayer, int maxSamplesTotal, int maxPlayers,
						 int maxEntities, int maxDimensions, int maxTrackedEntities, int maxSamplesPerEntity,
						 int maxEntitySamplesTotal, int maxPresenceIntervalsTotal) {
		public static final Limits DEFAULT = new Limits(200_000, 20_000, 200_000, 2_000_000, 1_000, 100_000, 64,
				4_000, 10_000, 250_000, 200_000);

		public Limits(int maxEvents, int maxClusters, int maxSamplesPerPlayer, int maxSamplesTotal, int maxPlayers,
					  int maxEntities, int maxDimensions, int maxTrackedEntities, int maxSamplesPerEntity,
					  int maxEntitySamplesTotal) {
			this(maxEvents, maxClusters, maxSamplesPerPlayer, maxSamplesTotal, maxPlayers, maxEntities, maxDimensions,
					maxTrackedEntities, maxSamplesPerEntity, maxEntitySamplesTotal, DEFAULT.maxPresenceIntervalsTotal);
		}

		public Limits(int maxEvents, int maxClusters, int maxSamplesPerPlayer, int maxSamplesTotal, int maxPlayers,
					  int maxEntities, int maxDimensions) {
			this(maxEvents, maxClusters, maxSamplesPerPlayer, maxSamplesTotal, maxPlayers, maxEntities, maxDimensions,
					DEFAULT.maxTrackedEntities, DEFAULT.maxSamplesPerEntity, DEFAULT.maxEntitySamplesTotal,
					DEFAULT.maxPresenceIntervalsTotal);
		}

		public Limits(int maxEvents, int maxClusters, int maxSamplesPerPlayer) {
			this(maxEvents, maxClusters, maxSamplesPerPlayer, DEFAULT.maxSamplesTotal, DEFAULT.maxPlayers, DEFAULT.maxEntities,
					DEFAULT.maxDimensions, DEFAULT.maxTrackedEntities, DEFAULT.maxSamplesPerEntity,
					DEFAULT.maxEntitySamplesTotal, DEFAULT.maxPresenceIntervalsTotal);
		}
	}

	private static final class EntityState {
		final int id;
		final String uuid;
		final String type;
		final boolean player;
		final boolean living;
		final int spawnMs;
		final double spawnX;
		final double spawnY;
		final double spawnZ;
		double x;
		double y;
		double z;
		double movedBlocks;
		String customName;
		int[] activePresence;
		ReplayAnalysis.EntityTrack track;
		int lastSampleMs = Integer.MIN_VALUE;
		/** True until the first movement after the spawn; see {@link EventCollector#move}. */
		boolean spawnSample;
		int lastDamageMs = Integer.MIN_VALUE;
		int lastDamageCause = -1;
		int lastDeathMs = Integer.MIN_VALUE;

		EntityState(int id, String uuid, String type, boolean player, boolean living, int spawnMs, double x, double y, double z) {
			this.id = id;
			this.uuid = uuid;
			this.type = type;
			this.player = player;
			this.living = living;
			this.spawnMs = spawnMs;
			this.spawnX = x;
			this.spawnY = y;
			this.spawnZ = z;
			this.x = x;
			this.y = y;
			this.z = z;
		}

		String actorId() {
			return player ? uuid : (track != null ? track.actorId : type + "#" + id);
		}
	}

	private static final class OpenCluster {
		final ReplayAnalysis.BlockCluster cluster;
		final Map<String, Integer> blocks = new HashMap<>();
		final Map<String, Integer> nearby = new HashMap<>();
		int withPlayer;

		OpenCluster(ReplayAnalysis.BlockCluster cluster) {
			this.cluster = cluster;
		}
	}

	private final int sampleIntervalMs;
	private final int entitySampleIntervalMs;
	private final int clusterRadius;
	private final int clusterGapMs;
	private final Limits limits;
	private final ReplayAnalysis analysis = new ReplayAnalysis();
	private final Map<Integer, EntityState> entities = new HashMap<>();
	/** The player entities of {@link #entities}, so per-block and per-event lookups do not scan every entity. */
	private final Map<Integer, EntityState> playerEntities = new HashMap<>();
	private final Map<String, ReplayAnalysis.Player> players = new LinkedHashMap<>();
	private final Map<String, String> uuidByName = new HashMap<>();
	/** Non-player entity UUID to its track so despawn/respawn cycles share one track with presence intervals. */
	private final Map<String, ReplayAnalysis.EntityTrack> entityTracksByUuid = new HashMap<>();
	/** Used actor IDs for non-player tracks, to disambiguate reused integer entity IDs across dimensions. */
	private final Map<String, Integer> entityActorIdCounts = new HashMap<>();
	private long totalSamples;
	private long totalEntitySamples;
	private long totalPresenceIntervals;
	private final List<OpenCluster> openClusters = new ArrayList<>();
	/** Block and player entries of all open clusters. */
	private int openEntries;
	private String dimension = "minecraft:overworld";
	private boolean seenDimension;
	private int nextClusterId = 1;
	private int lastTimeMs;

	public EventCollector(double sampleSeconds, int clusterRadius, double clusterGapSeconds, Limits limits) {
		this.sampleIntervalMs = (int) Math.round(sampleSeconds * 1000);
		this.entitySampleIntervalMs = Math.max(50, Math.min(this.sampleIntervalMs, ENTITY_SAMPLE_INTERVAL_MS));
		this.clusterRadius = clusterRadius;
		this.clusterGapMs = (int) Math.round(clusterGapSeconds * 1000);
		this.limits = limits;
	}

	/** Sets the UUID of the player who recorded this replay (from create_local_player). */
	public void recordingPlayer(String uuid) {
		if (uuid != null && !uuid.isEmpty()) {
			analysis.recordingPlayerUuid = uuid;
		}
	}

	/** Sets a non-player entity's custom name (sanitized, untrusted). */
	public void entityCustomName(int id, String name) {
		EntityState state = entities.get(id);
		if (state == null || state.player) {
			return;
		}
		String clean = TextSanitizer.name(name);
		if (clean != null && !clean.isEmpty()) {
			state.customName = clean;
			if (state.track != null) {
				state.track.name = clean;
			}
		}
	}

	// ---- players and entities ----

	public void playerInfo(String uuid, String name) {
		String clean = TextSanitizer.name(name);
		ReplayAnalysis.Player player = player(uuid);
		if (player != null && clean != null && !clean.isEmpty()) {
			// One name per player: a renamed player drops the old entry, so the map stays within maxPlayers.
			if (player.name != null) {
				uuidByName.remove(player.name, uuid);
			}
			player.name = clean;
			uuidByName.put(clean, uuid);
		}
	}

	/** The player with this UUID, created on first sight; null once {@link Limits#maxPlayers()} are known. */
	private ReplayAnalysis.Player player(String uuid) {
		if (!players.containsKey(uuid) && players.size() >= limits.maxPlayers()) {
			analysis.truncated = true;
			return null;
		}
		return players.computeIfAbsent(uuid, u -> {
			ReplayAnalysis.Player p = new ReplayAnalysis.Player();
			p.uuid = u;
			p.firstSeenMs = lastTimeMs;
			p.lastSeenMs = lastTimeMs;
			return p;
		});
	}

	/** @param type entity type id, e.g. "minecraft:zombie" */
	public void spawn(int timeMs, int id, String uuid, String type, boolean isPlayer, boolean living, double x, double y, double z) {
		tick(timeMs);
		if (!WorldLimits.inWorld(x, y, z)) {
			return;
		}
		if (!entities.containsKey(id) && entities.size() >= limits.maxEntities()) {
			analysis.truncated = true;
			return;
		}
		ReplayAnalysis.Player player = isPlayer ? player(uuid) : null;
		if (isPlayer && player == null) {
			return;
		}
		if (isPlayer && !playerEntities.containsKey(id) && playerEntities.size() >= limits.maxPlayers()) {
			analysis.truncated = true;
			return;
		}
		EntityState previous = entities.get(id);
		if (previous != null) {
			closeActiveEntity(previous, timeMs, false);
		}
		EntityState state = new EntityState(id, uuid, type, isPlayer, living, timeMs, x, y, z);
		entities.put(id, state);
		playerEntities.remove(id);
		if (isPlayer) {
			playerEntities.put(id, state);
			player.lastSeenMs = Math.max(player.lastSeenMs, timeMs);
			state.activePresence = openPresence(player.presence, timeMs);
			sample(state, timeMs, true);
			state.spawnSample = true;
		} else if (uuid != null && !uuid.isEmpty()) {
			ReplayAnalysis.EntityTrack existing = entityTracksByUuid.get(uuid);
			if (existing != null) {
				state.track = existing;
				existing.lastSeenMs = Math.max(existing.lastSeenMs, timeMs);
				state.activePresence = openPresence(existing.presence, timeMs);
				sampleEntity(state, timeMs, true);
			}
		}
	}

	/** A first movement this soon after the spawn and this far away corrects the spawn position. */
	static final int STALE_SPAWN_MS = 1500;
	static final double STALE_SPAWN_BLOCKS = 32;

	public void move(int timeMs, int id, double x, double y, double z) {
		tick(timeMs);
		EntityState state = entities.get(id);
		if (state == null || !WorldLimits.inWorld(x, y, z)) {
			return;
		}
		extendPresence(state, timeMs);
		if (state.player) {
			boolean corrected = false;
			if (state.spawnSample) {
				state.spawnSample = false;
				List<double[]> path = analysis.playerPaths.get(state.uuid);
				double jump = Math.sqrt(Math.pow(x - state.x, 2) + Math.pow(y - state.y, 2) + Math.pow(z - state.z, 2));
				// Recordings spawn their own player where it was last known and correct that with the first position
				// packet. No player moves this fast; keeping the spawn sample would send follow cameras and maps there.
				if (path != null && !path.isEmpty() && path.getLast()[0] == state.lastSampleMs
						&& (long) timeMs - state.lastSampleMs <= STALE_SPAWN_MS && jump > STALE_SPAWN_BLOCKS) {
					double[] first = path.getLast();
					first[1] = round(x);
					first[2] = round(y);
					first[3] = round(z);
					corrected = true;
				}
			}
			boolean held = !corrected && (long) timeMs - state.lastSampleMs > 2L * sampleIntervalMs;
			if (held) {
				// Movement is only recorded when an entity moves. After a long pause, pin the old position just before
				// this move, so paths hold still during the pause instead of drifting toward the next sample.
				sample(state, timeMs - HOLD_BEFORE_MOVE_MS, true);
			}
			state.x = x;
			state.y = y;
			state.z = z;
			// After a pinned pause the first step is always kept, so the path starts moving at the right moment.
			sample(state, timeMs, held);
			return;
		}
		double stepDist = Math.sqrt(Math.pow(x - state.x, 2) + Math.pow(y - state.y, 2) + Math.pow(z - state.z, 2));
		state.movedBlocks += stepDist;
		if (state.track != null) {
			state.track.movedBlocks += stepDist;
			state.track.lastSeenMs = Math.max(state.track.lastSeenMs, timeMs);
			boolean held = stepDist >= 0.01 && (long) timeMs - state.lastSampleMs > 2L * entitySampleIntervalMs;
			if (held) {
				sampleEntity(state, timeMs - HOLD_BEFORE_MOVE_MS, true);
			}
			state.x = x;
			state.y = y;
			state.z = z;
			if (stepDist >= 0.01) {
				sampleEntity(state, timeMs, held);
			}
			return;
		}
		state.x = x;
		state.y = y;
		state.z = z;
		if (state.movedBlocks >= ENTITY_MOVE_THRESHOLD) {
			promoteEntityTrack(state, timeMs);
		}
	}

	/** How long before a move that follows a pause the held position is sampled (one tick). */
	static final int HOLD_BEFORE_MOVE_MS = 50;

	/** Current position of a tracked entity, or null. Used by the decoder to resolve relative movement. */
	public double[] position(int id) {
		EntityState state = entities.get(id);
		return state == null ? null : new double[]{state.x, state.y, state.z};
	}

	public void remove(int timeMs, int id) {
		tick(timeMs);
		EntityState state = entities.remove(id);
		playerEntities.remove(id);
		if (state != null) {
			closeActiveEntity(state, timeMs, true);
		}
	}

	/** Dimension change or reconfiguration: entity IDs are reused afterwards. */
	public void dimension(int timeMs, String dimensionKey) {
		tick(timeMs);
		String newDimension = identifier(dimensionKey);
		boolean changed = seenDimension && !newDimension.equals(dimension);
		seenDimension = true;
		// Pin last positions and close presence intervals before clearing entities so paths never span a dimension change.
		for (EntityState state : entities.values()) {
			closeActiveEntity(state, timeMs, changed);
		}
		entities.clear();
		playerEntities.clear();
		if (!analysis.dimensions.contains(newDimension)) {
			if (analysis.dimensions.size() < limits.maxDimensions()) {
				analysis.dimensions.add(newDimension);
			} else {
				analysis.truncated = true;
			}
		}
		if (changed) {
			ReplayAnalysis.Event event = event("dimension_change", timeMs);
			event.detail = newDimension;
			add(event);
		}
		dimension = newDimension;
	}

	public void resetEntities(int timeMs) {
		tick(timeMs);
		for (EntityState state : entities.values()) {
			closeActiveEntity(state, timeMs, false);
		}
		entities.clear();
		playerEntities.clear();
	}

	private int[] openPresence(List<int[]> intervals, int timeMs) {
		if (!intervals.isEmpty()) {
			int[] last = intervals.getLast();
			if (timeMs <= last[1]) {
				return last;
			}
			if (intervals.size() >= MAX_PRESENCE_INTERVALS || totalPresenceIntervals >= limits.maxPresenceIntervalsTotal()) {
				last[1] = Math.max(last[1], timeMs);
				analysis.truncated = true;
				return last;
			}
		} else if (totalPresenceIntervals >= limits.maxPresenceIntervalsTotal()) {
			analysis.truncated = true;
			return null;
		}
		int[] interval = new int[]{timeMs, timeMs};
		intervals.add(interval);
		totalPresenceIntervals++;
		return interval;
	}

	private static void extendPresence(EntityState state, int timeMs) {
		if (state.activePresence != null && timeMs > state.activePresence[1]) {
			state.activePresence[1] = timeMs;
		}
	}

	private void closeActiveEntity(EntityState state, int timeMs, boolean pinSample) {
		extendPresence(state, timeMs);
		state.activePresence = null;
		if (pinSample) {
			if (state.player) {
				sample(state, timeMs, true);
			} else if (state.track != null) {
				state.track.lastSeenMs = Math.max(state.track.lastSeenMs, timeMs);
				sampleEntity(state, timeMs, true);
			}
		}
	}

	private void promoteEntityTrack(EntityState state, int timeMs) {
		if (analysis.entityPaths.size() >= limits.maxTrackedEntities() || totalEntitySamples >= limits.maxEntitySamplesTotal()) {
			analysis.entityPathsTruncated = true;
			analysis.truncated = true;
			return;
		}
		ReplayAnalysis.EntityTrack track = new ReplayAnalysis.EntityTrack();
		track.type = identifier(state.type);
		track.entityId = state.id;
		track.uuid = state.uuid;
		track.actorId = uniqueEntityActorId(track.type, state.id);
		track.name = state.customName;
		track.living = state.living;
		track.firstSeenMs = state.spawnMs;
		track.lastSeenMs = timeMs;
		track.movedBlocks = state.movedBlocks;
		state.activePresence = openPresence(track.presence, state.spawnMs);
		extendPresence(state, timeMs);
		state.track = track;
		analysis.entityPaths.add(track);
		if (state.uuid != null && !state.uuid.isEmpty()) {
			entityTracksByUuid.put(state.uuid, track);
		}
		addEntitySample(track, state, state.spawnMs, state.spawnX, state.spawnY, state.spawnZ);
		if (timeMs > state.spawnMs) {
			addEntitySample(track, state, timeMs, state.x, state.y, state.z);
		}
	}

	private String uniqueEntityActorId(String type, int id) {
		String base = type + "#" + id;
		int count = entityActorIdCounts.merge(base, 1, Integer::sum);
		return count == 1 ? base : base + "@" + count;
	}

	private void sampleEntity(EntityState state, int timeMs, boolean force) {
		ReplayAnalysis.EntityTrack track = state.track;
		if (track == null || timeMs <= state.lastSampleMs || (!force && (long) timeMs - state.lastSampleMs < entitySampleIntervalMs)) {
			return;
		}
		addEntitySample(track, state, timeMs, state.x, state.y, state.z);
	}

	private void addEntitySample(ReplayAnalysis.EntityTrack track, EntityState state, int timeMs, double x, double y, double z) {
		if (track.samples.size() >= limits.maxSamplesPerEntity() || totalEntitySamples >= limits.maxEntitySamplesTotal()) {
			analysis.entityPathsTruncated = true;
			analysis.truncated = true;
			return;
		}
		track.samples.add(new double[]{timeMs, round(x), round(y), round(z)});
		totalEntitySamples++;
		state.lastSampleMs = timeMs;
		track.lastSeenMs = Math.max(track.lastSeenMs, timeMs);
	}

	private void sample(EntityState state, int timeMs, boolean force) {
		if (timeMs <= state.lastSampleMs || !force && (long) timeMs - state.lastSampleMs < sampleIntervalMs) {
			return;
		}
		List<double[]> path = analysis.playerPaths.computeIfAbsent(state.uuid, u -> new ArrayList<>());
		if (path.size() >= limits.maxSamplesPerPlayer() || totalSamples >= limits.maxSamplesTotal()) {
			analysis.truncated = true;
			return;
		}
		path.add(new double[]{timeMs, round(state.x), round(state.y), round(state.z)});
		totalSamples++;
		state.lastSampleMs = timeMs;
		ReplayAnalysis.Player player = players.get(state.uuid);
		if (player != null) {
			player.lastSeenMs = timeMs;
		}
	}

	// ---- combat ----

	/** @param causeId attacking entity or -1; @param damageType e.g. "minecraft:player_attack" */
	public void damage(int timeMs, int victimId, String damageType, int causeId) {
		tick(timeMs);
		EntityState victim = entities.get(victimId);
		ReplayAnalysis.Event event = event("damage", timeMs);
		event.target = victim != null ? victim.actorId() : "entity#" + victimId;
		EntityState cause = causeId >= 0 ? entities.get(causeId) : null;
		event.actor = cause != null ? cause.actorId() : null;
		event.detail = identifier(damageType);
		at(event, victim);
		add(event);
		if (victim != null) {
			victim.lastDamageMs = timeMs;
			victim.lastDamageCause = causeId;
		}
	}

	/** Highest health value kept; the game's own maximum attribute value is 1024. */
	static final double MAX_HEALTH = 1024;
	/** A health update this long after a damage event to the recording player is the result of that hit. */
	static final int HEALTH_AFTER_DAMAGE_MS = 1000;

	private Double lastHealth;

	/** The recording player's health (set_health); a health event for every change. */
	public void health(int timeMs, int ownEntityId, float health) {
		tick(timeMs);
		if (!Float.isFinite(health)) {
			return;
		}
		double value = Math.round(Math.max(0, Math.min(MAX_HEALTH, health)) * 100) / 100.0;
		if (lastHealth != null && lastHealth == value) {
			return;
		}
		EntityState self = entities.get(ownEntityId);
		ReplayAnalysis.Event event = event("health", timeMs);
		event.actor = self != null ? self.actorId() : "entity#" + ownEntityId;
		event.healthBefore = lastHealth;
		event.healthAfter = value;
		at(event, self);
		add(event);
		lastHealth = value;
	}

	/**
	 * Damage events to the recording player get its health before the hit and after it (the first health update
	 * within {@link #HEALTH_AFTER_DAMAGE_MS}). Events must be in time order.
	 */
	static void attachHealth(List<ReplayAnalysis.Event> events) {
		// Index of the first health event after each event, so a long run of damage events is not scanned again per event.
		int[] nextHealth = new int[events.size()];
		int next = -1;
		for (int i = events.size() - 1; i >= 0; i--) {
			nextHealth[i] = next;
			if ("health".equals(events.get(i).type)) {
				next = i;
			}
		}
		Double current = null;
		for (int i = 0; i < events.size(); i++) {
			ReplayAnalysis.Event event = events.get(i);
			if ("health".equals(event.type)) {
				current = event.healthAfter;
			} else if ("damage".equals(event.type) && current != null && nextHealth[i] >= 0) {
				ReplayAnalysis.Event health = events.get(nextHealth[i]);
				if (health.timeMs - event.timeMs <= HEALTH_AFTER_DAMAGE_MS && health.actor.equals(event.target)
						&& health.healthAfter < current) {
					event.healthBefore = current;
					event.healthAfter = health.healthAfter;
				}
			}
		}
	}

	/** Entity status event; 3 is the death animation for living entities. */
	public void entityEvent(int timeMs, int id, int eventId) {
		tick(timeMs);
		EntityState victim = entities.get(id);
		if (eventId != 3 || victim == null || !victim.living) {
			return;
		}
		death(timeMs, victim);
	}

	/** The recording player died (player_combat_kill). */
	public void recordingPlayerDeath(int timeMs, int playerEntityId, String message) {
		tick(timeMs);
		EntityState victim = entities.get(playerEntityId);
		if (victim != null) {
			death(timeMs, victim);
		}
	}

	private void death(int timeMs, EntityState victim) {
		// entity_event and player_combat_kill can both report the recording player's death.
		if ((long) timeMs - victim.lastDeathMs < 1000) {
			return;
		}
		victim.lastDeathMs = timeMs;
		ReplayAnalysis.Event death = event("death", timeMs);
		death.target = victim.actorId();
		at(death, victim);
		add(death);
		if (victim.lastDamageCause >= 0 && (long) timeMs - victim.lastDamageMs <= KILL_WINDOW_MS) {
			EntityState killer = entities.get(victim.lastDamageCause);
			if (killer != null) {
				ReplayAnalysis.Event kill = event("kill", timeMs);
				kill.actor = killer.actorId();
				kill.target = victim.actorId();
				at(kill, victim);
				add(kill);
			}
		}
		victim.lastDamageCause = -1;
	}

	public void explosion(int timeMs, double x, double y, double z) {
		tick(timeMs);
		if (!WorldLimits.inWorld(x, y, z)) {
			// Only a crafted recording has explosions outside the world; they would become far scene targets.
			return;
		}
		ReplayAnalysis.Event event = event("explosion", timeMs);
		event.x = round(x);
		event.y = round(y);
		event.z = round(z);
		add(event);
	}

	public void soundAt(int timeMs, String soundId, double x, double y, double z, float volume, float pitch) {
		if (!WorldLimits.inWorld(x, y, z)) {
			return;
		}
		ReplayAnalysis.Event event = sound(timeMs, soundId, volume, pitch);
		if (event != null) {
			event.x = x;
			event.y = y;
			event.z = z;
		}
	}

	public void entitySound(int timeMs, String soundId, int id, float volume, float pitch) {
		ReplayAnalysis.Event event = sound(timeMs, soundId, volume, pitch);
		if (event != null) {
			event.soundEntityId = id;
			EntityState entity = entities.get(id);
			if (entity != null) {
				event.actor = entity.actorId();
				at(event, entity);
			}
		}
	}

	private ReplayAnalysis.Event sound(int timeMs, String soundId, float volume, float pitch) {
		tick(timeMs);
		if (!Float.isFinite(volume) || !Float.isFinite(pitch)) {
			return null;
		}
		if (analysis.sounds.size() >= MAX_SOUND_EVENTS) {
			analysis.soundsTruncated = true;
			analysis.truncated = true;
			return null;
		}
		ReplayAnalysis.Event event = event("sound", timeMs);
		event.detail = identifier(soundId);
		event.volume = volume;
		event.pitch = pitch;
		analysis.sounds.add(event);
		return event;
	}

	// ---- chat ----

	/**
	 * A system message. {@code translateKey} and {@code args} are set for translatable messages
	 * (join/leave, advancements, deaths); {@code plain} is the rendered text.
	 */
	public void systemMessage(int timeMs, String translateKey, List<String> args, String plain) {
		tick(timeMs);
		String key = translateKey == null ? "" : translateKey;
		String arg0 = args.isEmpty() ? null : TextSanitizer.name(args.get(0));
		String arg1 = args.size() < 2 ? null : TextSanitizer.message(args.get(1));
		ReplayAnalysis.Event event;
		if (key.startsWith("multiplayer.player.joined")) {
			event = event("join", timeMs);
			event.actor = actorByName(arg0);
		} else if (key.equals("multiplayer.player.left")) {
			event = event("leave", timeMs);
			event.actor = actorByName(arg0);
		} else if (key.startsWith("chat.type.advancement.")) {
			event = event("advancement", timeMs);
			event.actor = actorByName(arg0);
			event.detail = arg1;
		} else if (key.startsWith("death.")) {
			event = event("death_message", timeMs);
			event.target = actorByName(arg0);
			event.actor = args.size() >= 2 ? actorByName(TextSanitizer.name(args.get(1))) : null;
			event.detail = TextSanitizer.message(plain);
		} else {
			event = event("system_message", timeMs);
			event.detail = TextSanitizer.message(plain);
		}
		if (event.actor != null && players.containsKey(event.actor)) {
			atPlayer(event, event.actor);
		}
		add(event);
	}

	public void playerChat(int timeMs, String senderUuid, String message) {
		tick(timeMs);
		ReplayAnalysis.Event event = event("chat", timeMs);
		event.actor = senderUuid;
		event.detail = TextSanitizer.message(message);
		atPlayer(event, senderUuid);
		add(event);
	}

	/** Chat whose sender is only known by display name (disguised chat). */
	public void namedChat(int timeMs, String senderName, String message) {
		tick(timeMs);
		ReplayAnalysis.Event event = event("chat", timeMs);
		event.actor = actorByName(TextSanitizer.name(senderName));
		event.detail = TextSanitizer.message(message);
		add(event);
	}

	private String actorByName(String name) {
		if (name == null) {
			return null;
		}
		String uuid = uuidByName.get(name);
		return uuid != null ? uuid : "name:" + name;
	}

	// ---- items ----

	public void itemPickup(int timeMs, int collectorId, int amount) {
		tick(timeMs);
		EntityState collector = entities.get(collectorId);
		if (collector == null) {
			return;
		}
		ReplayAnalysis.Event event = event("item_pickup", timeMs);
		event.actor = collector.actorId();
		event.detail = Integer.toString(amount);
		at(event, collector);
		add(event);
	}

	// ---- blocks ----

	/** @param block block id of the new state, e.g. "minecraft:stone"; {@code air} for any air block */
	public void blockChange(int timeMs, int x, int y, int z, String block, boolean air) {
		tick(timeMs);
		String author = nearestPlayer(x + 0.5, y + 0.5, z + 0.5);
		if (author == null && (air || isNatural(block))) {
			// Fluids flowing, leaves decaying, crops growing: not interesting on their own.
			analysis.naturalBlockChanges++;
			return;
		}
		closeStaleClusters(timeMs);
		OpenCluster target = null;
		for (OpenCluster open : openClusters) {
			ReplayAnalysis.BlockCluster c = open.cluster;
			if (dimension.equals(c.dimension)
					&& x >= c.minX - clusterRadius && x <= c.maxX + clusterRadius
					&& y >= c.minY - clusterRadius && y <= c.maxY + clusterRadius
					&& z >= c.minZ - clusterRadius && z <= c.maxZ + clusterRadius) {
				target = open;
				break;
			}
		}
		if (target == null) {
			if (nextClusterId > limits.maxClusters()) {
				analysis.truncated = true;
				return;
			}
			if (openClusters.size() >= MAX_OPEN_CLUSTERS) {
				closeOldestExcept(null);
			}
			ReplayAnalysis.BlockCluster c = new ReplayAnalysis.BlockCluster();
			c.id = nextClusterId++;
			c.startMs = timeMs;
			c.minX = c.maxX = x;
			c.minY = c.maxY = y;
			c.minZ = c.maxZ = z;
			c.dimension = dimension;
			target = new OpenCluster(c);
			openClusters.add(target);
		}
		ReplayAnalysis.BlockCluster c = target.cluster;
		c.endMs = timeMs;
		c.minX = Math.min(c.minX, x);
		c.minY = Math.min(c.minY, y);
		c.minZ = Math.min(c.minZ, z);
		c.maxX = Math.max(c.maxX, x);
		c.maxY = Math.max(c.maxY, y);
		c.maxZ = Math.max(c.maxZ, z);
		if (air) {
			c.broken++;
		} else {
			c.placed++;
			boolean known = target.blocks.containsKey(block);
			if (known || target.blocks.size() < 4096) {
				if (!known) {
					makeRoom(target);
				}
				target.blocks.merge(block, 1, Integer::sum);
			}
		}
		if (author != null) {
			target.withPlayer++;
			if (!target.nearby.containsKey(author)) {
				makeRoom(target);
			}
			target.nearby.merge(author, 1, Integer::sum);
		}
	}

	/** Called before {@code target} gets a new entry: closes other clusters while the open ones hold too many. */
	private void makeRoom(OpenCluster target) {
		while (openEntries >= MAX_OPEN_ENTRIES && openClusters.size() > 1) {
			closeOldestExcept(target);
		}
		openEntries++;
	}

	/** Closes the open cluster that changed longest ago, other than {@code keep}. */
	private void closeOldestExcept(OpenCluster keep) {
		OpenCluster oldest = null;
		for (OpenCluster open : openClusters) {
			if (open != keep && (oldest == null || open.cluster.endMs < oldest.cluster.endMs)) {
				oldest = open;
			}
		}
		if (oldest != null) {
			openClusters.remove(oldest);
			closeCluster(oldest);
		}
	}

	int openClusterCount() {
		return openClusters.size();
	}

	int openEntryCount() {
		return openEntries;
	}

	private static final java.util.Set<String> NATURAL = java.util.Set.of("water", "lava", "bubble_column", "kelp", "kelp_plant",
			"seagrass", "tall_seagrass", "wheat", "carrots", "potatoes", "beetroots", "melon_stem", "pumpkin_stem",
			"attached_melon_stem", "attached_pumpkin_stem", "sweet_berry_bush", "sugar_cane", "cactus", "bamboo",
			"bamboo_sapling", "cocoa", "nether_wart", "vine", "cave_vines", "cave_vines_plant", "twisting_vines",
			"twisting_vines_plant", "weeping_vines", "weeping_vines_plant", "fire", "soul_fire", "snow", "ice", "frosted_ice",
			"farmland", "dirt", "grass_block", "short_grass", "tall_grass", "fern", "large_fern", "mycelium", "torchflower_crop",
			"pitcher_crop", "chorus_flower", "chorus_plant", "big_dripleaf", "small_dripleaf", "glow_lichen", "sculk_vein",
			"powder_snow", "turtle_egg", "sniffer_egg", "copper_bulb", "sand", "red_sand", "gravel", "suspicious_sand",
			"suspicious_gravel", "pointed_dripstone");

	/** Blocks that change on their own (fluids, plants, leaves, fire, snow, falling sand and gravel). */
	static boolean isNatural(String block) {
		String name = block.startsWith("minecraft:") ? block.substring(10) : block;
		return NATURAL.contains(name) || name.endsWith("_leaves") || name.endsWith("_sapling") || name.endsWith("_propagule")
				|| name.endsWith("_mushroom") || name.endsWith("coral") || name.endsWith("_coral_fan") || name.endsWith("_coral_block")
				|| name.endsWith("_concrete_powder");
	}

	private String nearestPlayer(double x, double y, double z) {
		String best = null;
		double bestDistance = REACH * REACH;
		for (EntityState state : playerEntities.values()) {
			double dx = state.x - x;
			double dy = state.y + 1.6 - y;
			double dz = state.z - z;
			double distance = dx * dx + dy * dy + dz * dz;
			if (distance <= bestDistance) {
				bestDistance = distance;
				best = state.uuid;
			}
		}
		return best;
	}

	private void closeStaleClusters(int timeMs) {
		Iterator<OpenCluster> iterator = openClusters.iterator();
		while (iterator.hasNext()) {
			OpenCluster open = iterator.next();
			if (timeMs - open.cluster.endMs > clusterGapMs) {
				iterator.remove();
				closeCluster(open);
			}
		}
	}

	/** Finishes a cluster that was removed from {@link #openClusters}. */
	private void closeCluster(OpenCluster open) {
		openEntries -= open.blocks.size() + open.nearby.size();
		finishCluster(open);
	}

	private void finishCluster(OpenCluster open) {
		ReplayAnalysis.BlockCluster c = open.cluster;
		c.playerNearbyRatio = c.changes() == 0 ? 0 : Math.round(1000.0 * open.withPlayer / c.changes()) / 1000.0;
		open.nearby.entrySet().stream()
				.sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
				.limit(MAX_NEARBY_PLAYERS)
				.forEach(e -> c.nearbyPlayers.add(e.getKey()));
		open.blocks.entrySet().stream()
				.sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
				.limit(MAX_TOP_BLOCKS)
				.forEach(e -> c.topBlocks.put(e.getKey(), e.getValue()));
		analysis.blockClusters.add(c);
	}

	// ---- helpers ----

	/** Tells the collector that the recording reaches this time even if nothing happened there (e.g. its known length). */
	public void tick(int timeMs) {
		lastTimeMs = Math.max(lastTimeMs, timeMs);
	}

	private static ReplayAnalysis.Event event(String type, int timeMs) {
		ReplayAnalysis.Event event = new ReplayAnalysis.Event();
		event.type = type;
		event.timeMs = timeMs;
		return event;
	}

	private void add(ReplayAnalysis.Event event) {
		if (analysis.events.size() >= limits.maxEvents()) {
			analysis.truncated = true;
			return;
		}
		analysis.events.add(event);
	}

	private static void at(ReplayAnalysis.Event event, EntityState state) {
		if (state != null) {
			event.x = round(state.x);
			event.y = round(state.y);
			event.z = round(state.z);
		}
	}

	private void atPlayer(ReplayAnalysis.Event event, String uuid) {
		for (EntityState state : playerEntities.values()) {
			if (uuid.equals(state.uuid)) {
				at(event, state);
				return;
			}
		}
	}

	/** See {@link TextSanitizer#identifier(String)}. */
	static String identifier(String id) {
		return TextSanitizer.identifier(id);
	}

	private static double round(double value) {
		return Math.round(value * 100) / 100.0;
	}

	/** A packet whose text the game would render, and which is too large to render or could not be checked. */
	public void unsafeText(int timeMs) {
		unsafeText(timeMs, "other");
	}

	/** Counts text the game could not render safely, by reason (reported by analyze_replay). */
	public void unsafeText(int timeMs, String reason) {
		if (analysis.unsafeTextReasons.size() < 64 || analysis.unsafeTextReasons.containsKey(reason)) {
			analysis.unsafeTextReasons.merge(reason, 1, Integer::sum);
		}
		if (analysis.unsafeTextPackets++ == 0) {
			analysis.firstUnsafeTextMs = timeMs;
		}
	}

	public void decodeError(String packet) {
		analysis.decodeErrors.merge(packet, 1, Integer::sum);
	}

	public ReplayAnalysis finish(int durationMs, String mcVersion, int protocol, int packetCount, String recordingKey) {
		for (OpenCluster open : openClusters) {
			finishCluster(open);
		}
		openClusters.clear();
		openEntries = 0;
		for (EntityState state : entities.values()) {
			closeActiveEntity(state, lastTimeMs, true);
		}
		for (ReplayAnalysis.EntityTrack track : analysis.entityPaths) {
			track.movedBlocks = round(track.movedBlocks);
		}
		analysis.blockClusters.sort(Comparator.comparingInt(c -> c.startMs));
		analysis.events.sort(Comparator.comparingInt(e -> e.timeMs));
		analysis.sounds.sort(Comparator.comparingInt(e -> e.timeMs));
		attachHealth(analysis.events);
		analysis.players.addAll(players.values());
		analysis.durationMs = durationMs;
		analysis.mcVersion = mcVersion;
		analysis.protocol = protocol;
		analysis.packetCount = packetCount;
		analysis.recordingKey = recordingKey;
		return analysis;
	}
}
