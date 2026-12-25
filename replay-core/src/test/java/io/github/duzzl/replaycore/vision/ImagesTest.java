package io.github.duzzl.replaycore.vision;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ImagesTest {
	private static BufferedImage solid(int width, int height, int argb, int type) {
		BufferedImage image = new BufferedImage(width, height, type);
		for (int y = 0; y < height; y++) {
			for (int x = 0; x < width; x++) {
				image.setRGB(x, y, argb);
			}
		}
		return image;
	}

	@Test
	void jpegFromArgbKeepsColors() throws Exception {
		byte[] jpeg = Images.jpeg(solid(64, 32, 0xFF3366CC, BufferedImage.TYPE_INT_ARGB), 0.9);
		assertEquals((byte) 0xFF, jpeg[0]);
		assertEquals((byte) 0xD8, jpeg[1]);
		BufferedImage back = ImageIO.read(new ByteArrayInputStream(jpeg));
		int rgb = back.getRGB(32, 16);
		assertTrue(Math.abs(((rgb >> 16) & 0xFF) - 0x33) < 8 && Math.abs((rgb & 0xFF) - 0xCC) < 8, Integer.toHexString(rgb));
	}

	@Test
	void pngRoundTrip() throws Exception {
		byte[] png = Images.png(solid(10, 10, 0xFF00FF00, BufferedImage.TYPE_INT_RGB));
		assertEquals(0xFF00FF00, ImageIO.read(new ByteArrayInputStream(png)).getRGB(5, 5));
	}

	@Test
	void fitScalesDownOnly() {
		BufferedImage big = solid(1920, 1080, 0xFF000000, BufferedImage.TYPE_INT_RGB);
		BufferedImage fitted = Images.fit(big, 480, 270);
		assertEquals(480, fitted.getWidth());
		assertEquals(270, fitted.getHeight());
		BufferedImage small = solid(100, 50, 0xFF000000, BufferedImage.TYPE_INT_RGB);
		assertTrue(Images.fit(small, 480, 270) == small);
	}

	@Test
	void contactSheetFitsTheBudgetAndNumbersTiles() {
		List<BufferedImage> frames = new ArrayList<>();
		for (int i = 0; i < 16; i++) {
			frames.add(solid(1280, 720, 0xFF808080, BufferedImage.TYPE_INT_RGB));
		}
		BufferedImage sheet = Images.contactSheet(frames, 4, 1600, 1200);
		assertTrue(sheet.getWidth() <= 1600 && sheet.getHeight() <= 1200, sheet.getWidth() + "x" + sheet.getHeight());
		// the label box of tile 1 is dark, its digit pixels white
		assertEquals(0x000000, sheet.getRGB(8, 8) & 0xFFFFFF);
		boolean white = false;
		for (int y = 4; y < 20 && !white; y++) {
			for (int x = 4; x < 20; x++) {
				white |= (sheet.getRGB(x, y) & 0xFFFFFF) == 0xFFFFFF;
			}
		}
		assertTrue(white, "digit drawn");
	}

	@Test
	void drawGuidesRendersCenterThirdsAndSafeBoxes() {
		BufferedImage landscape = solid(320, 180, 0xFF202020, BufferedImage.TYPE_INT_RGB);
		Images.drawGuides(landscape, List.of("center", "thirds", "safe_9x16"));
		// Center crosshair pixel is bright cyan, far corner untouched.
		assertNotEquals(0x202020, landscape.getRGB(160, 90) & 0xFFFFFF);
		assertEquals(0x202020, landscape.getRGB(5, 5) & 0xFFFFFF);
		// Thirds lines at x=106 and y=60.
		assertNotEquals(0x202020, landscape.getRGB(106, 10) & 0xFFFFFF);
		assertNotEquals(0x202020, landscape.getRGB(10, 60) & 0xFFFFFF);
		// 9:16 safe box inside 320x180: boxW = round(180 * 9/16) = 101, rx = (320 - 101)/2 = 109.
		assertNotEquals(0x202020, landscape.getRGB(109, 20) & 0xFFFFFF);

		BufferedImage portrait = solid(180, 320, 0xFF202020, BufferedImage.TYPE_INT_RGB);
		Images.drawGuides(portrait, List.of("safe_16x9"));
		// 16:9 safe box inside 180x320: boxH = round(180 * 9/16) = 101, ry = (320 - 101)/2 = 109.
		assertNotEquals(0x202020, portrait.getRGB(20, 109) & 0xFFFFFF);
		assertEquals(0x202020, portrait.getRGB(20, 20) & 0xFFFFFF);

		// Contact sheet and row sheet accept guides and draw them onto tiles.
		BufferedImage sheet = Images.contactSheet(List.of(solid(160, 90, 0xFF202020, BufferedImage.TYPE_INT_RGB)),
				1, 400, 400, List.of("center"));
		assertNotEquals(0x202020, sheet.getRGB(4 + 80, 4 + 45) & 0xFFFFFF);

		BufferedImage rows = Images.rowSheet(List.of(List.of(solid(160, 90, 0xFF202020, BufferedImage.TYPE_INT_RGB))),
				List.of("1"), 400, 400, List.of("center"));
		assertNotEquals(0x202020, rows.getRGB(4 + 80, 4 + 45) & 0xFFFFFF);
	}

	@Test
	void drawTextSupportsNegativeNumbersAndCompassLetters() {
		BufferedImage img = solid(100, 20, 0xFF101010, BufferedImage.TYPE_INT_RGB);
		Images.drawText(img, "-42NESW", 2, 2, 1, 0xFFFFFF);
		int whitePixels = 0;
		for (int y = 2; y < 10; y++) {
			for (int x = 2; x < 35; x++) {
				if ((img.getRGB(x, y) & 0xFFFFFF) == 0xFFFFFF) {
					whitePixels++;
				}
			}
		}
		assertTrue(whitePixels > 30, "all glyphs should render white pixels, got " + whitePixels);
	}
}
