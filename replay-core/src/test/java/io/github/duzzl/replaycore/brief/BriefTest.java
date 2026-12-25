package io.github.duzzl.replaycore.brief;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.duzzl.replaycore.analysis.EventCollector;
import io.github.duzzl.replaycore.analysis.ReplayAnalysis;
import io.github.duzzl.replaycore.analysis.SceneBuilder;
import io.github.duzzl.replaycore.check.Actors;
import io.github.duzzl.replaycore.check.ShotChecks;
import io.github.duzzl.replaycore.config.AnalysisConfig;
import io.github.duzzl.replaycore.control.ApprovalGate;
import io.github.duzzl.replaycore.control.Approvals;
import io.github.duzzl.replaycore.control.ContentHash;
import io.github.duzzl.replaycore.control.ControlMode;
import io.github.duzzl.replaycore.shots.CameraKey;
import io.github.duzzl.replaycore.shots.PathTools;
import io.github.duzzl.replaycore.shots.Plan;
import io.github.duzzl.replaycore.shots.Shot;
import io.github.duzzl.replaycore.shots.ShotMath;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BriefTest {
	static final String STEVE = "00000000-0000-0000-0000-000000000001";
	static final String ALEX = "00000000-0000-0000-0000-000000000002";

	@TempDir
	Path dir;

	private static BriefValidator.Result validate(String json) {
		return BriefValidator.validate(JsonParser.parseString(json).getAsJsonObject(), TestOutput.FIELDS);
	}

	private static Brief brief(String json) {
		BriefValidator.Result result = validate(json);
		assertTrue(result.ok(), result.errors()::toString);
		return result.brief();
	}

	// ---- validation ----

	@Test
	void presetDefaultsAreMergedAndOverridden() {
		Brief b = brief("{\"preset\":\"timelapse\",\"duration\":20,\"camera\":{\"orbit_degrees\":180}}");
		assertEquals(20.0, b.duration());
		assertEquals(180.0, b.orbitDegrees());
		assertEquals(15.0, b.heightOffset(), "nested defaults kept");
		assertEquals(6000L, b.fixedDaytime());
		assertEquals(List.of("hud", "chat", "nametags", "players"), b.hide());
		assertEquals(null, b.timeSpeed(), "auto");
		assertEquals(null, b.replayId(), "auto = open replay");
	}

	@Test
	void unknownFieldsListValidOnesAtEveryLevel() {
		BriefValidator.Result top = validate("{\"preset\":\"cinematic\",\"music\":\"epic\"}");
		assertFalse(top.ok());
		assertTrue(top.errors().getFirst().contains("Unknown field 'music'") && top.errors().getFirst().contains("duration"), top.errors().toString());
		BriefValidator.Result nested = validate("{\"preset\":\"cinematic\",\"focus\":{\"mood\":\"dark\"}}");
		assertTrue(nested.errors().stream().anyMatch(e -> e.contains("focus.mood") && e.contains("min_score")), nested.errors().toString());
		BriefValidator.Result replay = validate("{\"preset\":\"cinematic\",\"replays\":[{\"id\":\"auto\",\"speed\":2}]}");
		assertTrue(replay.errors().stream().anyMatch(e -> e.contains("replays[0].speed")), replay.errors().toString());
	}

	@Test
	void presetIsRequiredAndValuesAreChecked() {
		assertTrue(validate("{\"duration\":10}").errors().getFirst().contains("preset is required"));
		assertTrue(validate("{\"preset\":\"vlog\"}").errors().getFirst().contains("[timelapse, highlight_reel, cinematic, pvp_montage]"));
		List<String> errors = validate("""
				{"preset":"highlight_reel","render_preset":"youtube","output_path":"../escape","hide":["sky"],"fixed_daytime":30000,
				 "time_speed":5000,"pacing":"frantic","allowed_shots":["drone"]}
				""").errors();
		String all = String.join("\n", errors);
		assertTrue(all.contains("Valid values: default"), all);
		assertFalse(all.contains("mp4_custom"), all);
		assertTrue(all.contains("output_path"), all);
		assertTrue(all.contains("hide contains"), all);
		assertTrue(all.contains("fixed_daytime"), all);
		assertTrue(all.contains("time_speed"), all);
		assertTrue(all.contains("pacing"), all);
		assertTrue(all.contains("allowed_shots"), all);
	}

	@Test
	void theModDecidesWhichOutputFieldsExist() {
		Brief b = brief("""
				{"preset":"timelapse","render_preset":"default","codec":"h264","shine":0.5,"loud":false,
				 "width":1080,"height":1920,"fps":60,"bitrate_kbps":20000,"fov":80,"hide":["hud","sparks"]}
				""");
		assertEquals("default", b.renderPreset());
		assertEquals("h264", b.string("codec", null));
		assertEquals(Boolean.FALSE, b.bool("loud"));
		assertNull(b.integer("missing"));
		assertEquals(1080, b.width());
		assertEquals(1920, b.height());
		assertEquals(60, b.fps());
		assertEquals(20_000, b.bitrateKbps());
		assertEquals(80, b.fov());
		assertEquals(List.of("hud", "sparks"), b.hide());
		assertEquals(1, b.aspects().size());
		assertEquals(9.0 / 16, b.aspects().getFirst().ratio(), 1e-9);

		BriefValidator.Result other = validate("{\"preset\":\"cinematic\",\"render_distance\":12}");
		assertTrue(other.errors().getFirst().contains("Unknown field 'render_distance'") && other.errors().getFirst().contains("shine"),
				other.errors().toString());
	}

	@Test
	void outputFieldErrorsNameTheFieldAndItsRange() {
		String all = String.join("\n", validate("""
				{"preset":"cinematic","render_preset":"mp4_custom","width":0,"height":7.5,"fps":"many","bitrate_kbps":1.5,
				 "codec":7,"loud":"yes","shine":2,"fov":200}
				""").errors());
		for (String part : List.of("Valid values: default", "width must be an integer from 1 to 8000", "height must be an integer",
				"fps must be an integer", "bitrate_kbps must be an integer from 100 to 500000", "codec must be a string",
				"loud must be a boolean", "shine must be a number from 0 to 1", "fov must be an integer from 30 to 110")) {
			assertTrue(all.contains(part), part + " not in " + all);
		}
		assertTrue(validate("{\"preset\":\"cinematic\",\"width\":null,\"codec\":null,\"loud\":null,\"shine\":null,\"render_preset\":null}").ok(),
				"null keeps the replay mod's setting");
		for (int bitrate : new int[]{99, 500_001}) {
			assertTrue(validate("{\"preset\":\"cinematic\",\"bitrate_kbps\":" + bitrate + "}").errors()
					.contains("bitrate_kbps must be an integer from 100 to 500000"), "whole numbers outside the range: " + bitrate);
		}
	}

	@Test
	void nullsAndWrongTypesAreErrorsInsteadOfCrashesWhilePlanning() {
		String[][] cases = {
				{"\"slow_motion\":null", "slow_motion must be an object", "\"on\": []"},
				{"\"slow_motion\":false", "slow_motion must be an object", "factor"},
				{"\"slow_motion\":{\"factor\":null}", "slow_motion.factor must be a number from 0.05 to 1", ""},
				{"\"shot_length\":null", "shot_length must be an object", "min"},
				{"\"shot_length\":5", "shot_length must be an object", "max"},
				{"\"shot_length\":{\"min\":null}", "shot_length.min must be a number", ""},
				{"\"shot_length\":{\"max\":null}", "shot_length.max must be a number", ""},
				{"\"camera\":null", "camera must be an object", "orbit_radius"},
				{"\"camera\":\"orbit\"", "camera must be an object", ""},
				{"\"duration\":null", "duration must be a number from 1 to 3600", ""},
				{"\"focus\":null", "focus must be an object", ""},
				{"\"focus\":{\"mode\":\"top_scenes\",\"min_score\":null}", "focus.min_score must be a number", ""},
				{"\"focus\":{\"mode\":\"top_scenes\",\"max_scenes\":null}", "focus.max_scenes must be an integer", ""},
				{"\"focus\":{\"actors\":[null]}", "focus.actors must be", "player names"},
				{"\"focus\":{\"actors\":[{\"name\":\"Steve\"}]}", "focus.actors must be", ""},
		};
		for (String[] c : cases) {
			BriefValidator.Result result = validate("{\"preset\":\"pvp_montage\"," + c[0] + "}");
			assertFalse(result.ok(), c[0]);
			assertTrue(result.errors().stream().anyMatch(e -> e.contains(c[1]) && e.contains(c[2])), c[0] + " -> " + result.errors());
		}
		// null still means "leave it to the mod" where that is documented.
		assertTrue(validate("{\"preset\":\"cinematic\",\"fov\":null,\"fixed_daytime\":null,\"open_with\":null,\"width\":null}").ok());
		Brief auto = brief("{\"preset\":\"timelapse\",\"camera\":{\"orbit_degrees\":null,\"height_offset\":null}}");
		assertNull(auto.orbitDegrees());
		assertNull(auto.heightOffset());
	}

	@Test
	void fieldsOfOtherPresetsAreWarnings() {
		BriefValidator.Result result = validate("{\"preset\":\"timelapse\",\"slow_motion\":{\"on\":[\"kill\"],\"factor\":0.5,\"window\":[-1,1]}}");
		assertTrue(result.ok(), result.errors()::toString);
		assertTrue(result.warnings().getFirst().contains("slow_motion"), result.warnings().toString());
	}

	private static void assertWarns(String json, String... parts) {
		BriefValidator.Result result = validate(json);
		assertTrue(result.ok(), json + " -> " + result.errors());
		assertEquals(1, result.warnings().size(), json + " -> " + result.warnings());
		for (String part : parts) {
			assertTrue(result.warnings().getFirst().contains(part), json + " -> " + result.warnings());
		}
	}

	@Test
	void fieldsWithoutEffectAreNamed() {
		assertWarns("{\"preset\":\"cinematic\",\"pacing\":\"fast\"}", "'pacing' has no effect", "shot_length");
		assertWarns("{\"preset\":\"timelapse\",\"pacing\":\"fast\"}", "'pacing' has no effect", "time_speed");
		assertWarns("{\"preset\":\"highlight_reel\",\"camera_style\":\"static\"}", "'camera_style' has no effect", "allowed_shots");
		assertWarns("{\"preset\":\"timelapse\",\"camera_style\":\"dynamic\"}", "slow_orbit is used");
		assertWarns("{\"preset\":\"timelapse\",\"focus\":{\"mode\":\"scene_ids\",\"scene_ids\":[\"s1\"]}}", "focus.mode, focus.scene_ids", "largest build");
		assertWarns("{\"preset\":\"highlight_reel\",\"focus\":{\"actors\":[\"Steve\"]}}", "focus.actors has no effect with focus.mode top_scenes", "scene_type");
		assertWarns("{\"preset\":\"highlight_reel\",\"focus\":{\"mode\":\"scene_ids\",\"scene_ids\":[\"s1\"],\"max_scenes\":2}}", "focus.max_scenes has no effect");
		assertWarns("{\"preset\":\"pvp_montage\",\"focus\":{\"min_score\":0.9}}", "focus.min_score has no effect with focus.mode scene_type");
		assertWarns("{\"preset\":\"cinematic\",\"focus\":{\"mode\":\"largest_build_cluster\"}}", "top_scenes is used instead");
		assertWarns("{\"preset\":\"cinematic\",\"allowed_shots\":[\"orbit\",\"path\"]}", "[path]", "add_shot");
		assertWarns("{\"preset\":\"pvp_montage\",\"open_with\":\"establishing\"}", "'open_with' is ignored");

		// Used fields, defaults written out and the documented combinations are no reason to warn.
		for (String json : List.of(
				"{\"preset\":\"highlight_reel\",\"open_with\":\"establishing\",\"pacing\":\"fast\",\"camera_style\":\"mixed\"}",
				"{\"preset\":\"timelapse\",\"camera_style\":\"static\",\"focus\":{\"mode\":\"largest_build_cluster\",\"region\":\"auto\"}}",
				"{\"preset\":\"cinematic\",\"focus\":{\"mode\":\"scene_type\",\"types\":[\"building\"],\"actors\":[\"Steve\"],\"max_scenes\":2}}",
				"{\"preset\":\"pvp_montage\",\"focus\":{\"actors\":[\"Steve\"]},\"time_speed\":2}",
				"{\"preset\":\"pvp_montage\",\"focus\":{\"mode\":\"scene_ids\",\"scene_ids\":[\"s2\"],\"actors\":[\"Steve\"]}}")) {
			assertEquals(List.of(), validate(json).warnings(), json);
		}
		for (Presets.Preset preset : Presets.all().values()) {
			assertEquals(List.of(), BriefValidator.validate(preset.defaults(), TestOutput.FIELDS).warnings(), preset.name());
		}
	}

	@Test
	void focusRegionIsRejectedBecauseNoPresetCanUseIt() {
		for (String region : List.of("[0,64,0,10,70,10]", "\"spawn\"", "{\"x\":1}", "null")) {
			BriefValidator.Result result = validate("{\"preset\":\"timelapse\",\"focus\":{\"region\":" + region + "}}");
			assertFalse(result.ok(), region);
			assertTrue(result.errors().getFirst().contains("focus.region only supports \"auto\"")
					&& result.errors().getFirst().contains("add_shot"), result.errors().toString());
		}
	}

	@Test
	void severalReplaysNeedDistinctWorkingCopies() {
		assertTrue(validate("{\"preset\":\"cinematic\",\"duration\":20,\"replays\":[{\"id\":\"r1\"},{\"id\":\"r2\"}]}").ok());
		assertTrue(validate("{\"preset\":\"cinematic\",\"replays\":[{\"id\":\"auto\"},{\"id\":\"r2\"}]}").errors().stream()
				.anyMatch(e -> e.contains("\"auto\" is only allowed with one replay")));
		assertTrue(validate("{\"preset\":\"cinematic\",\"replays\":[{\"id\":\"r2\"},{\"id\":\"r2\"}]}").errors().stream()
				.anyMatch(e -> e.contains("listed twice")));
		assertTrue(validate("{\"preset\":\"cinematic\",\"duration\":2,\"replays\":[{\"id\":\"r1\"},{\"id\":\"r2\"},{\"id\":\"r3\"}]}")
				.errors().stream().anyMatch(e -> e.contains("at least 1 s per replay")));
		assertTrue(validate("{\"preset\":\"highlight_reel\",\"focus\":{\"mode\":\"scene_ids\",\"scene_ids\":[\"r1/s2\",\"s3\"]}}").ok());
		assertFalse(validate("{\"preset\":\"highlight_reel\",\"focus\":{\"mode\":\"scene_ids\",\"scene_ids\":[\"../s2\"]}}").ok());
	}

	@Test
	void durationRuleCountsAllClips() {
		String clips = "\"replays\":[{\"id\":\"r1\",\"time_range\":[0,40]},{\"id\":\"r2\",\"time_range\":[0,20]}]";
		assertTrue(validate("{\"preset\":\"highlight_reel\",\"duration\":30,\"time_speed\":2," + clips + "}").ok(), "60 s / 2 = 30 s");
		BriefValidator.Result tooLong = validate("{\"preset\":\"highlight_reel\",\"duration\":31,\"time_speed\":2," + clips + "}");
		assertTrue(tooLong.errors().getFirst().contains("at most 30.0 s"), tooLong.errors().toString());
	}

	@Test
	void clipBriefKeepsOnlyItsReplayAndScenes() {
		Brief b = brief("{\"preset\":\"highlight_reel\",\"duration\":20,\"replays\":[{\"id\":\"r1\",\"time_range\":[5,50]},{\"id\":\"r2\"}],"
				+ "\"focus\":{\"mode\":\"scene_ids\",\"scene_ids\":[\"r1/s2\",\"r2/s5\",\"s9\"]}}");
		assertEquals(2, b.clips().size());
		Brief second = b.forClip(1, 7.5);
		assertEquals("r2", second.replayId());
		assertEquals(null, second.timeRange());
		assertEquals(7.5, second.duration());
		assertEquals(List.of("s5", "s9"), second.focusSceneIds());
		assertEquals(List.of("s2", "s9"), b.forClip(0, 1).focusSceneIds());
		assertEquals(5.0, b.forClip(0, 1).timeRange()[0]);
	}

	@Test
	void durationCannotExceedSelectedReplayTime() {
		BriefValidator.Result result = validate("{\"preset\":\"highlight_reel\",\"duration\":60,\"time_speed\":2,"
				+ "\"replays\":[{\"id\":\"auto\",\"time_range\":[10,70]}]}");
		assertFalse(result.ok());
		assertTrue(result.errors().getFirst().contains("at most 30.0 s of video"), result.errors().toString());
		assertTrue(validate("{\"preset\":\"highlight_reel\",\"duration\":30,\"time_speed\":2,\"replays\":[{\"id\":\"auto\",\"time_range\":[10,70]}]}").ok());
	}

	@Test
	void briefRevisionGrowsOnlyOnChange() throws Exception {
		Path file = dir.resolve("brief.json");
		JsonObject a = JsonParser.parseString("{\"preset\":\"timelapse\"}").getAsJsonObject();
		assertEquals(1, BriefStore.save(file, a).revision());
		assertEquals(1, BriefStore.save(file, a.deepCopy()).revision());
		JsonObject b = JsonParser.parseString("{\"preset\":\"timelapse\",\"duration\":10}").getAsJsonObject();
		assertEquals(2, BriefStore.save(file, b).revision());
		assertEquals(2, BriefStore.load(file).revision());
		// An explicit null (e.g. fixed_daytime off) must survive the round trip and not count as a change.
		JsonObject c = JsonParser.parseString("{\"preset\":\"timelapse\",\"fixed_daytime\":null}").getAsJsonObject();
		assertEquals(3, BriefStore.save(file, c).revision());
		assertTrue(BriefStore.load(file).brief().has("fixed_daytime"));
		assertEquals(3, BriefStore.save(file, c.deepCopy()).revision());
	}

	// ---- synthetic analysis for planners ----

	/**
	 * 300 s replay: Steve builds at (0,64,0) from 10-60 s, walks east 100-150 s, fights Alex at (200,64,0) 200-205 s
	 * (Steve kills Alex at 204 s), chat at 250 s.
	 */
	static PresetPlanner.Context context() {
		EventCollector c = new EventCollector(0.5, 16, 30, EventCollector.Limits.DEFAULT);
		c.playerInfo(STEVE, "Steve");
		c.playerInfo(ALEX, "Alex");
		c.spawn(0, 1, STEVE, "minecraft:player", true, true, 0, 64, 0);
		for (int i = 0; i < 100; i++) {
			c.move(10_000 + i * 500, 1, (i % 3) * 0.5, 64, 0);
			c.blockChange(10_000 + i * 500, i % 6, 64 + i / 36, (i / 6) % 6, "minecraft:stone_bricks", false);
		}
		for (int t = 100_000; t <= 150_000; t += 500) {
			c.move(t, 1, (t - 100_000) / 250.0, 64, 0);
		}
		c.spawn(199_000, 2, ALEX, "minecraft:player", true, true, 202, 64, 0);
		for (int t = 199_500; t <= 210_000; t += 500) {
			c.move(t, 1, 200, 64, 0);
			c.move(t, 2, 202, 64, 0);
		}
		c.damage(201_000, 2, "minecraft:player_attack", 1);
		c.damage(203_000, 2, "minecraft:player_attack", 1);
		c.entityEvent(204_000, 2, 3);
		c.playerChat(250_000, STEVE, "gg");
		c.playerChat(252_000, ALEX, "gg wp");
		ReplayAnalysis analysis = c.finish(300_000, "26.3", 777, 0, "k");
		AnalysisConfig config = new AnalysisConfig();
		List<SceneBuilder.Scene> scenes = new SceneBuilder(config.eventWeights, config.sceneTypeWeights).build(analysis);
		return new PresetPlanner.Context(analysis, scenes, 300_000, Actors.paths(analysis));
	}

	private static List<CameraKey> keys(Shot shot, PresetPlanner.Context context) {
		return ShotMath.keys(shot, context.paths());
	}

	// ---- planners ----

	@Test
	void timelapseOrbitsTheLargestBuild() throws Exception {
		PresetPlanner.Context context = context();
		PresetPlanner.Result result = Presets.get("timelapse").planner().plan(brief("{\"preset\":\"timelapse\",\"duration\":10}"), context);
		assertEquals(1, result.shots().size());
		Shot shot = result.shots().getFirst();
		assertEquals("orbit", shot.type);
		assertEquals(90.0, shot.degrees);
		assertEquals(15.0, shot.height);
		assertTrue(Math.abs(shot.target[0] - 3) < 1 && Math.abs(shot.target[2] - 3) < 1, "centered on the build");
		assertEquals(10_000, shot.durationMs);
		assertTrue(shot.replayStartMs <= 10_000 && shot.replayEndMs >= 59_000, "auto range covers the build");
		assertTrue(result.notes().stream().anyMatch(n -> n.contains("Time speed")), result.notes().toString());
		keys(shot, context);
	}

	@Test
	void timelapseAutoRangeStaysInOneDimension() throws Exception {
		// 60 s: overworld 0-30 s around (0,64,0), Nether 30-50 s at (0,120,0), back in the overworld 50-60 s; no builds.
		EventCollector c = new EventCollector(0.5, 16, 30, EventCollector.Limits.DEFAULT);
		c.playerInfo(STEVE, "Steve");
		c.dimension(0, "minecraft:overworld");
		c.spawn(0, 1, STEVE, "minecraft:player", true, true, 0, 64, 0);
		for (int t = 500; t < 30_000; t += 500) {
			c.move(t, 1, (t / 500) % 4, 64, 0);
		}
		c.dimension(30_000, "minecraft:the_nether");
		c.spawn(30_050, 2, STEVE, "minecraft:player", true, true, 0, 120, 0);
		for (int t = 30_500; t < 50_000; t += 500) {
			c.move(t, 2, (t / 500) % 4, 120, 0);
		}
		c.dimension(50_000, "minecraft:overworld");
		c.spawn(50_050, 3, STEVE, "minecraft:player", true, true, 0, 64, 0);
		ReplayAnalysis analysis = c.finish(60_000, "26.4", 776, 0, "k");
		AnalysisConfig config = new AnalysisConfig();
		PresetPlanner.Context context = new PresetPlanner.Context(analysis,
				new SceneBuilder(config.eventWeights, config.sceneTypeWeights).build(analysis), 60_000,
				Actors.paths(analysis));

		assertEquals(3, PlannerSupport.dimensionSpans(analysis, 60_000).size());
		PresetPlanner.Result result = Presets.get("timelapse").planner().plan(brief("{\"preset\":\"timelapse\",\"duration\":5}"), context);
		Shot shot = result.shots().getFirst();
		assertEquals(1000, shot.replayStartMs);
		assertEquals(30_000, shot.replayEndMs, "the longest single-dimension part, not across the Nether trip");
		assertEquals(64, shot.target[1], 1, "centered on overworld positions only");
		assertTrue(result.notes().stream().anyMatch(n -> n.contains("narrowed to one dimension")), result.notes().toString());

		PresetPlanner.Result crossing = Presets.get("timelapse").planner().plan(
				brief("{\"preset\":\"timelapse\",\"duration\":5,\"replays\":[{\"id\":\"auto\",\"time_range\":[10,40]}]}"), context);
		assertTrue(crossing.notes().stream().anyMatch(n -> n.contains("crosses a dimension change")), crossing.notes().toString());
	}

	@Test
	void timelapseWarnsAboveTwoHundredTimes() throws Exception {
		PresetPlanner.Result result = Presets.get("timelapse").planner().plan(
				brief("{\"preset\":\"timelapse\",\"duration\":1,\"replays\":[{\"id\":\"auto\",\"time_range\":[0,290]}]}"), context());
		// The plan starts at 1 s at the earliest (PlannerSupport.MIN_START_MS), so 289 s remain.
		assertTrue(result.notes().stream().anyMatch(n -> n.startsWith("Warning: time speed 289x")), result.notes().toString());
		assertEquals(1000, result.shots().get(0).replayStartMs);
	}

	@Test
	void minimumStartNeverEmptiesAShortRange() throws Exception {
		long[] shortRange = PlannerSupport.range(brief("{\"preset\":\"timelapse\",\"duration\":1,\"replays\":[{\"id\":\"auto\",\"time_range\":[0,1.5]}]}"), context());
		assertEquals(0, shortRange[0]);
		assertEquals(1500, shortRange[1]);
		long[] later = PlannerSupport.range(brief("{\"preset\":\"timelapse\",\"duration\":1,\"replays\":[{\"id\":\"auto\",\"time_range\":[5,20]}]}"), context());
		assertEquals(5000, later[0]);
	}

	@Test
	void timelapseFallsBackToThePlayerAreaAndSaysSo() throws Exception {
		PresetPlanner.Context context = context();
		context.analysis().blockClusters.clear();
		PresetPlanner.Result result = Presets.get("timelapse").planner().plan(
				brief("{\"preset\":\"timelapse\",\"duration\":10,\"camera_style\":\"static\"}"), context);
		assertTrue(result.notes().stream().anyMatch(n -> n.contains("No building activity") && n.contains("Fallback")), result.notes().toString());
		assertEquals("static", result.shots().getFirst().type);
	}

	@Test
	void highlightReelIsChronologicalWithVariedShots() throws Exception {
		PresetPlanner.Context context = context();
		PresetPlanner.Result result = Presets.get("highlight_reel").planner().plan(
				brief("{\"preset\":\"highlight_reel\",\"duration\":20,\"focus\":{\"mode\":\"top_scenes\",\"min_score\":0,\"max_scenes\":8}}"), context);
		List<Shot> shots = result.shots();
		assertTrue(shots.size() >= 3, result.notes().toString());
		for (int i = 1; i < shots.size(); i++) {
			assertNotEquals(shots.get(i - 1).type, shots.get(i).type, "never the same type twice in a row");
			assertTrue(shots.get(i).replayStartMs >= shots.get(i - 1).replayEndMs, "chronological, no overlap");
		}
		for (Shot shot : shots) {
			assertTrue(shot.durationMs >= 3000 - 1 && shot.durationMs <= 8000 + 1, shot.durationMs + " ms");
			assertTrue(Set.of("follow", "over_shoulder", "orbit", "static").contains(shot.type), shot.type);
			keys(shot, context);
		}
	}

	@Test
	void cinematicOpensWithEstablishingAndMovesSlowly() throws Exception {
		PresetPlanner.Context context = context();
		PresetPlanner.Result result = Presets.get("cinematic").planner().plan(
				brief("{\"preset\":\"cinematic\",\"duration\":40,\"focus\":{\"mode\":\"top_scenes\",\"min_score\":0}}"), context);
		assertEquals("establishing", result.shots().getFirst().type);
		for (Shot shot : result.shots()) {
			if (!"follow".equals(shot.type)) {
				assertTrue(PathTools.maxSpeed(keys(shot, context)) <= 4.3, shot.type + " too fast: " + PathTools.maxSpeed(keys(shot, context)));
			}
		}
	}

	@Test
	void pvpMontageUsesCombatAndSlowMotionAroundKills() throws Exception {
		PresetPlanner.Context context = context();
		PresetPlanner.Result result = Presets.get("pvp_montage").planner().plan(brief("{\"preset\":\"pvp_montage\"}"), context);
		List<Shot> shots = result.shots();
		assertFalse(shots.isEmpty());
		Shot slow = shots.stream().filter(s -> s.speed() < 0.5).findFirst().orElseThrow();
		assertEquals(202_500, slow.replayStartMs, "1.5 s before the kill");
		assertEquals(205_000, slow.replayEndMs, "1 s after the kill");
		assertEquals(Math.round(2500 / 0.3), slow.durationMs);
		assertEquals(STEVE, slow.actor, "follows the killer");
		for (Shot shot : shots) {
			assertTrue(shot.replayStartMs >= 190_000 && shot.replayEndMs <= 210_000, "only the combat scene");
		}
	}

	@Test
	void shotsStayInsideTheTimeRange() throws Exception {
		PresetPlanner.Context context = context();
		// The combat scene is 201-204 s with its kill at 204 s; only 201-203 s are selected.
		for (String preset : List.of("pvp_montage", "highlight_reel", "cinematic")) {
			String focus = "pvp_montage".equals(preset) ? "" : ",\"focus\":{\"mode\":\"scene_type\",\"types\":[\"combat\"]}";
			PresetPlanner.Result result = Presets.get(preset).planner().plan(brief("{\"preset\":\"" + preset
					+ "\",\"duration\":10,\"replays\":[{\"id\":\"auto\",\"time_range\":[190,203]}]" + focus + "}"), context);
			assertFalse(result.shots().isEmpty(), preset);
			for (Shot shot : result.shots()) {
				assertTrue(shot.replayStartMs >= 190_000 && shot.replayEndMs <= 203_000,
						preset + ": " + shot.replayStartMs + "-" + shot.replayEndMs);
				assertEquals(1, shot.speed(), 0.01, preset + ": no slow motion for a kill outside the range");
			}
		}

		// The kill is inside, the end of its slow motion window (1 s after it) is not.
		PresetPlanner.Result cut = Presets.get("pvp_montage").planner().plan(brief(
				"{\"preset\":\"pvp_montage\",\"duration\":10,\"replays\":[{\"id\":\"auto\",\"time_range\":[190,204.5]}]}"), context);
		Shot slow = cut.shots().stream().filter(s -> s.speed() < 0.5).findFirst().orElseThrow();
		assertEquals(202_500, slow.replayStartMs);
		assertEquals(204_500, slow.replayEndMs);
	}

	@Test
	void focusTimeUsesOnlyThePartOfTheSceneInTheRange() {
		PresetPlanner.Context context = context();
		SceneBuilder.Scene combat = context.scenes().stream().filter(s -> "combat".equals(s.type())).findFirst().orElseThrow();
		assertEquals(204_000, PlannerSupport.focusTime(combat, context.analysis(), new long[]{0, 300_000}));
		assertEquals(201_000, PlannerSupport.focusTime(combat, context.analysis(), new long[]{0, 202_000}), "the damage before the kill");
		assertEquals(202_000, PlannerSupport.focusTime(combat, context.analysis(), new long[]{201_500, 202_500}), "no event: the middle");
	}

	@Test
	void pvpMontageUsesTimeSpeedOutsideSlowMotion() throws Exception {
		PresetPlanner.Context context = context();
		List<Shot> shots = Presets.get("pvp_montage").planner().plan(brief("{\"preset\":\"pvp_montage\",\"time_speed\":2}"), context).shots();
		assertEquals(2, shots.size());
		Shot pre = shots.getFirst();
		assertEquals(2.0, pre.speed(), 0.01);
		assertEquals(202_500, pre.replayEndMs, "ends where the slow motion starts");
		assertEquals(190_500, pre.replayStartMs, "6 s of video (shot_length.max) at 2x");
		assertEquals(6000, pre.durationMs);
		assertEquals(0.3, shots.getLast().speed(), 0.01, "slow motion keeps its own factor");

		// Without slow motion the only shot runs at time_speed; at 1x nothing changes.
		Shot fast = Presets.get("pvp_montage").planner().plan(brief("{\"preset\":\"pvp_montage\",\"time_speed\":0.5,"
				+ "\"slow_motion\":{\"on\":[]}}"), context).shots().getFirst();
		assertEquals(0.5, fast.speed(), 0.01);
		assertEquals(6000, fast.durationMs);
		Shot normal = Presets.get("pvp_montage").planner().plan(brief("{\"preset\":\"pvp_montage\",\"slow_motion\":{\"on\":[]}}"), context)
				.shots().getFirst();
		assertEquals(1.0, normal.speed(), 0.01);
		assertEquals(3000, normal.durationMs, "the scene is 3 s long");
	}

	@Test
	void slowMotionWorksForEveryListedEvent() throws Exception {
		PresetPlanner.Context context = context();
		// The death at 204 s belongs to the kill, but is asked for on its own here.
		List<Shot> death = Presets.get("pvp_montage").planner().plan(brief("{\"preset\":\"pvp_montage\",\"slow_motion\":{\"on\":[\"death\"]}}"), context).shots();
		assertTrue(death.stream().anyMatch(s -> s.speed() < 0.5 && s.replayStartMs == 202_500), "slow motion around the death");
		List<Shot> both = Presets.get("pvp_montage").planner().plan(brief("{\"preset\":\"pvp_montage\",\"slow_motion\":{\"on\":[\"death\",\"kill\"]}}"), context).shots();
		assertEquals(STEVE, both.getLast().actor, "the kill names the killer to follow");
	}

	@Test
	void pvpMontageWithUnknownActorsReturnsAlternatives() {
		PresetPlanner.NoMatchException e = assertThrows(PresetPlanner.NoMatchException.class, () -> Presets.get("pvp_montage").planner()
				.plan(brief("{\"preset\":\"pvp_montage\",\"focus\":{\"actors\":[\"Notch\"]}}"), context()));
		assertFalse(e.alternatives().isEmpty(), "closest alternatives instead of an empty plan");
	}

	// ---- approvals ----

	private static ApprovalGate.ShotRevision shot(String id, int revision) {
		return new ApprovalGate.ShotRevision(id, revision, "hash-" + id + "-" + revision);
	}

	private static void approve(Approvals approvals, String replayId, ApprovalGate.ShotRevision shot) {
		approvals.shots.put(Approvals.shotKey(replayId, shot.id()), shot.revision());
		approvals.shotHashes.put(Approvals.shotKey(replayId, shot.id()), shot.hash());
	}

	private static void approve(Approvals approvals, ApprovalGate.BriefState brief) {
		approvals.briefRevision = brief.revision();
		approvals.briefHash = brief.hash();
	}

	@Test
	void approvalGateEnforcesModesAndRevisions() {
		Approvals approvals = new Approvals();
		List<ApprovalGate.ShotRevision> shots = List.of(shot("sh1", 1), shot("sh2", 3));
		ApprovalGate.BriefState brief = new ApprovalGate.BriefState(2, "brief-2");

		assertTrue(ApprovalGate.check(ControlMode.AUTONOMOUS, null, List.of(), "r1", approvals).isEmpty());
		assertFalse(ApprovalGate.check(ControlMode.CONFIRM_BRIEF, brief, shots, "r1", approvals).isEmpty());
		approve(approvals, new ApprovalGate.BriefState(1, "brief-1"));
		assertFalse(ApprovalGate.check(ControlMode.CONFIRM_BRIEF, brief, shots, "r1", approvals).isEmpty(), "stale brief approval");
		approve(approvals, brief);
		assertTrue(ApprovalGate.check(ControlMode.CONFIRM_BRIEF, brief, shots, "r1", approvals).isEmpty());
		assertFalse(ApprovalGate.check(ControlMode.CONFIRM_BRIEF, brief, List.of(), "r1", approvals).isEmpty(), "raw keyframes only in autonomous");

		assertFalse(ApprovalGate.check(ControlMode.CONFIRM_SHOTS, brief, shots, "r1", approvals).isEmpty());
		approve(approvals, "r1", shot("sh1", 1));
		approve(approvals, "r1", shot("sh2", 2));
		List<String> stale = ApprovalGate.check(ControlMode.CONFIRM_SHOTS, brief, shots, "r1", approvals);
		assertEquals(1, stale.size());
		assertTrue(stale.getFirst().contains("sh2 (revision 3, approved 2)"), stale.toString());
		approve(approvals, "r1", shot("sh2", 3));
		assertTrue(ApprovalGate.check(ControlMode.CONFIRM_SHOTS, brief, shots, "r1", approvals).isEmpty());
		assertFalse(ApprovalGate.check(ControlMode.CONFIRM_SHOTS, brief, shots, "r2", approvals).isEmpty(), "approvals are per working copy");
		approve(approvals, new ApprovalGate.BriefState(1, "brief-1"));
		assertFalse(ApprovalGate.check(ControlMode.CONFIRM_SHOTS, brief, shots, "r1", approvals).isEmpty(), "brief settings must be approved too");
	}

	@Test
	void approvalsAreBoundToContentNotOnlyToRevisions() {
		Approvals approvals = new Approvals();
		ApprovalGate.BriefState brief = new ApprovalGate.BriefState(1, "brief-a");
		approve(approvals, brief);
		approve(approvals, "r1", shot("sh1", 1));
		List<ApprovalGate.ShotRevision> shots = List.of(shot("sh1", 1));
		assertTrue(ApprovalGate.check(ControlMode.CONFIRM_SHOTS, brief, shots, "r1", approvals).isEmpty());

		// Same revision numbers, other content: a shot changed without a revision bump, or a deleted plan file
		// restarted the IDs at sh1 revision 1, or a deleted brief.json restarted at revision 1.
		List<String> changedShot = ApprovalGate.check(ControlMode.CONFIRM_SHOTS, brief,
				List.of(new ApprovalGate.ShotRevision("sh1", 1, "other")), "r1", approvals);
		assertEquals(1, changedShot.size());
		assertTrue(changedShot.getFirst().contains("sh1 (revision 1, it or its smooth transition to a neighbouring shot changed after the approval)"),
				changedShot.toString());
		List<String> changedBrief = ApprovalGate.check(ControlMode.CONFIRM_BRIEF, new ApprovalGate.BriefState(1, "brief-b"), shots, "r1", approvals);
		assertEquals(1, changedBrief.size());
		assertTrue(changedBrief.getFirst().contains("changed after the approval"), changedBrief.toString());

		// approvals.json written before hashes existed: nothing counts as approved.
		approvals.briefHash = null;
		approvals.shotHashes.clear();
		assertEquals(2, ApprovalGate.check(ControlMode.CONFIRM_SHOTS, brief, shots, "r1", approvals).size());
	}

	@Test
	void shotContentHashCoversEverythingThatRenders() {
		Shot a = new Shot();
		a.id = "sh1";
		a.revision = 1;
		a.type = "orbit";
		a.target = new double[]{10.5, 64, 20.5};
		a.bounds = new int[]{0, 60, 10, 21, 70, 31};
		a.keys = new ArrayList<>(List.of(new CameraKey(0, 1, 2, 3, 0, 0, 0)));
		String hash = ContentHash.of(Plan.content(a));

		a.revision = 7;
		a.warnings = List.of("w");
		a.problems = List.of("p");
		assertEquals(hash, ContentHash.of(Plan.content(a)), "revision, warnings and problems do not change what renders");
		a.bounds = null;
		assertNotEquals(hash, ContentHash.of(Plan.content(a)), "bounds change the orbit radius");
		a.bounds = new int[]{0, 60, 10, 21, 70, 31};
		a.keys = new ArrayList<>(List.of(new CameraKey(0, 1, 2, 4, 0, 0, 0)));
		assertNotEquals(hash, ContentHash.of(Plan.content(a)), "camera keys");

		com.google.gson.JsonObject x = com.google.gson.JsonParser.parseString("{\"a\":1,\"b\":[1,{\"c\":2,\"d\":3}]}").getAsJsonObject();
		com.google.gson.JsonObject y = com.google.gson.JsonParser.parseString("{\"b\":[1,{\"d\":3,\"c\":2}],\"a\":1}").getAsJsonObject();
		assertEquals(ContentHash.of(x), ContentHash.of(y), "key order does not matter");
	}

	@Test
	void newBriefNeverReusesAnApprovedRevision(@TempDir Path dir) throws Exception {
		Path file = dir.resolve("brief.json");
		com.google.gson.JsonObject brief = com.google.gson.JsonParser.parseString("{\"preset\":\"timelapse\"}").getAsJsonObject();
		assertEquals(4, BriefStore.save(file, brief, 4).revision(), "brief.json was deleted after revision 3 was approved");
		assertEquals(4, BriefStore.save(file, brief, 9).revision(), "an existing brief keeps counting from its own revision");
	}

	@Test
	void approvalsKeepTheLastBriefRevisionAndLoadOldFiles(@TempDir Path dir) throws Exception {
		Path file = dir.resolve("approvals.json");
		// Written before last_brief_revision existed.
		java.nio.file.Files.writeString(file, "{\"brief_revision\":7,\"brief_hash\":\"h\",\"shots\":{\"r1/sh1\":2},\"log\":[]}");
		Approvals approvals = Approvals.load(file);
		assertNull(approvals.lastBriefRevision);
		assertEquals(2, approvals.shots.get("r1/sh1"));
		assertEquals(8, approvals.nextBriefRevision());

		approvals.withdrawBrief();
		approvals.save(file);
		Approvals loaded = Approvals.load(file);
		assertNull(loaded.briefRevision);
		assertNull(loaded.briefHash);
		assertEquals(7, loaded.lastBriefRevision);
		assertEquals(8, loaded.nextBriefRevision());
		loaded.noteBriefRevision(3);
		assertEquals(7, loaded.lastBriefRevision, "never goes down");
		assertEquals(1, new Approvals().nextBriefRevision());
	}

	// ---- several replays ----

	@Test
	void durationIsSplitBySelectedReplayTime() throws Exception {
		Brief b = brief("{\"preset\":\"timelapse\",\"duration\":30,\"replays\":[{\"id\":\"r1\",\"time_range\":[0,100]},"
				+ "{\"id\":\"r2\",\"time_range\":[0,201]}]}");
		ClipPlanner.Result result = ClipPlanner.plan(b, List.of(new ClipPlanner.ClipInput("r1", context()),
				new ClipPlanner.ClipInput("r2", context())));
		assertEquals(2, result.clips().size());
		ClipPlanner.ClipPlan first = result.clips().get(0);
		ClipPlanner.ClipPlan second = result.clips().get(1);
		// 99 s and 200 s of replay (both start at 1 s): 9.9 s and the remaining 20.1 s of video
		assertEquals(9.9, first.durationSeconds(), 1e-9);
		assertEquals(30.0, first.durationSeconds() + second.durationSeconds(), 1e-9);
		assertEquals("r1", first.replayId());
		long shotMs = second.shots().stream().mapToLong(s -> s.durationMs).sum();
		assertEquals(20_100, shotMs, 100);
		assertTrue(result.notes().getFirst().startsWith("Duration split by selected replay time"), result.notes().toString());
	}

	@Test
	void clipsWithoutMatchesAreLeftOut() throws Exception {
		String focus = "\"focus\":{\"mode\":\"scene_type\",\"types\":[\"combat\"]}";
		Brief b = brief("{\"preset\":\"highlight_reel\",\"duration\":12," + focus + ",\"replays\":[{\"id\":\"r1\",\"time_range\":[0,90]},"
				+ "{\"id\":\"r2\",\"time_range\":[150,300]}]}");
		ClipPlanner.Result result = ClipPlanner.plan(b, List.of(new ClipPlanner.ClipInput("r1", context()),
				new ClipPlanner.ClipInput("r2", context())));
		assertEquals(1, result.clips().size());
		assertEquals("r2", result.clips().getFirst().replayId());
		assertEquals(12.0, result.clips().getFirst().durationSeconds(), 1e-9, "the left-out share goes to the others");
		assertTrue(result.notes().stream().anyMatch(n -> n.startsWith("r1 was left out")), result.notes().toString());

		Brief none = brief("{\"preset\":\"highlight_reel\",\"duration\":12," + focus + ",\"replays\":[{\"id\":\"r1\",\"time_range\":[0,90]},"
				+ "{\"id\":\"r2\",\"time_range\":[90,150]}]}");
		ClipPlanner.NoMatchException e = assertThrows(ClipPlanner.NoMatchException.class, () -> ClipPlanner.plan(none,
				List.of(new ClipPlanner.ClipInput("r1", context()), new ClipPlanner.ClipInput("r2", context()))));
		assertEquals(Set.of("r1", "r2"), e.alternatives().keySet());
	}

	@Test
	void approvalGateChecksEveryClip() {
		Approvals approvals = new Approvals();
		ApprovalGate.BriefState brief = new ApprovalGate.BriefState(4, "brief-4");
		approve(approvals, brief);
		java.util.Map<String, List<ApprovalGate.ShotRevision>> clips = new java.util.LinkedHashMap<>();
		clips.put("r1", List.of(shot("sh1", 1)));
		clips.put("r2", List.of(shot("sh1", 2)));
		assertTrue(ApprovalGate.check(ControlMode.CONFIRM_BRIEF, brief, clips, approvals).isEmpty());
		approve(approvals, "r1", shot("sh1", 1));
		List<String> missing = ApprovalGate.check(ControlMode.CONFIRM_SHOTS, brief, clips, approvals);
		assertEquals(1, missing.size());
		assertTrue(missing.getFirst().contains("r2/sh1 (revision 2)") && !missing.getFirst().contains("r1/"), missing.toString());
		approve(approvals, "r2", shot("sh1", 2));
		assertTrue(ApprovalGate.check(ControlMode.CONFIRM_SHOTS, brief, clips, approvals).isEmpty());
		clips.put("r3", List.of());
		assertTrue(ApprovalGate.check(ControlMode.CONFIRM_SHOTS, brief, clips, approvals).getFirst().contains("no shot plan for r3"));
	}

	@Test
	void plannedShotsPassTheShotChecks() throws Exception {
		Shot ok = new Shot();
		ok.type = "orbit";
		ok.replayStartMs = 0;
		ok.replayEndMs = 3_600_000;
		ok.durationMs = 3_000;
		ok.target = new double[]{0, 64, 0};
		ShotChecks.validatePlanned(ok, 3_600_000);

		Shot far = new Shot();
		far.type = "orbit";
		far.replayEndMs = 1000;
		far.durationMs = 1000;
		far.target = new double[]{0, 1e12, 0};
		assertThrows(io.github.duzzl.mcpcore.tools.ToolException.class,
				() -> ShotChecks.validatePlanned(far, 0));

		Shot endless = new Shot();
		endless.type = "follow";
		endless.replayEndMs = 1_000_000;
		endless.durationMs = 20_000_000;
		endless.target = new double[]{0, 64, 0};
		assertThrows(io.github.duzzl.mcpcore.tools.ToolException.class,
				() -> ShotChecks.validatePlanned(endless, 0), "a slow-motion shot hours long");

		Shot late = new Shot();
		late.type = "orbit";
		late.replayStartMs = 5000;
		late.replayEndMs = 9000;
		late.durationMs = 4000;
		late.target = new double[]{0, 64, 0};
		assertThrows(io.github.duzzl.mcpcore.tools.ToolException.class,
				() -> ShotChecks.validatePlanned(late, 8000));
	}

	@Test
	void timelapseSpeedWarningsAreContextDependent() throws Exception {
		// Build present + moving orbit at 40x (> 30x moving build threshold) -> warns
		PresetPlanner.Result movingBuild = Presets.get("timelapse").planner().plan(
				brief("{\"preset\":\"timelapse\",\"duration\":5,\"replays\":[{\"id\":\"auto\",\"time_range\":[0,201]}]}"), context());
		assertTrue(movingBuild.notes().stream().anyMatch(n -> n.startsWith("Warning: time speed 40x") && n.contains("MOTION_SICKNESS_RISK")),
				movingBuild.notes().toString());

		// Same 40x with static camera on a build (< 60x static build threshold) -> no speed warning
		PresetPlanner.Result staticBuild = Presets.get("timelapse").planner().plan(
				brief("{\"preset\":\"timelapse\",\"duration\":5,\"camera_style\":\"static\",\"replays\":[{\"id\":\"auto\",\"time_range\":[0,201]}]}"), context());
		assertFalse(staticBuild.notes().stream().anyMatch(n -> n.startsWith("Warning: time speed")),
				staticBuild.notes().toString());

		// Non-build moving orbit at 12x (> 8x moving non-build threshold) -> warns with MOTION_SICKNESS_RISK
		PresetPlanner.Context noBuild = context();
		noBuild.analysis().blockClusters.clear();
		PresetPlanner.Result movingNonBuild = Presets.get("timelapse").planner().plan(
				brief("{\"preset\":\"timelapse\",\"duration\":5,\"replays\":[{\"id\":\"auto\",\"time_range\":[0,61]}]}"), noBuild);
		assertTrue(movingNonBuild.notes().stream().anyMatch(n -> n.startsWith("Warning: time speed 12x") && n.contains("MOTION_SICKNESS_RISK")),
				movingNonBuild.notes().toString());
	}

	@Test
	void plannersAdjustDistanceForPortraitAspectAndTallBuilds() throws Exception {
		PresetPlanner.Context ctx = context();
		// Enlarge the build cluster so it is a wide 20x12x16 build.
		ReplayAnalysis.BlockCluster build = ctx.analysis().blockClusters.getFirst();
		build.minX = 0;
		build.maxX = 19;
		build.minY = 64;
		build.maxY = 75;
		build.minZ = 0;
		build.maxZ = 15;

		PresetPlanner.Result landscape = Presets.get("timelapse").planner().plan(
				brief("{\"preset\":\"timelapse\",\"duration\":10,\"width\":1920,\"height\":1080}"), ctx);
		PresetPlanner.Result portrait = Presets.get("timelapse").planner().plan(
				brief("{\"preset\":\"timelapse\",\"duration\":10,\"width\":1080,\"height\":1920}"), ctx);
		assertTrue(portrait.shots().getFirst().radius > landscape.shots().getFirst().radius * 1.4,
				"portrait timelapse radius (" + portrait.shots().getFirst().radius + ") should exceed landscape ("
						+ landscape.shots().getFirst().radius + ")");

		// Narrower FOV also pushes the camera back.
		PresetPlanner.Result narrowFov = Presets.get("timelapse").planner().plan(
				brief("{\"preset\":\"timelapse\",\"duration\":10,\"width\":1920,\"height\":1080,\"fov\":45}"), ctx);
		assertTrue(narrowFov.shots().getFirst().radius > landscape.shots().getFirst().radius * 1.2);
	}
}
