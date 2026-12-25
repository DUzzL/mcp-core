package io.github.duzzl.replaycore.check;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.duzzl.replaycore.analysis.ReplayAnalysis;
import io.github.duzzl.replaycore.brief.Brief;
import io.github.duzzl.replaycore.brief.BriefValidator;
import io.github.duzzl.replaycore.brief.TestOutput;
import io.github.duzzl.replaycore.shots.CameraKey;
import io.github.duzzl.replaycore.shots.Shot;
import io.github.duzzl.replaycore.shots.ShotMath;
import io.github.duzzl.replaycore.spatial.CameraFraming;
import io.github.duzzl.mcpcore.tools.ToolException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShotChecksTest {
	@Test
	void actorPathsFollowsAndTracksNonPlayerEntitiesAndRefusesDespawnGaps() throws Exception {
		ReplayAnalysis analysis = analysisWithPuckAndGap();

		// Resolve non-player entity by actor_id, uuid, #id, numeric id, and custom name
		assertEquals("minecraft:slime#42", Actors.resolve(analysis, "minecraft:slime#42"));
		assertEquals("minecraft:slime#42", Actors.resolve(analysis, "puck-uuid"));
		assertEquals("minecraft:slime#42", Actors.resolve(analysis, "#42"));
		assertEquals("minecraft:slime#42", Actors.resolve(analysis, "42"));
		assertEquals("minecraft:slime#42", Actors.resolve(analysis, "Sulfur Cube"));
		assertEquals("minecraft:slime#42", Actors.resolveEntityId(analysis, 42));

		ShotMath.ActorPaths paths = Actors.paths(analysis);

		// Follow works on the non-player puck inside its active presence interval [0..8 s]
		Shot follow = new Shot();
		follow.type = "follow";
		follow.actor = "minecraft:slime#42";
		follow.replayStartMs = 1_000;
		follow.replayEndMs = 6_000;
		follow.durationMs = 5_000;
		follow.distance = 4.0;
		List<CameraKey> followKeys = ShotMath.keys(follow, paths);
		assertFalse(followKeys.isEmpty());
		assertTrue(followKeys.getFirst().x() < 22.0, "camera behind puck moving east");

		// Track works on the non-player puck inside [0..8 s]
		Shot track = new Shot();
		track.type = "track";
		track.actor = "minecraft:slime#42";
		track.position = new double[]{26, 70, 22};
		track.replayStartMs = 0;
		track.replayEndMs = 8_000;
		track.durationMs = 4_000;
		List<CameraKey> trackKeys = ShotMath.keys(track, paths);
		assertTrue(trackKeys.size() >= 16);

		// Spanning across the despawn gap [8 s..15 s] must NOT linearly interpolate — throws clear error naming the gap
		Shot acrossGap = new Shot();
		acrossGap.type = "track";
		acrossGap.actor = "minecraft:slime#42";
		acrossGap.position = new double[]{26, 70, 22};
		acrossGap.replayStartMs = 6_000;
		acrossGap.replayEndMs = 17_000;
		acrossGap.durationMs = 5_000;
		IllegalArgumentException err = assertThrows(IllegalArgumentException.class, () -> ShotMath.keys(acrossGap, paths));
		assertTrue(err.getMessage().contains("despawn gap"), err.getMessage());
		assertTrue(err.getMessage().contains("8.00") && err.getMessage().contains("15.00"), err.getMessage());
	}

	@Test
	void lintShotDetectsHighAngularSpeedAndMotionSicknessRisk() {
		// Whip-pan shot: turns > 60 deg/video-s -> HIGH_ANGULAR_SPEED
		Shot whip = new Shot();
		whip.type = "track";
		whip.replayStartMs = 0;
		whip.replayEndMs = 4_000;
		whip.durationMs = 2_000;
		whip.keys = List.of(
				new CameraKey(0, 0, 70, 0, 0, 0, 0),
				new CameraKey(1_000, 0, 70, 0, 120, 0, 0),
				new CameraKey(2_000, 0, 70, 0, 180, 0, 0));
		ShotChecks.lintShot(whip);
		assertTrue(whip.warnings.stream().anyMatch(w -> w.contains("HIGH_ANGULAR_SPEED")), whip.warnings.toString());
		assertFalse(whip.warnings.stream().anyMatch(w -> w.contains("MOTION_SICKNESS_RISK")), whip.warnings.toString());

		// Moving dolly at 10x timelapse speed -> MOTION_SICKNESS_RISK
		Shot sick = new Shot();
		sick.type = "dolly";
		sick.replayStartMs = 0;
		sick.replayEndMs = 40_000;
		sick.durationMs = 4_000; // 10x speed
		sick.keys = List.of(
				new CameraKey(0, 0, 70, 0, 0, 10, 0),
				new CameraKey(4_000, 20, 70, 0, 0, 10, 0));
		ShotChecks.lintShot(sick);
		assertTrue(sick.warnings.stream().anyMatch(w -> w.contains("MOTION_SICKNESS_RISK")), sick.warnings.toString());

		// Static camera at 20x timelapse speed -> NO MOTION_SICKNESS_RISK
		Shot still = new Shot();
		still.type = "static";
		still.replayStartMs = 0;
		still.replayEndMs = 80_000;
		still.durationMs = 4_000; // 20x speed
		still.keys = List.of(
				new CameraKey(0, 0, 70, 0, 0, 10, 0),
				new CameraKey(4_000, 0, 70, 0, 0, 10, 0));
		ShotChecks.lintShot(still);
		assertTrue(still.warnings.isEmpty(), still.warnings.toString());
	}

	private static ReplayAnalysis analysisWithPuckAndGap() {
		ReplayAnalysis a = new ReplayAnalysis();
		a.durationMs = 20_000;
		ReplayAnalysis.EntityTrack puck = new ReplayAnalysis.EntityTrack();
		puck.actorId = "minecraft:slime#42";
		puck.entityId = 42;
		puck.uuid = "puck-uuid";
		puck.type = "minecraft:slime";
		puck.name = "Sulfur Cube";
		puck.living = true;
		puck.firstSeenMs = 0;
		puck.lastSeenMs = 20_000;
		puck.movedBlocks = 25.0;
		puck.presence.add(new int[]{0, 8_000});
		puck.presence.add(new int[]{15_000, 20_000});
		puck.samples.add(new double[]{0, 20, 64, 10});
		puck.samples.add(new double[]{2_000, 24, 64, 10});
		puck.samples.add(new double[]{4_000, 28, 64, 10});
		puck.samples.add(new double[]{8_000, 36, 64, 10});
		puck.samples.add(new double[]{15_000, 20, 64, 10});
		puck.samples.add(new double[]{20_000, 30, 64, 10});
		a.entityPaths.add(puck);
		return a;
	}

	@Test
	void evaluateFramingChecksAllAspectsAndWarnsWithoutRejecting() {
		// Wide 12x6x4 house centered at (0, 67, 0); static camera 14 blocks north looking south.
		Shot shot = new Shot();
		shot.id = "sh1";
		shot.type = "static";
		shot.durationMs = 4_000;
		shot.target = new double[]{0, 67, 0};
		shot.bounds = new int[]{-6, 64, -2, 5, 69, 1};
		shot.keys = List.of(
				new CameraKey(0, 0, 67, -14, 0, 0, 0),
				new CameraKey(4_000, 0, 67, -14, 0, 0, 0));

		ShotChecks.ShotFraming both = ShotChecks.evaluateFraming(shot, 70,
				List.of(CameraFraming.SIXTEEN_BY_NINE, CameraFraming.NINE_BY_SIXTEEN));
		assertNotNull(both);
		assertTrue(both.byAspect().get("16:9").issues().isEmpty(), both.byAspect().get("16:9").issues().toString());
		assertTrue(both.byAspect().get("9:16").issues().contains("too_close"));
		assertTrue(both.byAspect().get("9:16").cropped());
		assertEquals(1, both.warnings().size());
		assertTrue(both.warnings().getFirst().contains("9:16"));

		// Applying framing warnings with a 9:16 brief appends the warning; applying twice does not duplicate it.
		Brief portrait = BriefValidator.validate(JsonParser.parseString(
				"{\"preset\":\"cinematic\",\"duration\":10,\"width\":1080,\"height\":1920}").getAsJsonObject(), TestOutput.FIELDS).brief();
		ShotChecks.applyFramingWarnings(shot, portrait);
		ShotChecks.applyFramingWarnings(shot, portrait);
		long framingCount = shot.warnings.stream().filter(w -> w.startsWith(ShotChecks.FRAMING_WARNING_PREFIX)).count();
		assertEquals(1, framingCount, shot.warnings.toString());

		// ShotJson exposes structured framing per brief aspect.
		JsonObject json = ShotJson.of(shot, java.util.Map.of("sh1", 0L), portrait);
		assertTrue(json.has("framing"));
		assertTrue(json.getAsJsonObject("framing").has("9:16"));
		assertTrue(json.getAsJsonObject("framing").getAsJsonObject("9:16").get("cropped").getAsBoolean());

		// Moving dolly push-in that ends off-center and too close reports worst time at the end.
		Shot pushIn = new Shot();
		pushIn.id = "sh2";
		pushIn.type = "dolly";
		pushIn.durationMs = 4_000;
		pushIn.target = new double[]{5034, 68, 102};
		pushIn.bounds = new int[]{5032, 64, 100, 5035, 71, 103};
		pushIn.keys = List.of(
				new CameraKey(0, 5037.5, 68, 80, 0, 0, 0),
				new CameraKey(4_000, 5037.5, 68, 93, 0, 0, 0));
		ShotChecks.ShotFraming pushEval = ShotChecks.evaluateFraming(pushIn, 70, List.of(CameraFraming.NINE_BY_SIXTEEN));
		ShotChecks.AspectFraming af = pushEval.byAspect().get("9:16");
		assertEquals(4_000L, af.worstTimeMs());
		assertTrue(af.issues().contains("off_center"));
		assertTrue(af.hints().stream().anyMatch(h -> h.contains("-X (west)")), af.hints().toString());
	}

	@Test
	void evaluateAspectDoesNotAddTooCloseWhenTargetIsEntirelyBehindCamera() {
		// Single-key shot looking away (north, yaw=180) while target is south (+Z): must only report behind_camera.
		Shot away = new Shot();
		away.id = "sh1";
		away.type = "static";
		away.durationMs = 3_000;
		away.target = new double[]{0, 64, 0};
		away.bounds = new int[]{-2, 62, -2, 2, 66, 2};
		away.keys = List.of(new CameraKey(0, 0, 64, -15, 180, 0, 0));

		ShotChecks.ShotFraming eval = ShotChecks.evaluateFraming(away, 70, List.of(CameraFraming.SIXTEEN_BY_NINE));
		ShotChecks.AspectFraming af = eval.byAspect().get("16:9");
		assertTrue(af.behindCamera());
		assertEquals(List.of("behind_camera"), af.issues(), "must not add bogus too_close for behind_camera");
		assertFalse(af.hints().isEmpty());

		// Two-key shot: key 1 faces away (behind_camera), key 2 faces target at comfortable distance (~40% fill).
		Shot mixed = new Shot();
		mixed.id = "sh2";
		mixed.type = "dolly";
		mixed.durationMs = 3_000;
		mixed.target = new double[]{0, 64, 0};
		mixed.bounds = new int[]{-2, 62, -2, 2, 66, 2};
		mixed.keys = List.of(
				new CameraKey(0, 0, 64, -15, 180, 0, 0),
				new CameraKey(3_000, 0, 64, -15, 0, 0, 0));
		ShotChecks.ShotFraming mixedEval = ShotChecks.evaluateFraming(mixed, 70, List.of(CameraFraming.SIXTEEN_BY_NINE));
		ShotChecks.AspectFraming mixedAf = mixedEval.byAspect().get("16:9");
		assertTrue(mixedAf.behindCamera());
		assertEquals(List.of("behind_camera"), mixedAf.issues(),
				"behind_camera frame must not pollute a normal second key with too_close");
	}

	@Test
	void theWorldCheckLooksThroughTheLensOfTheRender() {
		Shot shot = new Shot();
		assertEquals(new ShotChecks.Lens(70, 16 / 9.0), ShotChecks.lens(shot, null, 16 / 9.0));
		Brief wide = BriefValidator.validate(JsonParser.parseString(
				"{\"preset\":\"cinematic\",\"width\":1080,\"height\":1920,\"fov\":100}").getAsJsonObject(), TestOutput.FIELDS).brief();
		assertEquals(new ShotChecks.Lens(100, 1080 / 1920.0), ShotChecks.lens(shot, wide, 16 / 9.0), "the brief's fov and format");
		shot.fov = 40;
		assertEquals(40, ShotChecks.lens(shot, wide, 16 / 9.0).fov(), "the shot's own fov wins, as in the render");
		Brief plain = BriefValidator.validate(JsonParser.parseString("{\"preset\":\"cinematic\"}").getAsJsonObject(), TestOutput.FIELDS).brief();
		assertEquals(new ShotChecks.Lens(40, 2.0), ShotChecks.lens(shot, plain, 2.0));
	}

	@Test
	void resolveActorAndEntityIdDisambiguateReusedIdsByShotTimeOrReportCandidates() throws Exception {
		ReplayAnalysis analysis = analysisWithPuckAndGap();
		// Second slime reuses entityId=42 during [10s..14s] (while first is despawned in [8s..15s]).
		ReplayAnalysis.EntityTrack second = new ReplayAnalysis.EntityTrack();
		second.actorId = "minecraft:slime#42@2";
		second.entityId = 42;
		second.uuid = "puck-2-uuid";
		second.type = "minecraft:slime";
		second.living = true;
		second.firstSeenMs = 10_000;
		second.lastSeenMs = 14_000;
		second.movedBlocks = 10.0;
		second.presence.add(new int[]{10_000, 14_000});
		analysis.entityPaths.add(second);

		// Exact actor_id always resolves unambiguously.
		assertEquals("minecraft:slime#42", Actors.resolve(analysis, "minecraft:slime#42", null, null));
		assertEquals("minecraft:slime#42@2", Actors.resolve(analysis, "minecraft:slime#42@2", null, null));

		// Shot time overlapping only the first or only the second resolves cleanly.
		assertEquals("minecraft:slime#42", Actors.resolveEntityId(analysis, 42, 1_000L, 6_000L));
		assertEquals("minecraft:slime#42@2", Actors.resolveEntityId(analysis, 42, 10_500L, 13_500L));
		assertEquals("minecraft:slime#42@2", Actors.resolve(analysis, "#42", 10_500L, 13_500L));

		// Ambiguous without time range or when time range overlaps both -> clear error listing both candidates.
		ToolException noRange = assertThrows(ToolException.class, () -> Actors.resolveEntityId(analysis, 42));
		assertTrue(noRange.getMessage().contains("minecraft:slime#42") && noRange.getMessage().contains("minecraft:slime#42@2"),
				noRange.getMessage());
		ToolException bothOverlap = assertThrows(ToolException.class, () -> Actors.resolve(analysis, "#42", 0L, 18_000L));
		assertTrue(bothOverlap.getMessage().contains("minecraft:slime#42") && bothOverlap.getMessage().contains("minecraft:slime#42@2"),
				bothOverlap.getMessage());
	}
}
