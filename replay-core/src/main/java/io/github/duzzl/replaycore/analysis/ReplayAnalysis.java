package io.github.duzzl.replaycore.analysis;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Result of one analysis pass over a replay's packet stream. This is what gets cached on disk; scenes and
 * scores are derived from it at query time so weight changes need no re-analysis. All text that comes
 * from the replay (names, chat, messages) is sanitized but untrusted.
 */
public final class ReplayAnalysis {
	/**
	 * Version of this format and of the shared extraction ({@link EventCollector}). Each mod combines it with the version
	 * of its own decoder ({@link #version}) and ignores caches written by another combination. 1: first shared version,
	 * with player presence intervals (spawn..remove), the recording player and moving non-player entities.
	 */
	public static final int MODEL_VERSION = 1;

	/** The version a mod stores in {@link #analyzerVersion}, from the version of its decoder (1 to 999). */
	public static int version(int decoderVersion) {
		return MODEL_VERSION * 1000 + decoderVersion;
	}

	/** Set by the mod's analyzer; see {@link #version}. */
	public int analyzerVersion;
	/** Identity of the analyzed recording and of the settings that went into the result; also the cache's file name. */
	public String recordingKey;
	/**
	 * SHA-256 of the recorded content; the playback check compares it, since the CRC and size in a zip directory can be
	 * forged.
	 */
	public String recordingSha256;
	/** Recorded wall-clock time (epoch ms) at the start and the end, if the recording has a real-time clock; else null. */
	public Long recordedStartEpochMs;
	public Long recordedEndEpochMs;
	public int durationMs;
	public String mcVersion;
	public int protocol;
	public int packetCount;
	/** Packets of interest that could not be decoded, by packet name. */
	public Map<String, Integer> decodeErrors = new TreeMap<>();
	/**
	 * Packets with text the game renders during playback (chat, action bar, titles, boss bars, player list) that
	 * expands too far or could not be checked. A replay with any is not opened.
	 */
	public int unsafeTextPackets;
	/** {@link #unsafeTextPackets} by reason. */
	public Map<String, Integer> unsafeTextReasons = new TreeMap<>();
	public Integer firstUnsafeTextMs;
	/**
	 * Resource-pack push packets. A mod that counts them refuses to open such a replay, so the client never fetches
	 * attacker-chosen URLs. Like the other counts below, 0 also if the mod's decoder does not look for them.
	 */
	public int resourcePackPushes;
	public Integer firstResourcePackPushMs;
	/**
	 * Custom-payload packets that the replay mod or another mod would decode with a registered codec, excluding reviewed
	 * allowlisted payloads.
	 */
	public int unsafeCustomPayloads;
	public Integer firstUnsafeCustomPayloadMs;
	/**
	 * Actions or packets that playback would stop at with an exception (unknown actions, undecodable or unsupported
	 * packets, trailing bytes).
	 */
	public int unplayableActions;
	public Integer firstUnplayableActionMs;
	/** Short fixed token describing the first unplayable action (never untrusted text from the replay). */
	public String firstUnplayableReason;
	/**
	 * Chunk-cache validation failures: corrupt, oversized, truncated, CRC-mismatched, or invalidly named
	 * {@code level_chunk_caches/<n>} entries, or {@code level_chunk_cached} indices (played or seek-only) that are
	 * negative or out of bounds.
	 */
	public int invalidChunkCaches;
	/** Short fixed token describing the first chunk-cache failure (never untrusted text from the replay). */
	public String firstChunkCacheError;
	/** True if a size limit was hit and some data was dropped. */
	public boolean truncated;
	/** UUID of the recording player, or null if unknown. */
	public String recordingPlayerUuid;
	public List<Player> players = new ArrayList<>();
	/** Non-block events in time order. */
	public List<Event> events = new ArrayList<>();
	/** Sound packets in time order, with their own quota so sound cannot crowd out other events. */
	public List<Event> sounds = new ArrayList<>();
	public boolean soundsTruncated;
	public List<BlockCluster> blockClusters = new ArrayList<>();
	/** Player UUID to position samples [timeMs, x, y, z]. */
	public Map<String, List<double[]>> playerPaths = new LinkedHashMap<>();
	/** Bounded paths of non-player entities that moved at least the movement threshold. */
	public List<EntityTrack> entityPaths = new ArrayList<>();
	/** True if a non-player entity path cap (max tracked entities or entity samples) was reached. */
	public boolean entityPathsTruncated;
	/** Block changes with no player nearby that are air or natural blocks (fluids, plants, leaves); counted only. */
	public int naturalBlockChanges;
	/** Dimensions in order of appearance. */
	public List<String> dimensions = new ArrayList<>();

	public static final class Player {
		public String uuid;
		/** Untrusted, sanitized. */
		public String name;
		public int firstSeenMs;
		public int lastSeenMs;
		/** Presence intervals [startMs, endMs] inclusive (spawn..remove/dimension/finish). */
		public List<int[]> presence = new ArrayList<>();
	}

	/** Bounded position track of a non-player entity that moved at least {@link EventCollector#ENTITY_MOVE_THRESHOLD} blocks. */
	public static final class EntityTrack {
		/** Event-style actor ID ("entity_type#id"), disambiguated if the integer ID was reused. */
		public String actorId;
		public int entityId;
		public String uuid;
		/** Registry entity type ID, e.g. "minecraft:villager" or "minecraft:minecart". */
		public String type;
		/** Custom name from entity data (untrusted, sanitized), or null if unnamed. */
		public String name;
		public boolean living;
		public int firstSeenMs;
		public int lastSeenMs;
		/** Cumulative distance moved across decoded position updates (blocks). */
		public double movedBlocks;
		/** Presence intervals [startMs, endMs] inclusive (spawn..remove/dimension/finish). */
		public List<int[]> presence = new ArrayList<>();
		/** Position samples [timeMs, x, y, z]. */
		public List<double[]> samples = new ArrayList<>();
	}

	/**
	 * One event. Types: damage, death, kill, explosion, chat, join, leave, advancement, item_pickup,
	 * dimension_change, death_message, health (the recording player's health changed), sound.
	 */
	public static final class Event {
		public String type;
		public int timeMs;
		/** Player UUID, or "entity_type#id" for other entities; null if unknown. */
		public String actor;
		public String target;
		public Double x;
		public Double y;
		public Double z;
		/** Untrusted text or a technical detail (damage type, dimension, item count). */
		public String detail;
		/** health: the recording player's health before and after the change; damage to it: around the hit. */
		public Double healthBefore;
		public Double healthAfter;
		public Float volume;
		public Float pitch;
		/** Entity sound source, if the sound came from an entity packet. */
		public Integer soundEntityId;
	}

	public static final class BlockCluster {
		public int id;
		public int startMs;
		public int endMs;
		public int placed;
		public int broken;
		public int minX;
		public int minY;
		public int minZ;
		public int maxX;
		public int maxY;
		public int maxZ;
		public String dimension;
		/** Player UUIDs that were within reach of the changes (probable authors), most changes first. */
		public List<String> nearbyPlayers = new ArrayList<>();
		/** Fraction of changes with a player within reach; low values mean machines or natural changes. */
		public double playerNearbyRatio;
		/** Most frequent placed blocks, e.g. "minecraft:stone_bricks" to count. */
		public Map<String, Integer> topBlocks = new LinkedHashMap<>();

		public int changes() {
			return placed + broken;
		}
	}
}
