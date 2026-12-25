package io.github.duzzl.replaycore.shots;

import io.github.duzzl.replaycore.spatial.CameraFraming;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShotsTest {
	@TempDir
	Path dir;

	static Shot shot(String type, long replayStart, long replayEnd, long duration) {
		Shot shot = new Shot();
		shot.type = type;
		shot.replayStartMs = replayStart;
		shot.replayEndMs = replayEnd;
		shot.durationMs = duration;
		return shot;
	}

	/** Actor walking east (+x) at 4 blocks/s from x=0 between replay 0 and 10 s, standing still afterwards. */
	static final ShotMath.ActorPaths WALKER = new ShotMath.ActorPaths() {
		@Override
		public double[] at(String actor, long replayMs) {
			double t = Math.min(replayMs, 10_000) / 1000.0;
			return new double[]{4 * t, 64, 0};
		}

		@Override
		public Double heading(String actor, long replayMs) {
			return replayMs < 10_000 ? -90.0 : null;
		}
	};

	private static double distance(CameraKey key, double[] p) {
		return Math.sqrt(Math.pow(key.x() - p[0], 2) + Math.pow(key.y() - p[1], 2) + Math.pow(key.z() - p[2], 2));
	}

	// ---- shot math ----

	@Test
	void staticShotLooksAtTarget() {
		Shot s = shot("static", 0, 5000, 5000);
		s.position = new double[]{0, 70, -10};
		s.target = new double[]{0, 64, 0};
		List<CameraKey> keys = ShotMath.keys(s, WALKER);
		assertEquals(2, keys.size());
		assertEquals(5000, keys.get(1).timeMs());
		assertEquals(0f, keys.getFirst().yaw(), "camera north of target looks south");
		assertTrue(keys.getFirst().pitch() > 0);
	}

	@Test
	void orbitStaysOnCircleAndLooksAtTarget() {
		Shot s = shot("orbit", 0, 10_000, 10_000);
		s.target = new double[]{100, 64, 100};
		s.radius = 20.0;
		s.height = 5.0;
		s.degrees = 180.0;
		List<CameraKey> keys = ShotMath.keys(s, WALKER);
		assertTrue(keys.size() >= 21, "dense enough: <= 0.5 s and <= 15 degrees per key");
		for (CameraKey key : keys) {
			assertEquals(20.0, Math.hypot(key.x() - 100, key.z() - 100), 0.01);
			assertEquals(69.0, key.y(), 0.01);
		}
		// start angle 0: camera south of the target, looking north
		assertEquals(120.0, keys.getFirst().z(), 0.01);
		assertEquals(180f, Math.abs(keys.getFirst().yaw()));
		// after 180 degrees clockwise the camera is north of the target looking south
		assertEquals(80.0, keys.getLast().z(), 0.01);
		for (int i = 1; i < keys.size(); i++) {
			assertTrue(Math.abs(keys.get(i).yaw() - keys.get(i - 1).yaw()) < 180, "yaw is unwrapped");
		}
	}

	@Test
	void establishingDescendsAndIsWide() {
		Shot s = shot("establishing", 0, 8000, 8000);
		s.target = new double[]{0, 64, 0};
		s.bounds = new int[]{-10, 60, -10, 10, 70, 10};
		List<CameraKey> keys = ShotMath.keys(s, WALKER);
		assertTrue(keys.getFirst().y() > keys.getLast().y());
		assertTrue(distance(keys.getFirst(), s.target) >= 32);
	}

	@Test
	void dollyMovesLinearly() {
		Shot s = shot("dolly", 0, 4000, 4000);
		s.from = new double[]{0, 70, 0};
		s.to = new double[]{40, 70, 0};
		s.lookAt = new double[]{20, 64, 20};
		List<CameraKey> keys = ShotMath.keys(s, WALKER);
		assertEquals(0.0, keys.getFirst().x());
		assertEquals(40.0, keys.getLast().x());
		assertEquals(10.0, PathTools.maxSpeed(keys), 0.01);
	}

	@Test
	void followStaysBehindTheActor() {
		Shot s = shot("follow", 2000, 6000, 4000);
		s.actor = "a";
		s.distance = 6.0;
		List<CameraKey> keys = ShotMath.keys(s, WALKER);
		for (CameraKey key : keys) {
			long replay = 2000 + key.timeMs();
			double actorX = 4 * replay / 1000.0;
			assertTrue(key.x() < actorX, "camera behind (west of) the actor walking east");
			assertEquals(-90f, key.yaw(), 5f, "looking east");
		}
		assertTrue(s.warnings.isEmpty());
	}

	@Test
	void followOfStillActorWarnsAndUsesStartAngle() {
		Shot s = shot("follow", 12_000, 15_000, 3000);
		s.actor = "a";
		s.startAngle = 0.0;
		List<CameraKey> keys = ShotMath.keys(s, WALKER);
		assertFalse(s.warnings.isEmpty());
		assertTrue(keys.getFirst().z() < 0, "start_angle 0 = facing south, so the camera is north of the actor");
	}

	@Test
	void stillActorFacesTheWayItWalkedBefore() {
		for (String type : List.of("follow", "over_shoulder")) {
			Shot s = shot(type, 30_000, 33_000, 3000);
			s.actor = "a";
			List<CameraKey> keys = ShotMath.keys(s, WALKER);
			assertTrue(keys.getFirst().x() < 40, type + ": walked east until 10 s, so the camera is west of the actor");
			assertFalse(s.warnings.isEmpty());
		}
	}

	@Test
	void actorThatStartsToWalkDuringTheShotIsSeenFromBehindAllAlong() {
		ShotMath.ActorPaths starter = new ShotMath.ActorPaths() {
			@Override
			public double[] at(String actor, long replayMs) {
				return new double[]{4 * Math.max(0, replayMs - 2000) / 1000.0, 64, 0};
			}

			@Override
			public Double heading(String actor, long replayMs) {
				return replayMs >= 2000 ? -90.0 : null;
			}
		};
		Shot s = shot("follow", 0, 4000, 4000);
		s.actor = "a";
		for (CameraKey key : ShotMath.keys(s, starter)) {
			assertEquals(-90f, key.yaw(), 5f, "no turn from south to east at the first step");
		}
	}

	@Test
	void overShoulderSides() {
		Shot right = shot("over_shoulder", 2000, 4000, 2000);
		right.actor = "a";
		Shot left = shot("over_shoulder", 2000, 4000, 2000);
		left.actor = "a";
		left.side = "left";
		// walking east: right hand is south (+z)
		assertTrue(ShotMath.keys(right, WALKER).getFirst().z() > 0);
		assertTrue(ShotMath.keys(left, WALKER).getFirst().z() < 0);
	}

	@Test
	void missingInputsAreClearErrors() {
		assertThrows(IllegalArgumentException.class, () -> ShotMath.keys(shot("static", 0, 1000, 1000), WALKER));
		assertThrows(IllegalArgumentException.class, () -> ShotMath.keys(shot("follow", 0, 1000, 1000), WALKER));
		ShotMath.ActorPaths absent = new ShotMath.ActorPaths() {
			public double[] at(String actor, long replayMs) {
				return null;
			}

			public Double heading(String actor, long replayMs) {
				return null;
			}
		};
		Shot follow = shot("follow", 0, 1000, 1000);
		follow.actor = "a";
		IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> ShotMath.keys(follow, absent));
		assertTrue(e.getMessage().contains("no recorded position"));
	}

	// ---- path tools ----

	@Test
	void yawUnwrapAndSmoothing() {
		List<CameraKey> keys = PathTools.unwrapYaw(List.of(new CameraKey(0, 0, 0, 0, 170, 0, 0), new CameraKey(1, 0, 0, 0, -170, 0, 0),
				new CameraKey(2, 0, 0, 0, -10, 0, 0)));
		assertEquals(List.of(170f, 190f, 350f), keys.stream().map(CameraKey::yaw).toList());
		List<double[]> smooth = PathTools.smooth(List.of(new double[]{0}, new double[]{10}, new double[]{0}), 1);
		assertEquals(0.0, smooth.get(0)[0], "the ends stay where they are");
		assertEquals(10 / 3.0, smooth.get(1)[0], 1e-9);
		assertEquals(0.0, smooth.get(2)[0]);
	}

	@Test
	void followKeepsItsDistanceFromTheFirstFrameOn() {
		Shot s = shot("follow", 2000, 6000, 4000);
		s.actor = "a";
		s.distance = 6.0;
		List<CameraKey> keys = ShotMath.keys(s, WALKER);
		for (CameraKey key : keys) {
			double actorX = 4 * (2000 + key.timeMs()) / 1000.0;
			// A one-sided average at the ends used to start the camera 2 blocks too close and let it fall back.
			assertEquals(6.0, actorX - key.x(), 1e-6, "distance behind the actor at " + key.timeMs() + " ms");
		}
	}

	// ---- plan compiler ----

	private static Shot keyed(String id, long replayStart, long replayEnd, long duration, String transition) {
		Shot s = shot("static", replayStart, replayEnd, duration);
		s.id = id;
		s.transition = transition;
		s.position = new double[]{0, 70, 0};
		s.target = new double[]{5, 64, 5};
		s.keys = ShotMath.keys(s, WALKER);
		return s;
	}

	@Test
	void compilerInsertsCutsAndTimeKeys() throws Exception {
		Plan plan = new Plan();
		plan.shots.add(keyed("sh1", 0, 3000, 3000, "cut"));
		plan.shots.add(keyed("sh2", 5000, 9000, 2000, "cut"));
		PlanCompiler.Compiled c = PlanCompiler.compile(plan);
		assertEquals(List.of(3000L), c.cutTimes());
		assertEquals(3001L, c.shotStarts().get("sh2"));
		assertEquals(5001, c.totalMs());
		assertEquals(List.of(new PlanCompiler.TimeKey(0, 0), new PlanCompiler.TimeKey(3000, 3000),
				new PlanCompiler.TimeKey(3001, 5000), new PlanCompiler.TimeKey(5001, 9000)), c.timeKeys());
		assertEquals(4, c.cameraKeys().size());
	}

	@Test
	void smoothTransitionSharesTheBoundary() throws Exception {
		Plan plan = new Plan();
		plan.shots.add(keyed("sh1", 0, 3000, 3000, "cut"));
		plan.shots.add(keyed("sh2", 3000, 6000, 3000, "smooth"));
		PlanCompiler.Compiled c = PlanCompiler.compile(plan);
		assertTrue(c.cutTimes().isEmpty());
		assertEquals(3000L, c.shotStarts().get("sh2"));
		assertEquals(3, c.cameraKeys().size(), "the shared boundary key is written once");
		assertEquals(3, c.timeKeys().size());
	}

	@Test
	void backwardsTimeRendersAsSeveralSegments() throws Exception {
		Plan backwards = new Plan();
		backwards.shots.add(keyed("sh1", 5000, 8000, 3000, "cut"));
		backwards.shots.add(keyed("sh2", 8000, 9000, 1000, "smooth"));
		backwards.shots.add(keyed("sh3", 1000, 4000, 3000, "cut"));
		backwards.shots.add(keyed("sh4", 6000, 7000, 1000, "cut"));
		// The whole plan still has one timeline for previews and video times.
		PlanCompiler.Compiled whole = PlanCompiler.compile(backwards);
		assertEquals(8002, whole.totalMs());
		assertEquals(4001L, whole.shotStarts().get("sh3"));

		List<PlanCompiler.Segment> segments = PlanCompiler.segments(backwards, false);
		assertEquals(2, segments.size(), "split only where replay time jumps back");
		assertEquals(List.of("sh1", "sh2"), segments.get(0).shots().stream().map(s -> s.id).toList());
		assertEquals(List.of("sh3", "sh4"), segments.get(1).shots().stream().map(s -> s.id).toList());
		assertEquals(0L, segments.get(1).compiled().shotStarts().get("sh3"), "every segment starts at video time 0");
		assertEquals(4001, segments.get(1).compiled().totalMs());
		for (PlanCompiler.Segment segment : segments) {
			long last = -1;
			for (PlanCompiler.TimeKey key : segment.compiled().timeKeys()) {
				assertTrue(key.replayMs() >= last, "replay time never decreases inside a segment");
				last = key.replayMs();
			}
		}

		List<PlanCompiler.Segment> perShot = PlanCompiler.segments(backwards, true);
		assertEquals(3, perShot.size(), "one file per cut; smooth transitions stay together");
		assertEquals(2, perShot.get(0).shots().size());
	}

	@Test
	void lookChangesSplitAtCutsAndAreRefusedInSmoothTransitions() throws Exception {
		Plan plan = new Plan();
		plan.shots.add(keyed("sh1", 0, 3000, 3000, "cut"));
		Shot hidden = keyed("sh2", 3000, 6000, 3000, "cut");
		hidden.hidePlayers = true;
		plan.shots.add(hidden);
		Shot zoomed = keyed("sh3", 6000, 9000, 3000, "cut");
		zoomed.hidePlayers = true;
		zoomed.fov = 40;
		plan.shots.add(zoomed);
		assertEquals(3, PlanCompiler.segments(plan, false).size());
		zoomed.fov = null;
		assertEquals(2, PlanCompiler.segments(plan, false).size());

		zoomed.transition = "smooth";
		zoomed.hidePlayers = false;
		PlanCompiler.PlanException e = assertThrows(PlanCompiler.PlanException.class, () -> PlanCompiler.compile(plan));
		assertTrue(e.getMessage().contains("only change at a cut"), e.getMessage());
	}

	@Test
	void compilerRejectsBrokenSmoothTransitions() {
		Plan jump = new Plan();
		jump.shots.add(keyed("sh1", 0, 3000, 3000, "cut"));
		jump.shots.add(keyed("sh2", 8000, 9000, 1000, "smooth"));
		assertThrows(PlanCompiler.PlanException.class, () -> PlanCompiler.compile(jump));

		Plan back = new Plan();
		back.shots.add(keyed("sh1", 5000, 8000, 3000, "cut"));
		back.shots.add(keyed("sh2", 1000, 4000, 3000, "smooth"));
		assertThrows(PlanCompiler.PlanException.class, () -> PlanCompiler.compile(back));

		assertThrows(PlanCompiler.PlanException.class, () -> PlanCompiler.compile(new Plan()));
	}

	// ---- path shots ----

	@Test
	void pathShotPassesThroughItsWaypointsAtConstantSpeed() {
		Shot s = shot("path", 0, 8000, 8000);
		s.waypoints = List.of(new double[]{0, 100, 0}, new double[]{40, 100, 0}, new double[]{40, 100, 40}, new double[]{0, 110, 40});
		s.lookAt = new double[]{20, 64, 20};
		List<CameraKey> keys = ShotMath.keys(s, WALKER);
		assertEquals(17, keys.size(), "a key every 0.5 s");
		assertEquals(0, distance(keys.getFirst(), s.waypoints.getFirst()), 1e-6);
		assertEquals(0, distance(keys.getLast(), s.waypoints.getLast()), 1e-6);
		for (double[] waypoint : s.waypoints) {
			assertTrue(keys.stream().anyMatch(k -> distance(k, waypoint) < 6), "the curve comes close to every waypoint");
		}
		double first = distance(keys.get(1), new double[]{keys.get(0).x(), keys.get(0).y(), keys.get(0).z()});
		for (int i = 1; i < keys.size(); i++) {
			CameraKey a = keys.get(i - 1);
			double step = distance(keys.get(i), new double[]{a.x(), a.y(), a.z()});
			// Chords of a curve are a little shorter than its arcs, hence the tolerance.
			assertEquals(first, step, first * 0.25, "constant speed along the curve");
			assertTrue(keys.get(i).pitch() > 0, "looks down at the target");
		}
	}

	@Test
	void pathWithoutTargetLooksAlongTravelAtFixedPitch() {
		Shot s = shot("path", 0, 4000, 4000);
		s.waypoints = List.of(new double[]{0, 100, 0}, new double[]{0, 100, 50}, new double[]{0, 100, 100});
		s.pitch = 30.0;
		List<CameraKey> keys = ShotMath.keys(s, WALKER);
		for (CameraKey key : keys) {
			assertEquals(0f, key.yaw(), 0.5f, "travelling south looks south");
			assertEquals(30f, key.pitch());
		}
	}

	@Test
	void pathNeedsDistinctWaypoints() {
		Shot one = shot("path", 0, 4000, 4000);
		one.waypoints = List.of(new double[]{0, 100, 0});
		assertThrows(IllegalArgumentException.class, () -> ShotMath.keys(one, WALKER));
		Shot same = shot("path", 0, 4000, 4000);
		same.waypoints = List.of(new double[]{0, 100, 0}, new double[]{0, 100, 0});
		assertThrows(IllegalArgumentException.class, () -> ShotMath.keys(same, WALKER));
	}

	@Test
	void easingSlowsTheEndsWithoutChangingThem() {
		Shot plain = shot("dolly", 0, 4000, 4000);
		plain.from = new double[]{0, 70, 0};
		plain.to = new double[]{80, 70, 0};
		Shot eased = shot("dolly", 0, 4000, 4000);
		eased.from = plain.from;
		eased.to = plain.to;
		eased.ease = "in_out";
		List<CameraKey> linear = ShotMath.keys(plain, WALKER);
		List<CameraKey> smooth = ShotMath.keys(eased, WALKER);
		assertEquals(10, linear.get(1).x(), 1e-6);
		assertTrue(smooth.get(1).x() < 5, "slow start");
		assertEquals(40, smooth.get(4).x(), 1e-6, "same middle");
		assertEquals(80, smooth.getLast().x(), 1e-6);
		assertEquals(0.25, ShotMath.ease("in", 0.5));
		assertEquals(0.75, ShotMath.ease("out", 0.5));
		assertEquals(0.5, ShotMath.ease(null, 0.5));
	}

	@Test
	void planPersistsAndNeverReusesIds() throws Exception {
		Plan plan = new Plan();
		Shot s = keyed(plan.newId(), 0, 1000, 1000, "cut");
		plan.shots.add(s);
		plan.newId();
		plan.shots.clear();
		Path file = dir.resolve("plans/r1.json");
		plan.save(file);
		Plan loaded = Plan.load(file);
		assertEquals("sh3", loaded.newId());
		// Replacing or removing the shots of one replay (plan_from_brief, clear_plan) keeps the counter too.
		loaded.replaceReplay("r1", loaded.forReplay("r1"));
		loaded.shots.clear();
		loaded.save(file);
		assertEquals("sh4", Plan.load(file).newId());
		assertTrue(Plan.load(dir.resolve("missing.json")).shots.isEmpty());
	}

	// ---- path check ----

	@Test
	void problemsAreGroupedIntoRanges() {
		List<Long> times = List.of(0L, 250L, 500L, 750L, 1000L);
		List<String> statuses = List.of("ok", "inside_block", "inside_block", "ok", "unloaded");
		List<double[]> positions = List.of(new double[]{0, 0, 0}, new double[]{1, 70, 1}, new double[]{2, 70, 2}, new double[]{3, 0, 3},
				new double[]{4, 0, 4});
		assertEquals(List.of("inside_block from 0.25 s to 0.50 s (around 1, 70, 1)", "unloaded from 1.00 s to 1.00 s (around 4, 0, 4)"),
				PathCheck.group(times, statuses, positions));
	}

	@Test
	void approvalCoversSmoothJoinsWithNeighbours() throws Exception {
		Shot a = keyed("sh1", 0, 10_000, 10_000, "cut");
		Shot b = keyed("sh2", 5_000, 10_000, 5_000, "cut");
		Shot c = keyed("sh3", 10_000, 20_000, 10_000, "smooth");
		c.position = new double[]{30, 72, 30};
		c.keys = ShotMath.keys(c, WALKER);
		Plan plan = new Plan();
		plan.shots.addAll(List.of(a, b, c));
		assertEquals(2, PlanCompiler.segments(plan, false).size(), "B jumps back in replay time: its own part");
		com.google.gson.JsonObject approvedA = Plan.approvalContent(plan.shots, 0);
		assertEquals(Plan.content(a), approvedA, "no smooth neighbour: the shot's own content");
		com.google.gson.JsonObject approvedC = Plan.approvalContent(plan.shots, 2);

		// Without B, C follows A smoothly and its first key replaces A's last one: A renders a camera move.
		plan.shots.remove(b);
		List<PlanCompiler.Segment> parts = PlanCompiler.segments(plan, false);
		assertEquals(1, parts.size());
		CameraKey atAEnd = parts.getFirst().compiled().cameraKeys().stream().filter(k -> k.timeMs() == 10_000).findFirst().orElseThrow();
		assertEquals(30, atAEnd.x(), 1e-9);
		assertFalse(approvedA.equals(Plan.approvalContent(plan.shots, 0)), "A's approval no longer matches");
		assertFalse(approvedC.equals(Plan.approvalContent(plan.shots, 1)), "C now starts from A: its approval no longer matches");

		// A shot of a chain covers the whole chain; a cut ends it.
		Shot d = keyed("sh4", 25_000, 30_000, 5_000, "cut");
		plan.shots.add(d);
		assertEquals(Plan.content(d), Plan.approvalContent(plan.shots, 2));
		com.google.gson.JsonObject chained = Plan.approvalContent(plan.shots, 0);
		c.durationMs += 1000;
		assertFalse(chained.equals(Plan.approvalContent(plan.shots, 0)), "changing C changes A's approval");
		assertEquals(Plan.content(d), Plan.approvalContent(plan.shots, 2), "but not the next cut shot's");
	}

	// ---- project plan (M11) ----

	private static Shot inReplay(String replayId, String id, long replayStart, long replayEnd, String transition) {
		Shot s = keyed(id, replayStart, replayEnd, replayEnd - replayStart, transition);
		s.replayId = replayId;
		return s;
	}

	private static List<String> ids(Plan plan) {
		return plan.shots.stream().map(s -> s.replayId + "/" + s.id).toList();
	}

	@Test
	void planSplitsAtEveryReplayChangeAndRefusesSmoothJoinsAcrossReplays() throws Exception {
		Plan plan = new Plan();
		plan.shots.add(inReplay("r1", "sh1", 0, 2000, "cut"));
		plan.shots.add(inReplay("r2", "sh2", 5000, 7000, "cut"));
		plan.shots.add(inReplay("r1", "sh3", 3000, 4000, "cut"));
		List<PlanCompiler.Segment> segments = PlanCompiler.segments(plan, false);
		assertEquals(3, segments.size(), "r1, r2, r1: three renders although r1's time keeps going forward");
		assertEquals(List.of("r1", "r2", "r1"), segments.stream().map(PlanCompiler.Segment::replayId).toList());
		assertEquals(5002, PlanCompiler.compile(plan).totalMs(), "one timeline for previews and checks (two 1 ms cuts)");

		// A later shot of another replay may start earlier in its own replay: no backward-time error inside a segment.
		plan.shots.set(1, inReplay("r2", "sh2", 0, 1000, "cut"));
		assertEquals(3, PlanCompiler.segments(plan, false).size());

		plan.shots.get(1).transition = "smooth";
		PlanCompiler.PlanException e = assertThrows(PlanCompiler.PlanException.class, () -> PlanCompiler.compile(plan));
		assertTrue(e.getMessage().contains("another replay"), e.getMessage());
	}

	@Test
	void replayViewsMergeBackInPlace() {
		Plan plan = new Plan();
		plan.nextId = 10;
		plan.shots.add(inReplay("r1", "sh1", 0, 1000, "cut"));
		plan.shots.add(inReplay("r2", "sh2", 0, 1000, "cut"));
		plan.shots.add(inReplay("r1", "sh3", 2000, 3000, "cut"));
		plan.shots.add(inReplay("r2", "sh4", 2000, 3000, "cut"));
		assertEquals(List.of("r1", "r2"), plan.replays());

		Plan view = plan.forReplay("r1");
		assertEquals(List.of("r1/sh1", "r1/sh3"), ids(view));
		assertEquals(10, view.nextId, "views share the project's ID counter");

		// One more shot than before: the extra one follows the last of the replay's old places.
		Shot added = keyed(view.newId(), 4000, 5000, 1000, "cut");
		view.shots.add(added);
		plan.replaceReplay("r1", view);
		assertEquals(List.of("r1/sh1", "r2/sh2", "r1/sh3", "r1/sh10", "r2/sh4"), ids(plan));
		assertEquals(11, plan.nextId);

		// Fewer shots: they take the first places, places left over are dropped; other replays keep their order.
		Plan fewer = plan.forReplay("r1");
		fewer.shots.removeFirst();
		fewer.shots.removeFirst();
		plan.replaceReplay("r1", fewer);
		assertEquals(List.of("r1/sh10", "r2/sh2", "r2/sh4"), ids(plan));

		// A replay without shots so far goes to the end.
		Plan third = new Plan();
		third.shots.add(keyed("sh11", 0, 1000, 1000, "cut"));
		plan.replaceReplay("r3", third);
		assertEquals("r3/sh11", ids(plan).getLast());

		plan.replaceReplays(java.util.Set.of("r2"), List.of(inReplay("r2", "sh12", 0, 1000, "cut")));
		assertEquals(List.of("r1/sh10", "r2/sh12", "r3/sh11"), ids(plan), "set_plan puts its shots where the first replaced one was");
	}

	@Test
	void migrationMergesPerReplayPlansAndRenumbersSharedIds() throws Exception {
		Plan r1 = new Plan();
		r1.nextId = 14;
		r1.shots.add(keyed("sh12", 0, 1000, 1000, "cut"));
		r1.shots.add(keyed("sh13", 1000, 2000, 1000, "cut"));
		Plan r2 = new Plan();
		r2.nextId = 3;
		r2.shots.add(keyed("sh1", 0, 1000, 1000, "smooth"));
		r2.shots.add(keyed("sh13", 0, 1000, 1000, "cut"));
		java.util.Map<String, Plan> old = new java.util.LinkedHashMap<>();
		old.put("r1", r1);
		old.put("r2", r2);
		Plan.Migrated migrated = Plan.migrate(old);
		assertEquals(List.of("r1/sh12", "r1/sh13", "r2/sh1", "r2/sh14"), ids(migrated.plan()));
		assertEquals(java.util.Map.of("r2", java.util.Map.of("sh13", "sh14")), migrated.renamed());
		assertEquals("sh15", migrated.plan().newId(), "the counter is above every old counter");
		assertEquals("cut", migrated.plan().shots.get(2).transition, "a first shot behind another replay's shot becomes a cut");
		PlanCompiler.compile(migrated.plan());

		Path file = dir.resolve("plan.json");
		migrated.plan().save(file);
		assertEquals(List.of("r1/sh12", "r1/sh13", "r2/sh1", "r2/sh14"), ids(Plan.load(file)), "replay IDs are stored");
	}

	@Test
	void approvalContentDoesNotIncludeTheReplay() {
		Shot a = keyed("sh1", 0, 1000, 1000, "cut");
		com.google.gson.JsonObject before = Plan.content(a);
		a.replayId = "r1";
		assertEquals(before, Plan.content(a), "approvals given before M11 (shots without replay_id) stay valid");
	}

	@Test
	void trackFixedCameraPansClampsPitchAndGuardsOverheadSingularity() {
		// Target crosses straight underneath a fixed camera at (16, 74, 0) (passes (16, 64, 0) at t=4s).
		Shot s = shot("track", 2000, 6000, 4000);
		s.actor = "a";
		s.position = new double[]{16, 74, 0};
		List<CameraKey> keys = ShotMath.keys(s, WALKER);
		assertTrue(keys.size() >= 16, "track uses denser 250 ms key spacing");
		for (CameraKey k : keys) {
			assertEquals(16.0, k.x(), 1e-6);
			assertEquals(74.0, k.y(), 1e-6);
			assertEquals(0.0, k.z(), 1e-6);
			assertTrue(k.pitch() >= -60.0f && k.pitch() <= 60.0f,
					"default pitch clamp [-60, 60] prevents looking straight down: " + k.pitch());
		}

		// Custom tighter pitch bounds are honored
		Shot custom = shot("track", 2000, 6000, 4000);
		custom.actor = "a";
		custom.position = new double[]{16, 74, 0};
		custom.minPitch = -15.0;
		custom.maxPitch = 30.0;
		for (CameraKey k : ShotMath.keys(custom, WALKER)) {
			assertTrue(k.pitch() >= -15.0f && k.pitch() <= 30.0f, "custom pitch clamp: " + k.pitch());
		}

		// Invalid pitch bounds throw
		Shot badPitch = shot("track", 2000, 4000, 2000);
		badPitch.actor = "a";
		badPitch.position = new double[]{16, 74, 10};
		badPitch.minPitch = 40.0;
		badPitch.maxPitch = 10.0;
		assertThrows(IllegalArgumentException.class, () -> ShotMath.keys(badPitch, WALKER));
	}

	@Test
	void trackSupportsDollyAndWaypointsAndValidatesModes() {
		Shot dolly = shot("track", 2000, 6000, 4000);
		dolly.actor = "a";
		dolly.from = new double[]{8, 70, 12};
		dolly.to = new double[]{24, 70, 12};
		dolly.ease = "in_out";
		List<CameraKey> dollyKeys = ShotMath.keys(dolly, WALKER);
		assertEquals(8.0, dollyKeys.getFirst().x(), 1e-6);
		assertEquals(24.0, dollyKeys.getLast().x(), 1e-6);
		assertEquals(12.0, dollyKeys.getFirst().z(), 1e-6);

		Shot path = shot("track", 2000, 6000, 4000);
		path.actor = "a";
		path.waypoints = List.of(new double[]{8, 70, 14}, new double[]{16, 72, 10}, new double[]{24, 70, 14});
		List<CameraKey> pathKeys = ShotMath.keys(path, WALKER);
		assertEquals(8.0, pathKeys.getFirst().x(), 1e-6);
		assertEquals(24.0, pathKeys.getLast().x(), 1e-6);

		// Missing camera mode throws
		Shot noMode = shot("track", 2000, 4000, 2000);
		noMode.actor = "a";
		assertThrows(IllegalArgumentException.class, () -> ShotMath.keys(noMode, WALKER));

		// Ambiguous camera mode (both position and from+to) throws
		Shot ambiguous = shot("track", 2000, 4000, 2000);
		ambiguous.actor = "a";
		ambiguous.position = new double[]{0, 70, 10};
		ambiguous.from = new double[]{0, 70, 10};
		ambiguous.to = new double[]{10, 70, 10};
		assertThrows(IllegalArgumentException.class, () -> ShotMath.keys(ambiguous, WALKER));
	}

	@Test
	void maxTurnDegPerSecCapsAngularTurnRate() {
		// Fast pass close to a fixed camera creates > 80 deg/s turn without a cap
		Shot uncapped = shot("track", 2000, 6000, 4000);
		uncapped.actor = "a";
		uncapped.position = new double[]{16, 66, 2};
		uncapped.lookSmoothingSeconds = 0.0;
		double rawRate = PathTools.maxAngularSpeed(ShotMath.keys(uncapped, WALKER));
		assertTrue(rawRate > 60.0, "expected fast whip pan > 60 deg/s, got " + rawRate);

		Shot capped = shot("track", 2000, 6000, 4000);
		capped.actor = "a";
		capped.position = new double[]{16, 66, 2};
		capped.lookSmoothingSeconds = 0.0;
		capped.maxTurnDegPerSec = 35.0;
		double cappedRate = PathTools.maxAngularSpeed(ShotMath.keys(capped, WALKER));
		assertTrue(cappedRate <= 35.1, "expected capped turn rate <= 35 deg/s, got " + cappedRate);
	}

	@Test
	void lookSmoothingByTimeDampsSpikesAndPreservesLinearMotion() {
		List<double[]> linear = List.of(new double[]{0}, new double[]{2}, new double[]{4}, new double[]{6}, new double[]{8});
		List<double[]> smoothedLinear = PathTools.smoothByTime(linear, 2000, 0.8);
		for (int i = 0; i < linear.size(); i++) {
			assertEquals(linear.get(i)[0], smoothedLinear.get(i)[0], 1e-9, "symmetric time-smoothing preserves linear motion");
		}

		List<double[]> spiky = List.of(new double[]{0}, new double[]{0}, new double[]{10}, new double[]{0}, new double[]{0});
		List<double[]> smoothedSpiky = PathTools.smoothByTime(spiky, 2000, 0.8);
		assertEquals(0.0, smoothedSpiky.getFirst()[0], 1e-9);
		assertEquals(0.0, smoothedSpiky.getLast()[0], 1e-9);
		assertTrue(smoothedSpiky.get(2)[0] < 7.0, "spike damped by time smoothing: " + smoothedSpiky.get(2)[0]);
	}

	@Test
	void leadSecondsAimsAheadOfMovingTarget() {
		// Camera south of target moving east (+x); leading aims further east (more negative yaw toward -90)
		Shot noLead = shot("track", 2000, 5000, 3000);
		noLead.actor = "a";
		noLead.position = new double[]{16, 68, 20};
		noLead.lookSmoothingSeconds = 0.0;

		Shot withLead = shot("track", 2000, 5000, 3000);
		withLead.actor = "a";
		withLead.position = new double[]{16, 68, 20};
		withLead.lookSmoothingSeconds = 0.0;
		withLead.leadSeconds = 1.0;

		// At t=0 (actor at x=8, west of cam x=16), yaw looking north-west is positive (> 180 or around 150).
		// Leading moves aim east (from x=8 to x=12), closer to due north (180 -> smaller angle away from north).
		CameraKey k0 = ShotMath.keys(noLead, WALKER).getFirst();
		CameraKey l0 = ShotMath.keys(withLead, WALKER).getFirst();
		assertTrue(Math.abs(l0.yaw() - k0.yaw()) > 5.0, "lead_seconds visibly shifts aim ahead: " + k0.yaw() + " vs " + l0.yaw());
	}

	@Test
	void overShoulderWithLookAtStaysBehindActorEvenWhenWalkingBackwards() {
		// Actor walks WEST (dx < 0) while look_at is EAST (+x). Camera must stay WEST of actor (behind them), looking EAST.
		ShotMath.ActorPaths backwardsWalker = new ShotMath.ActorPaths() {
			@Override
			public double[] at(String actor, long replayMs) {
				return new double[]{20.0 - 4.0 * replayMs / 1000.0, 64.0, 0.0};
			}

			@Override
			public Double heading(String actor, long replayMs) {
				return 90.0; // moving west (-x)
			}
		};
		Shot s = shot("over_shoulder", 0, 2000, 2000);
		s.actor = "a";
		s.distance = 3.0;
		s.lookAt = new double[]{50.0, 66.0, 0.0};
		List<CameraKey> keys = ShotMath.keys(s, backwardsWalker);
		for (CameraKey key : keys) {
			double actorX = 20.0 - 4.0 * key.timeMs() / 1000.0;
			assertTrue(key.x() < actorX, "camera must stay west (behind) actor facing east look_at, not in front of face");
			assertEquals(-90f, key.yaw(), 10f, "camera looks east toward look_at");
		}
		assertTrue(s.warnings.isEmpty(), "look_at supplies heading without still-actor warning: " + s.warnings);
	}

	@Test
	void orbitDefaultRadiusRespectsAspectFovAndHeight() {
		Shot wide = shot("orbit", 0, 4000, 4000);
		wide.target = new double[]{0, 68, 0};
		wide.bounds = new int[]{-8, 64, -4, 7, 71, 3};
		double r169 = ShotMath.defaultOrbitRadius(wide, false, 70, List.of(CameraFraming.SIXTEEN_BY_NINE));
		double r916 = ShotMath.defaultOrbitRadius(wide, false, 70, List.of(CameraFraming.NINE_BY_SIXTEEN));
		assertTrue(r916 > r169 * 1.4, "9:16 orbit radius must step back to fit wide bounds");

		Shot tall = shot("orbit", 0, 4000, 4000);
		tall.target = new double[]{0, 84, 0};
		tall.bounds = new int[]{-2, 64, -2, 2, 103, 2};
		double rTall = ShotMath.defaultOrbitRadius(tall, false, 70, List.of(CameraFraming.SIXTEEN_BY_NINE));
		assertTrue(rTall > 30.0, "40-block tall tower must drive orbit radius above 30 blocks, got " + rTall);

		// Keys generated with 9:16 aspect keep the wide build uncropped in 9:16.
		List<CameraKey> portraitKeys = ShotMath.keys(wide, WALKER, 70, List.of(CameraFraming.NINE_BY_SIXTEEN));
		CameraKey first = portraitKeys.getFirst();
		CameraFraming.Evaluation eval = CameraFraming.evaluate(
				first.x(), first.y(), first.z(), first.yaw(), first.pitch(), first.roll(),
				70, CameraFraming.NINE_BY_SIXTEEN, CameraFraming.Box.fromBlockBounds(wide.bounds));
		assertFalse(eval.cropped(), "default 9:16 orbit must not crop the target");
	}

	@Test
	void trackOverheadStartSeedsInitialYawFromFirstNonOverheadKey() {
		// Camera at (0, 64, 0). At t=0s target is directly overhead at (0, 74, 0);
		// afterwards target moves north (-Z, yaw = 180 deg). Initial key must keep yaw ~180 deg instead of jumping from 0 deg.
		ShotMath.ActorPaths overheadNorth = new ShotMath.ActorPaths() {
			@Override
			public double[] at(String actor, long timeMs) {
				// Moves from z=0 at t=0 to z=-20 at t=2000ms (north => yaw 180 deg)
				return new double[]{0.0, 74.0, -(timeMs / 100.0)};
			}

			@Override
			public Double heading(String actor, long timeMs) {
				return 180.0;
			}
		};
		Shot s = shot("track", 0, 2000, 2000);
		s.actor = "a";
		s.position = new double[]{0, 64, 0};
		s.lookSmoothingSeconds = 0.0;
		List<CameraKey> keys = ShotMath.keys(s, overheadNorth);
		assertTrue(keys.size() >= 8);
		// Without seeding prevYaw, key 0 would be 0 deg and key 1 would jump by 180 deg.
		float delta = Math.abs(keys.get(1).yaw() - keys.get(0).yaw());
		assertTrue(delta < 5.0f, "overhead start must not cause yaw jump from 0 deg: k0="
				+ keys.get(0).yaw() + ", k1=" + keys.get(1).yaw());
		assertEquals(180.0f, Math.abs(keys.get(0).yaw()), 1.0f);
	}
}
