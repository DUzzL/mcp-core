package io.github.duzzl.replaycore.spatial;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CameraGeometryTest {
	@Test
	void effectiveLightAccountsForNightSkyDarkening() {
		// Noon outdoors: sky=15, skyDarken=0 -> 15 (not dark).
		assertEquals(15, CameraGeometry.effectiveLight(15, 0, 0));
		assertFalse(CameraGeometry.isDark(15));

		// Midnight outdoors without torches: sky=15, skyDarken=11 -> 4 (dark!).
		int midnightOutdoors = CameraGeometry.effectiveLight(15, 11, 0);
		assertEquals(4, midnightOutdoors);
		assertTrue(CameraGeometry.isDark(midnightOutdoors));

		// Midnight outdoors with torchlight: block=9 -> 9 (not dark).
		int midnightLit = CameraGeometry.effectiveLight(15, 11, 9);
		assertEquals(9, midnightLit);
		assertFalse(CameraGeometry.isDark(midnightLit));

		// Unlit cave -> 0 (dark); well-lit cave -> 8 (not dark).
		assertTrue(CameraGeometry.isDark(CameraGeometry.effectiveLight(0, 0, 0)));
		assertFalse(CameraGeometry.isDark(CameraGeometry.effectiveLight(0, 0, 8)));
	}

	@Test
	void cameraBasisAndFrustumRaysAreOrthonormalAndSymmetric() {
		for (double yaw : new double[]{0, 45, 90, -90, 180}) {
			for (double pitch : new double[]{-60, 0, 30, 75}) {
				for (double roll : new double[]{0, 25}) {
					double[][] b = CameraGeometry.cameraBasis(yaw, pitch, roll);
					for (double[] v : b) {
						assertEquals(1.0, Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]), 1e-9);
					}
					assertEquals(0.0, dot(b[0], b[1]), 1e-9);
					assertEquals(0.0, dot(b[0], b[2]), 1e-9);
					assertEquals(0.0, dot(b[1], b[2]), 1e-9);
				}
			}
		}

		// Facing south (+Z) with 16:9 aspect and 70 deg vertical FOV.
		double halfX = CameraGeometry.halfFovX(70, 16.0 / 9.0);
		assertTrue(halfX > 50 && halfX < 53, "halfFovX=" + halfX);
		assertTrue(CameraGeometry.halfFovX(70, 9.0 / 16.0) < 25);

		List<double[]> rays = CameraGeometry.frustumRays(0, 0, 0, 70, 16.0 / 9.0, 3, 3, 0.75);
		assertEquals(9, rays.size());
		// Center ray points straight along +Z.
		assertEquals(0.0, rays.get(4)[0], 1e-9);
		assertEquals(0.0, rays.get(4)[1], 1e-9);
		assertEquals(1.0, rays.get(4)[2], 1e-9);
		// Opposite corner rays are symmetric around +Z.
		assertEquals(-rays.get(0)[0], rays.get(8)[0], 1e-9);
		assertEquals(-rays.get(0)[1], rays.get(8)[1], 1e-9);
		assertEquals(rays.get(0)[2], rays.get(8)[2], 1e-9);
		// Every ray is unit length and strictly inside the frustum.
		for (double[] r : rays) {
			assertEquals(1.0, Math.sqrt(dot(r, r)), 1e-9);
			assertTrue(r[2] > 0);
		}
	}

	@Test
	void foregroundProbeDistanceAndTargetToleranceScaleForSmallRoomsAndDistantGround() {
		assertEquals(2.0, CameraGeometry.foregroundProbeDistance(null), 1e-9);
		assertEquals(2.0, CameraGeometry.foregroundProbeDistance(20.0), 1e-9);
		assertTrue(CameraGeometry.foregroundProbeDistance(3.0) < 1.5, "must stay under half target distance");

		assertFalse(CameraGeometry.isForegroundBlocked(1.0 / 9.0, false));
		assertTrue(CameraGeometry.isForegroundBlocked(1.0 / 9.0, true));
		assertTrue(CameraGeometry.isForegroundBlocked(2.0 / 9.0, false));

		// Small room (6 blocks): blocker 2.5 blocks in front of target must be caught (> tolerance).
		double smallRoomTol = CameraGeometry.targetTolerance(6.0);
		assertTrue(smallRoomTol >= 0.9 && smallRoomTol < 2.0, "smallRoomTol=" + smallRoomTol);
		// Distant ground target (30 blocks): keeps generous ground-slope tolerance (~3.5 blocks).
		assertEquals(3.5, CameraGeometry.targetTolerance(30.0), 1e-9);
		// Very distant target (100 blocks): 5% share = 5.0 blocks.
		assertEquals(5.0, CameraGeometry.targetTolerance(100.0), 1e-9);
	}

	@Test
	void pointToBoxDistanceMeasuresExactClearance() {
		assertEquals(0.0, CameraGeometry.pointToBoxDistance(0.5, 0.5, 0.5, 0, 0, 0, 1, 1, 1), 1e-9);
		assertEquals(0.35, CameraGeometry.pointToBoxDistance(1.35, 0.5, 0.5, 0, 0, 0, 1, 1, 1), 1e-9);
		assertEquals(Math.sqrt(3.0), CameraGeometry.pointToBoxDistance(2, 2, 2, 0, 0, 0, 1, 1, 1), 1e-9);
	}

	@Test
	void collisionCheckBucketsSampleMultipleReplayTimesForLongShots() {
		List<Long> videoTimes = new ArrayList<>();
		for (long t = 0; t <= 10_000; t += 250) {
			videoTimes.add(t);
		}
		// Short shot (8 s replay span) -> single middle bucket.
		List<CameraGeometry.TimeBucket> shortBuckets = CameraGeometry.collisionCheckBuckets(2_000, 10_000, videoTimes, 10_000);
		assertEquals(1, shortBuckets.size());
		assertEquals(6_000, shortBuckets.getFirst().replayTimeMs());
		assertEquals(videoTimes.size(), shortBuckets.getFirst().sampleIndices().size());

		// Long shot (30 s replay span) -> start, ~10 s intervals, end, ascending.
		List<CameraGeometry.TimeBucket> longBuckets = CameraGeometry.collisionCheckBuckets(10_000, 40_000, videoTimes, 10_000);
		assertEquals(4, longBuckets.size());
		assertEquals(10_000, longBuckets.getFirst().replayTimeMs());
		assertEquals(40_000, longBuckets.getLast().replayTimeMs());
		int totalAssigned = longBuckets.stream().mapToInt(b -> b.sampleIndices().size()).sum();
		assertEquals(videoTimes.size(), totalAssigned);

		// Very long timelapse (300 s replay span) -> capped at MAX_TIME_BUCKETS.
		List<CameraGeometry.TimeBucket> capped = CameraGeometry.collisionCheckBuckets(0, 300_000, videoTimes, 10_000);
		assertTrue(capped.size() <= CameraGeometry.MAX_TIME_BUCKETS && capped.size() >= 3);
	}

	@Test
	void groupCameraIssuesAndClassifyStatusFormatBlockersAndClearance() {
		List<Long> times = List.of(0L, 250L, 500L, 750L);
		List<double[]> positions = List.of(
				new double[]{0, 70, 0}, new double[]{1, 70, 0}, new double[]{2, 70, 0}, new double[]{3, 70, 0});
		List<CameraGeometry.PathSample> samples = List.of(
				new CameraGeometry.PathSample("foreground_blocked", "minecraft:oak_leaves", 0.75, null),
				new CameraGeometry.PathSample("foreground_blocked", "minecraft:oak_leaves", 0.50, null),
				CameraGeometry.PathSample.ok(),
				new CameraGeometry.PathSample("too_close_to_wall", null, null, 0.22));
		List<String> problems = CameraGeometry.groupCameraIssues(times, samples, positions);
		assertEquals(2, problems.size());
		assertTrue(problems.get(0).contains("foreground_blocked (minecraft:oak_leaves at 0.50 m)"), problems.get(0));
		assertTrue(problems.get(1).contains("too_close_to_wall (0.22 m)"), problems.get(1));

		assertEquals("ok", CameraGeometry.classifyStatus(List.of()));
		assertEquals("warn", CameraGeometry.classifyStatus(List.of("too_close_to_wall", "dark")));
		assertEquals("blocked", CameraGeometry.classifyStatus(List.of("dark", "foreground_blocked")));
		assertEquals("blocked", CameraGeometry.classifyStatus(List.of("target_hidden")));
	}

	private static double dot(double[] a, double[] b) {
		return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
	}
}
