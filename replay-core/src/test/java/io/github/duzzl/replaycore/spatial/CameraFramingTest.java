package io.github.duzzl.replaycore.spatial;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CameraFramingTest {
	@Test
	void southFacingCameraProjectsEastToLeftAndWestToRight() {
		// Camera facing south (+Z, yaw=0, pitch=0):
		// East (+X) is on the LEFT of the image (negative center_offset_x).
		// West (-X) is on the RIGHT of the image (positive center_offset_x).
		CameraFraming.Box eastTarget = CameraFraming.Box.fromTarget(4.0, 64.0, 20.0, 1.0, 2.0);
		CameraFraming.Evaluation eastEval = CameraFraming.evaluate(
				0, 64, 0, 0, 0, 0, 70, CameraFraming.SIXTEEN_BY_NINE, eastTarget);
		assertTrue(eastEval.centerOffsetX() < -0.15, "east (+X) must land on the LEFT when facing south: " + eastEval.centerOffsetX());
		assertTrue(eastEval.issues().contains("off_center"));
		assertTrue(eastEval.hints().stream().anyMatch(h -> h.contains("left of center") && h.contains("+X (east)")),
				eastEval.hints().toString());
		// Applying the suggested deltaYaw must center the east target.
		CameraFraming.Evaluation recenteredEast = CameraFraming.evaluate(
				0, 64, 0, eastEval.deltaYaw(), eastEval.deltaPitch(), 0, 70, CameraFraming.SIXTEEN_BY_NINE, eastTarget);
		assertEquals(0.0, recenteredEast.centerOffsetX(), 0.02);
		assertFalse(recenteredEast.issues().contains("off_center"));

		// Gingerbread house scenario: house spans x=5032..5035 (center x=5034.0), camera at x=5037.5, z=80
		// facing south (+Z) at look_at=(5037.5, 68, 100) -> house is 3.5 blocks west (-X) = RIGHT of center in image!
		CameraFraming.Box house = CameraFraming.Box.fromBlockBounds(new int[]{5032, 64, 100, 5035, 71, 103});
		CameraFraming.Evaluation houseEval = CameraFraming.evaluate(
				5037.5, 68.0, 80.0, 0.0, 0.0, 0.0, 70, CameraFraming.NINE_BY_SIXTEEN, house);
		assertTrue(houseEval.centerOffsetX() > 0.35, "house west of aim must land RIGHT of center: " + houseEval.centerOffsetX());
		assertTrue(houseEval.issues().contains("off_center"));
		assertTrue(houseEval.hints().stream().anyMatch(h -> h.contains("right of center") && h.contains("-X (west)")),
				houseEval.hints().toString());

		// Applying look_at shift puts the house dead center.
		double[] newLook = {
				5037.5 + houseEval.lookAtShift()[0],
				68.0 + houseEval.lookAtShift()[1],
				102.0 + houseEval.lookAtShift()[2]
		};
		LookAngles fixedLook = LookAngles.between(5037.5, 68.0, 80.0, newLook[0], newLook[1], newLook[2]);
		CameraFraming.Evaluation afterShift = CameraFraming.evaluate(
				5037.5, 68.0, 80.0, fixedLook.yaw(), fixedLook.pitch(), 0.0, 70, CameraFraming.NINE_BY_SIXTEEN, house);
		assertEquals(0.0, afterShift.centerOffsetX(), 0.03);
		assertEquals(0.0, afterShift.centerOffsetY(), 0.03);
		assertFalse(afterShift.issues().contains("off_center"));

		// Applying deltaYaw/deltaPitch directly also centers the house.
		CameraFraming.Evaluation afterYaw = CameraFraming.evaluate(
				5037.5, 68.0, 80.0, houseEval.deltaYaw(), houseEval.deltaPitch(), 0.0, 70, CameraFraming.NINE_BY_SIXTEEN, house);
		assertEquals(0.0, afterYaw.centerOffsetX(), 0.03);
		assertEquals(0.0, afterYaw.centerOffsetY(), 0.03);
		assertFalse(afterYaw.issues().contains("off_center"));
	}

	@Test
	void northEastWestPitchAndRollProjectCorrectly() {
		// North-facing (yaw=180, -Z): +X (east) is RIGHT of image!
		CameraFraming.Box eastNorth = CameraFraming.Box.fromTarget(4.0, 64.0, -20.0, 1.0, 2.0);
		CameraFraming.Evaluation northEval = CameraFraming.evaluate(
				0, 64, 0, 180, 0, 0, 70, CameraFraming.SIXTEEN_BY_NINE, eastNorth);
		assertTrue(northEval.centerOffsetX() > 0.15, "east (+X) is RIGHT when facing north");
		assertTrue(northEval.hints().stream().anyMatch(h -> h.contains("right of center") && h.contains("+X (east)")));

		// East-facing (yaw=-90, +X): +Z (south) is RIGHT of image!
		CameraFraming.Box southEast = CameraFraming.Box.fromTarget(20.0, 64.0, 4.0, 1.0, 2.0);
		CameraFraming.Evaluation eastEval = CameraFraming.evaluate(
				0, 64, 0, -90, 0, 0, 70, CameraFraming.SIXTEEN_BY_NINE, southEast);
		assertTrue(eastEval.centerOffsetX() > 0.15, "south (+Z) is RIGHT when facing east");

		// Target above camera center (pitch=0, target y=+4): positive centerOffsetY, negative deltaPitch tilts up.
		CameraFraming.Box high = CameraFraming.Box.fromTarget(0.0, 68.0, 15.0, 1.0, 2.0);
		CameraFraming.Evaluation highEval = CameraFraming.evaluate(
				0, 64, 0, 0, 0, 0, 70, CameraFraming.SIXTEEN_BY_NINE, high);
		assertTrue(highEval.centerOffsetY() > 0.25);
		assertTrue(highEval.deltaPitch() < -5.0, "tilting up decreases pitch");
		assertTrue(highEval.hints().stream().anyMatch(h -> h.contains("above center") && h.contains("+Y (up)")));

		// 90-degree roll swaps horizontal and vertical offsets.
		CameraFraming.Evaluation rolled = CameraFraming.evaluate(
				0, 64, 0, 0, 0, 90, 70, CameraFraming.Aspect.parse("1:1"), high);
		assertEquals(highEval.centerOffsetY(), rolled.centerOffsetX(), 0.02, "90 deg roll rotates +up onto +right");
		assertEquals(0.0, rolled.centerOffsetY(), 0.02);
	}

	@Test
	void narrowAspectDetectsTooCloseAndRecommendsFartherDistance() {
		// Wide 12x6x4 house centered at (0, 67, 0); camera 12 blocks north looking south.
		CameraFraming.Box wide = CameraFraming.Box.fromTarget(0, 67, 0, 6, 6);
		CameraFraming.Evaluation landscape = CameraFraming.evaluate(
				0, 67, -14, 0, 0, 0, 70, CameraFraming.SIXTEEN_BY_NINE, wide);
		CameraFraming.Evaluation portrait = CameraFraming.evaluate(
				0, 67, -14, 0, 0, 0, 70, CameraFraming.NINE_BY_SIXTEEN, wide);

		// Fits cleanly in 16:9, cropped in 9:16!
		assertFalse(landscape.cropped());
		assertTrue(landscape.issues().isEmpty(), landscape.issues().toString());
		assertTrue(portrait.cropped(), "9:16 horizontal FOV is ~3.2x narrower and crops the wide house");
		assertTrue(portrait.issues().contains("too_close"));
		assertTrue(portrait.recommendedDistance() > landscape.recommendedDistance() * 1.8);

		// Moving to portrait's recommended distance yields exact ~0.60 fill in 9:16.
		double d = portrait.recommendedDistance();
		CameraFraming.Evaluation fixed = CameraFraming.evaluate(
				0, 67, -d, 0, 0, 0, 70, CameraFraming.NINE_BY_SIXTEEN, wide);
		assertFalse(fixed.cropped());
		assertEquals(CameraFraming.DEFAULT_FILL, Math.max(fixed.fillX(), fixed.fillY()), 0.02);
		assertTrue(fixed.issues().isEmpty(), fixed.issues().toString());
	}

	@Test
	void tooFarBehindCameraAndPointTargetAreHandledCleanly() {
		CameraFraming.Box box = CameraFraming.Box.fromTarget(0, 64, 0, 2, 4);

		// Very far away -> too_far
		CameraFraming.Evaluation far = CameraFraming.evaluate(
				0, 64, -120, 0, 0, 0, 70, CameraFraming.SIXTEEN_BY_NINE, box);
		assertTrue(far.issues().contains("too_far"));
		assertFalse(far.cropped());
		assertTrue(far.recommendedDistance() < 20.0);

		// Facing away (north, yaw=180) while target is south (+Z) -> behind_camera
		CameraFraming.Evaluation behind = CameraFraming.evaluate(
				0, 64, -15, 180, 0, 0, 70, CameraFraming.SIXTEEN_BY_NINE, box);
		assertTrue(behind.behindCamera());
		assertTrue(behind.cropped());
		assertNull(behind.centerOffsetX());
		assertTrue(behind.issues().contains("behind_camera"));

		// Point target -> checks centering only, never flags too_far
		CameraFraming.Box pt = CameraFraming.Box.point(0, 64, 0);
		CameraFraming.Evaluation ptEval = CameraFraming.evaluate(
				0, 64, -100, 0, 0, 0, 70, CameraFraming.SIXTEEN_BY_NINE, pt);
		assertTrue(ptEval.issues().isEmpty(), ptEval.issues().toString());
		assertEquals(0.0, ptEval.recommendedDistance(), 1e-9);
	}

	@Test
	void aspectParsingAndFitDistanceRespectNarrowestAspectAndHeight() {
		assertEquals("16:9", CameraFraming.Aspect.fromSize(1920, 1080).label());
		assertEquals("9:16", CameraFraming.Aspect.fromSize(1080, 1920).label());
		assertEquals("1:1", CameraFraming.Aspect.fromSize(1080, 1080).label());
		assertEquals(9.0 / 16.0, CameraFraming.Aspect.parse("9:16").ratio(), 1e-9);
		assertThrows(IllegalArgumentException.class, () -> CameraFraming.Aspect.parse("wide"));
		assertThrows(IllegalArgumentException.class, () -> CameraFraming.Aspect.parse("0:9"));

		// Tall tower: height drives distance even when horizontal footprint is small.
		CameraFraming.Box tower = CameraFraming.Box.fromBlockBounds(new int[]{0, 64, 0, 4, 103, 4});
		double towerDist = CameraFraming.fitDistance(tower, 70, List.of(CameraFraming.SIXTEEN_BY_NINE), 0.6, 20);
		assertTrue(towerDist > 40.0, "40-block tall tower needs >40 blocks distance, got " + towerDist);

		// Multi-aspect fitDistance picks the narrowest requested aspect.
		CameraFraming.Box wide = CameraFraming.Box.fromBlockBounds(new int[]{0, 64, 0, 19, 71, 9});
		double d169 = CameraFraming.fitDistance(wide, 70, List.of(CameraFraming.SIXTEEN_BY_NINE), 0.6, 20);
		double d916 = CameraFraming.fitDistance(wide, 70, List.of(CameraFraming.NINE_BY_SIXTEEN), 0.6, 20);
		double dBoth = CameraFraming.fitDistance(wide, 70, List.of(CameraFraming.SIXTEEN_BY_NINE, CameraFraming.NINE_BY_SIXTEEN), 0.6, 20);
		assertTrue(d916 > d169 * 1.5, "9:16 must require much greater distance for a wide build");
		assertEquals(d916, dBoth, 1e-9);
	}

	@Test
	void foreshortenedBoxKeepsCenterOffsetAndHintsConsistent() {
		// Long box z in [0, 20], center (0, 64.5, 10), camera at (0, 74.5, 0).
		CameraFraming.Box runway = new CameraFraming.Box(-1.0, 64.0, 0.0, 1.0, 65.0, 20.0);

		// Aimed directly at 3D center (pitch = +45.0 deg): must NOT report off_center or "+0.0 deg" hint.
		CameraFraming.Evaluation centered = CameraFraming.evaluate(
				0.0, 74.5, 0.0, 0.0, 45.0, 0.0, 70.0, CameraFraming.SIXTEEN_BY_NINE, runway);
		assertEquals(0.0, centered.centerOffsetX(), 1e-6);
		assertEquals(0.0, centered.centerOffsetY(), 1e-6);
		assertFalse(centered.issues().contains("off_center"), centered.hints().toString());

		// Aimed slightly below 3D center (pitch = +46.4 deg, aiming at y=64.0): 3D center is ABOVE center -> positive offsetY.
		CameraFraming.Evaluation slightBelow = CameraFraming.evaluate(
				0.0, 74.5, 0.0, 0.0, 46.4, 0.0, 70.0, CameraFraming.SIXTEEN_BY_NINE, runway);
		assertTrue(slightBelow.centerOffsetY() > 0.0, "3D center above aim must have positive offsetY, got " + slightBelow.centerOffsetY());
		assertTrue(slightBelow.deltaPitch() < 0.0, "tilting up toward 3D center decreases pitch");
		assertTrue(slightBelow.lookAtShift()[1] > 0.0);

		// Aimed noticeably below 3D center (pitch = +55.0 deg): off_center hint must say "above center" and "+Y (up)" / negative pitch.
		CameraFraming.Evaluation farBelow = CameraFraming.evaluate(
				0.0, 74.5, 0.0, 0.0, 55.0, 0.0, 70.0, CameraFraming.SIXTEEN_BY_NINE, runway);
		assertTrue(farBelow.centerOffsetY() > CameraFraming.OFF_CENTER_THRESHOLD);
		assertTrue(farBelow.issues().contains("off_center"));
		assertTrue(farBelow.hints().stream().anyMatch(h -> h.contains("above center") && h.contains("+Y (up)") && h.contains("-10.0°")),
				farBelow.hints().toString());

		// Applying deltaPitch brings centerOffsetY to 0.0.
		CameraFraming.Evaluation fixed = CameraFraming.evaluate(
				0.0, 74.5, 0.0, 0.0, 55.0 + farBelow.deltaPitch(), 0.0, 70.0, CameraFraming.SIXTEEN_BY_NINE, runway);
		assertEquals(0.0, fixed.centerOffsetY(), 1e-6);
		assertFalse(fixed.issues().contains("off_center"));
	}

	@Test
	void rolledCameraHintIncludesFull3dShiftAndBothAngles() {
		// Camera (0, 64, 0), yaw=0, pitch=0, roll=90, target (0, 68, 15).
		CameraFraming.Box high = CameraFraming.Box.fromTarget(0.0, 68.0, 15.0, 1.0, 2.0);
		CameraFraming.Evaluation rolled = CameraFraming.evaluate(
				0.0, 64.0, 0.0, 0.0, 0.0, 90.0, 70.0, CameraFraming.Aspect.parse("1:1"), high);
		assertTrue(rolled.centerOffsetX() > 0.30);
		assertEquals(0.0, rolled.centerOffsetY(), 1e-6);
		assertTrue(rolled.issues().contains("off_center"));
		assertTrue(rolled.deltaPitch() < -14.0);
		// Hint must not drop the vertical shift or pitch correction.
		assertTrue(rolled.hints().stream().anyMatch(h ->
				h.contains("right of center") && h.contains("+Y (up)") && h.contains("tilt pitch by -14.9°")),
				rolled.hints().toString());

		// Applying deltaYaw and deltaPitch centers the rolled camera on the target.
		CameraFraming.Evaluation recentered = CameraFraming.evaluate(
				0.0, 64.0, 0.0, rolled.deltaYaw(), rolled.deltaPitch(), 90.0, 70.0, CameraFraming.Aspect.parse("1:1"), high);
		assertEquals(0.0, recentered.centerOffsetX(), 0.01);
		assertEquals(0.0, recentered.centerOffsetY(), 0.01);
		assertFalse(recentered.issues().contains("off_center"));
	}

	@Test
	void recommendedDistanceUsesDesiredDirectionToTargetRatherThanCurrentYaw() {
		// Wide 20x6x4 facade facing north/south, centered at (0, 67, 0); camera sits 15 blocks north.
		CameraFraming.Box wideFacade = new CameraFraming.Box(-10.0, 64.0, -2.0, 10.0, 70.0, 2.0);
		CameraFraming.Evaluation aimed = CameraFraming.evaluate(
				0.0, 67.0, -15.0, 0.0, 0.0, 0.0, 70.0, CameraFraming.NINE_BY_SIXTEEN, wideFacade);
		// Same camera position but facing sideways (east, yaw=-90) or away (north, yaw=180):
		// recommendedDistance must still size for the wide facade seen along the desired direction.
		CameraFraming.Evaluation sideways = CameraFraming.evaluate(
				0.0, 67.0, -15.0, -90.0, 0.0, 0.0, 70.0, CameraFraming.NINE_BY_SIXTEEN, wideFacade);
		CameraFraming.Evaluation away = CameraFraming.evaluate(
				0.0, 67.0, -15.0, 180.0, 0.0, 0.0, 70.0, CameraFraming.NINE_BY_SIXTEEN, wideFacade);
		assertEquals(aimed.recommendedDistance(), sideways.recommendedDistance(), 1e-6);
		assertEquals(aimed.recommendedDistance(), away.recommendedDistance(), 1e-6);
	}
}
