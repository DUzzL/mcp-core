package io.github.duzzl.replaycore.analysis;

import io.github.duzzl.replaycore.config.AnalysisConfig;
import org.junit.jupiter.api.Test;

import java.util.AbstractMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SceneBuilderSecurityTest {
	private final AnalysisConfig config = new AnalysisConfig();

	@Test
	void playerNamesPreservesFirstMatchOnDuplicateUuids() {
		ReplayAnalysis analysis = new ReplayAnalysis();
		ReplayAnalysis.Player first = new ReplayAnalysis.Player();
		first.uuid = "00000000-0000-0000-0000-000000000001";
		first.name = "First";
		ReplayAnalysis.Player second = new ReplayAnalysis.Player();
		second.uuid = "00000000-0000-0000-0000-000000000001";
		second.name = "Second";
		ReplayAnalysis.Player unnamed = new ReplayAnalysis.Player();
		unnamed.uuid = "00000000-0000-0000-0000-000000000002";
		unnamed.name = null;
		analysis.players.add(first);
		analysis.players.add(second);
		analysis.players.add(unnamed);

		Map<String, String> names = SceneBuilder.playerNames(analysis);
		assertEquals("\"First\"", names.get(first.uuid));
		assertEquals("\"" + unnamed.uuid + "\"", names.get(unnamed.uuid));
		assertEquals("\"First\"", SceneBuilder.displayName(first.uuid, names));
		assertEquals("\"First\"", SceneBuilder.displayName(first.uuid, analysis));
		assertEquals("\"" + unnamed.uuid + "\"", SceneBuilder.displayName(unnamed.uuid, names));
		assertEquals("\"" + unnamed.uuid + "\"", SceneBuilder.displayName(unnamed.uuid, analysis));
	}

	@Test
	void displayNameShortCircuitsNullNameAndHash() {
		Map<String, String> forbidLookup = new AbstractMap<>() {
			@Override
			public String get(Object key) {
				throw new AssertionError("playerNames.get should not be called for: " + key);
			}

			@Override
			public Set<Entry<String, String>> entrySet() {
				return Set.of();
			}
		};

		assertEquals("unknown", SceneBuilder.displayName(null, forbidLookup));
		assertEquals("\"Alice\"", SceneBuilder.displayName("name:Alice", forbidLookup));
		assertEquals("zombie", SceneBuilder.displayName("minecraft:zombie#42", forbidLookup));
		assertEquals("entity", SceneBuilder.displayName("entity#4", forbidLookup));

		ReplayAnalysis analysis = new ReplayAnalysis();
		ReplayAnalysis.Player hashPlayer = new ReplayAnalysis.Player();
		hashPlayer.uuid = "minecraft:zombie#42";
		hashPlayer.name = "ShouldBeShadowed";
		analysis.players.add(hashPlayer);
		assertEquals("zombie", SceneBuilder.displayName("minecraft:zombie#42", analysis));
		assertEquals("unknown", SceneBuilder.displayName(null, analysis));
		assertEquals("\"Alice\"", SceneBuilder.displayName("name:Alice", analysis));

		Map<String, String> normalMap = Map.of(
				"00000000-0000-0000-0000-0000000000aa", "\"Steve\"",
				"#leading", "\"HashStart\"");
		assertEquals("\"Steve\"", SceneBuilder.displayName("00000000-0000-0000-0000-0000000000aa", normalMap));
		assertEquals("\"HashStart\"", SceneBuilder.displayName("#leading", normalMap));
		assertEquals("unknown-id", SceneBuilder.displayName("unknown-id", normalMap));
	}

	@Test
	void displayNameAndBuildScaleOn50kActorsAnd1000Players() {
		int playerCount = 1_000;
		int actorCount = 50_000;
		ReplayAnalysis analysis = new ReplayAnalysis();
		for (int i = 0; i < playerCount; i++) {
			ReplayAnalysis.Player p = new ReplayAnalysis.Player();
			p.uuid = new UUID(0L, i + 1L).toString();
			p.name = "Player" + i;
			analysis.players.add(p);
		}
		for (int i = 0; i < actorCount; i++) {
			ReplayAnalysis.Event e = new ReplayAnalysis.Event();
			e.type = "damage";
			e.timeMs = 1_000;
			e.target = new UUID(0L, 1_000_000L + i).toString();
			analysis.events.add(e);
		}

		long buildStart = System.nanoTime();
		List<SceneBuilder.Scene> scenes = new SceneBuilder(config.eventWeights, config.sceneTypeWeights).build(analysis);
		long buildMs = (System.nanoTime() - buildStart) / 1_000_000L;

		assertEquals(1, scenes.size());
		assertEquals(SceneBuilder.MAX_SCENE_ACTORS, scenes.getFirst().actors().size());
		assertEquals(actorCount, scenes.getFirst().totalActors());
		assertTrue(scenes.getFirst().summary().contains(actorCount + " other entities"), scenes.getFirst().summary());
		assertTrue(buildMs < 5_000L, "SceneBuilder.build took too long for 50k x 1k: " + buildMs + " ms");

		long lookupStart = System.nanoTime();
		Map<String, String> playerNames = SceneBuilder.playerNames(analysis);
		for (String actor : scenes.getFirst().actors()) {
			assertEquals(actor, SceneBuilder.displayName(actor, playerNames));
		}
		long lookupMs = (System.nanoTime() - lookupStart) / 1_000_000L;
		assertTrue(lookupMs < 2_000L, "Prebuilt playerNames displayName loop took too long: " + lookupMs + " ms");
	}

	@Test
	void capsSceneActorsPrioritizingPlayersAndPreservesTotalActors() {
		ReplayAnalysis analysis = new ReplayAnalysis();
		String p1 = "00000000-0000-0000-0000-000000000001";
		String p2 = "00000000-0000-0000-0000-000000000002";
		ReplayAnalysis.Player player1 = new ReplayAnalysis.Player();
		player1.uuid = p1;
		player1.name = "Steve";
		ReplayAnalysis.Player player2 = new ReplayAnalysis.Player();
		player2.uuid = p2;
		player2.name = "Alex";
		analysis.players.add(player1);
		analysis.players.add(player2);

		// Emit 600 synthetic entities BEFORE the real players.
		for (int i = 0; i < 600; i++) {
			ReplayAnalysis.Event e = new ReplayAnalysis.Event();
			e.type = "damage";
			e.timeMs = 1_000;
			e.actor = i % 2 == 0 ? "entity#" + i : "name:mob" + i;
			analysis.events.add(e);
		}
		ReplayAnalysis.Event e1 = new ReplayAnalysis.Event();
		e1.type = "damage";
		e1.timeMs = 1_000;
		e1.actor = p1;
		e1.target = p2;
		analysis.events.add(e1);

		List<SceneBuilder.Scene> scenes = new SceneBuilder(config.eventWeights, config.sceneTypeWeights).build(analysis);
		assertEquals(1, scenes.size());
		SceneBuilder.Scene scene = scenes.getFirst();
		assertEquals(SceneBuilder.MAX_SCENE_ACTORS, scene.actors().size());
		assertEquals(602, scene.totalActors());
		assertEquals(p1, scene.actors().get(0));
		assertEquals(p2, scene.actors().get(1));
		assertTrue(scene.summary().contains("\"Steve\""), scene.summary());
		assertTrue(scene.summary().contains("\"Alex\""), scene.summary());
	}

	@Test
	void capsTotalScenesAndKeepsHighestScoredInChronologicalOrder() {
		ReplayAnalysis analysis = new ReplayAnalysis();
		int totalDimChanges = SceneBuilder.MAX_SCENES + 250;
		for (int i = 0; i < totalDimChanges; i++) {
			ReplayAnalysis.Event e = new ReplayAnalysis.Event();
			e.type = "dimension_change";
			e.timeMs = i * 20_000;
			e.detail = "dim-" + i;
			analysis.events.add(e);
		}
		// Add one high-scoring combat scene at the very end that must survive the cap.
		int combatTime = (totalDimChanges + 10) * 20_000;
		for (int i = 0; i < 10; i++) {
			ReplayAnalysis.Event e = new ReplayAnalysis.Event();
			e.type = "kill";
			e.timeMs = combatTime + i * 100;
			e.actor = "attacker";
			e.target = "victim-" + i;
			analysis.events.add(e);
		}

		List<SceneBuilder.Scene> scenes = new SceneBuilder(config.eventWeights, config.sceneTypeWeights).build(analysis);
		assertEquals(SceneBuilder.MAX_SCENES, scenes.size());
		assertTrue(scenes.stream().anyMatch(s -> "combat".equals(s.type())));
		for (int i = 1; i < scenes.size(); i++) {
			assertTrue(scenes.get(i).startMs() >= scenes.get(i - 1).startMs(), "scenes must stay chronological");
		}
	}
}
