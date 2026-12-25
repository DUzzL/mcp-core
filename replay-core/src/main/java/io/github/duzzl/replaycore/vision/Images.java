package io.github.duzzl.replaycore.vision;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Image helpers for MCP image content. Pure Java2D without fonts (labels use {@link #drawText} with a
 * built-in pixel font), so it works in headless and game environments alike. Never call on the client thread.
 */
public final class Images {
	private Images() {
	}

	public static byte[] jpeg(BufferedImage image, double quality) throws IOException {
		BufferedImage rgb = image.getType() == BufferedImage.TYPE_INT_RGB ? image : copy(image, BufferedImage.TYPE_INT_RGB);
		Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
		if (!writers.hasNext()) {
			throw new IOException("No JPEG encoder available");
		}
		ImageWriter writer = writers.next();
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try (ImageOutputStream stream = ImageIO.createImageOutputStream(out)) {
			writer.setOutput(stream);
			ImageWriteParam param = writer.getDefaultWriteParam();
			param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
			param.setCompressionQuality((float) Math.max(0.1, Math.min(1.0, quality)));
			writer.write(null, new IIOImage(rgb, null, null), param);
		} finally {
			writer.dispose();
		}
		return out.toByteArray();
	}

	public static byte[] png(BufferedImage image) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		if (!ImageIO.write(image, "png", out)) {
			throw new IOException("No PNG encoder available");
		}
		return out.toByteArray();
	}

	public static BufferedImage copy(BufferedImage image, int type) {
		BufferedImage result = new BufferedImage(image.getWidth(), image.getHeight(), type);
		Graphics2D g = result.createGraphics();
		g.drawImage(image, 0, 0, null);
		g.dispose();
		return result;
	}

	/** Scales down (never up) to fit into maxWidth x maxHeight, keeping the aspect ratio. */
	public static BufferedImage fit(BufferedImage image, int maxWidth, int maxHeight) {
		double scale = Math.min(1.0, Math.min((double) maxWidth / image.getWidth(), (double) maxHeight / image.getHeight()));
		if (scale >= 1.0) {
			return image;
		}
		int width = Math.max(1, (int) Math.round(image.getWidth() * scale));
		int height = Math.max(1, (int) Math.round(image.getHeight() * scale));
		BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = result.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
		g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
		g.drawImage(image, 0, 0, width, height, null);
		g.dispose();
		return result;
	}

	/** Supported preview framing guide overlays (drawn onto preview images only, never into video). */
	public static final List<String> GUIDE_TYPES = List.of("center", "thirds", "safe_9x16", "safe_16x9");

	/**
	 * Grid of frames, numbered 1..n in their top-left corner, scaled so the sheet fits maxWidth x maxHeight.
	 */
	public static BufferedImage contactSheet(List<BufferedImage> frames, int columns, int maxWidth, int maxHeight) {
		return contactSheet(frames, columns, maxWidth, maxHeight, List.of());
	}

	/** Grid of frames with optional framing guide overlays drawn crisply per tile before tile numbers. */
	public static BufferedImage contactSheet(List<BufferedImage> frames, int columns, int maxWidth, int maxHeight, List<String> guides) {
		if (frames.isEmpty()) {
			throw new IllegalArgumentException("no frames");
		}
		int cols = Math.max(1, Math.min(columns, frames.size()));
		int rows = (frames.size() + cols - 1) / cols;
		int gap = 4;
		BufferedImage first = frames.getFirst();
		double scale = Math.min(1.0, Math.min((double) (maxWidth - gap * (cols + 1)) / (cols * first.getWidth()),
				(double) (maxHeight - gap * (rows + 1)) / (rows * first.getHeight())));
		int tileWidth = Math.max(1, (int) (first.getWidth() * scale));
		int tileHeight = Math.max(1, (int) (first.getHeight() * scale));
		BufferedImage sheet = new BufferedImage(cols * tileWidth + gap * (cols + 1), rows * tileHeight + gap * (rows + 1),
				BufferedImage.TYPE_INT_RGB);
		Graphics2D g = sheet.createGraphics();
		g.setColor(new Color(24, 24, 24));
		g.fillRect(0, 0, sheet.getWidth(), sheet.getHeight());
		g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
		for (int i = 0; i < frames.size(); i++) {
			int x = gap + (i % cols) * (tileWidth + gap);
			int y = gap + (i / cols) * (tileHeight + gap);
			g.drawImage(frames.get(i), x, y, tileWidth, tileHeight, null);
			if (guides != null && !guides.isEmpty()) {
				drawGuides(g, x, y, tileWidth, tileHeight, guides);
			}
			drawText(sheet, Integer.toString(i + 1), x + 3, y + 3, Math.max(2, tileHeight / 60), 0xFFFFFF);
		}
		g.dispose();
		return sheet;
	}

	// ---- tiny pixel font: digits only, 3x5 cells ----

	private static final int ROW_GAP = 4;

	public static int[] rowTileSize(int width, int height, int rows, int cols, int maxWidth, int maxHeight) {
		double scale = Math.min(1.0, Math.min((double) (maxWidth - ROW_GAP * (cols + 1)) / (cols * width),
				(double) (maxHeight - ROW_GAP * (rows + 1)) / (rows * height)));
		return new int[]{Math.max(1, (int) (width * scale)), Math.max(1, (int) (height * scale))};
	}

	/**
	 * One row per shot, its frames left to right; the first frame of each row carries the row's label (digits only,
	 * e.g. the number of shot ID sh12), in yellow.
	 */
	public static BufferedImage rowSheet(List<List<BufferedImage>> rows, List<String> labels, int maxWidth, int maxHeight) {
		return rowSheet(rows, labels, maxWidth, maxHeight, List.of());
	}

	/** One row per shot with optional framing guide overlays drawn per tile before row labels. */
	public static BufferedImage rowSheet(List<List<BufferedImage>> rows, List<String> labels, int maxWidth, int maxHeight, List<String> guides) {
		if (rows.isEmpty() || rows.getFirst().isEmpty()) {
			throw new IllegalArgumentException("no frames");
		}
		int cols = rows.stream().mapToInt(List::size).max().orElse(1);
		int gap = ROW_GAP;
		BufferedImage first = rows.getFirst().getFirst();
		int[] tile = rowTileSize(first.getWidth(), first.getHeight(), rows.size(), cols, maxWidth, maxHeight);
		int tileWidth = tile[0];
		int tileHeight = tile[1];
		BufferedImage sheet = new BufferedImage(cols * tileWidth + gap * (cols + 1), rows.size() * tileHeight + gap * (rows.size() + 1),
				BufferedImage.TYPE_INT_RGB);
		Graphics2D g = sheet.createGraphics();
		g.setColor(new Color(24, 24, 24));
		g.fillRect(0, 0, sheet.getWidth(), sheet.getHeight());
		g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
		for (int r = 0; r < rows.size(); r++) {
			int y = gap + r * (tileHeight + gap);
			for (int c = 0; c < rows.get(r).size(); c++) {
				int x = gap + c * (tileWidth + gap);
				g.drawImage(rows.get(r).get(c), x, y, tileWidth, tileHeight, null);
				if (guides != null && !guides.isEmpty()) {
					drawGuides(g, x, y, tileWidth, tileHeight, guides);
				}
			}
			drawText(sheet, labels.get(r), gap + 3, y + 3, Math.max(2, Math.min(tileHeight, tileWidth) / 50), 0xFFE040);
		}
		g.dispose();
		return sheet;
	}

	/** Draws thin framing guide overlays onto an image in place (preview only, never rendered into video). */
	public static void drawGuides(BufferedImage image, List<String> guides) {
		if (image == null || guides == null || guides.isEmpty()) {
			return;
		}
		Graphics2D g = image.createGraphics();
		drawGuides(g, 0, 0, image.getWidth(), image.getHeight(), guides);
		g.dispose();
	}

	/** Draws thin framing guide overlays inside the rectangle {@code (x, y, width, height)}. */
	public static void drawGuides(Graphics2D g, int x, int y, int width, int height, List<String> guides) {
		if (guides == null || guides.isEmpty() || width < 4 || height < 4) {
			return;
		}
		Graphics2D cg = (Graphics2D) g.create();
		cg.setClip(x, y, width, height);
		cg.setStroke(new BasicStroke(1.0f));
		for (String guide : guides) {
			if (guide == null) {
				continue;
			}
			switch (guide) {
				case "thirds" -> {
					int x1 = x + width / 3;
					int x2 = x + (2 * width) / 3;
					int y1 = y + height / 3;
					int y2 = y + (2 * height) / 3;
					drawCrispLine(cg, x1, y, x1, y + height - 1, new Color(255, 255, 255, 165), new Color(0, 0, 0, 110));
					drawCrispLine(cg, x2, y, x2, y + height - 1, new Color(255, 255, 255, 165), new Color(0, 0, 0, 110));
					drawCrispLine(cg, x, y1, x + width - 1, y1, new Color(255, 255, 255, 165), new Color(0, 0, 0, 110));
					drawCrispLine(cg, x, y2, x + width - 1, y2, new Color(255, 255, 255, 165), new Color(0, 0, 0, 110));
				}
				case "center" -> {
					int cx = x + width / 2;
					int cy = y + height / 2;
					drawCrispLine(cg, cx, y, cx, y + height - 1, new Color(110, 240, 255, 160), new Color(0, 0, 0, 115));
					drawCrispLine(cg, x, cy, x + width - 1, cy, new Color(110, 240, 255, 160), new Color(0, 0, 0, 115));
					int arm = Math.max(6, Math.min(width, height) / 16);
					cg.setColor(new Color(0, 255, 255, 235));
					cg.drawLine(cx - arm, cy, cx + arm, cy);
					cg.drawLine(cx, cy - arm, cx, cy + arm);
				}
				case "safe_9x16" -> drawSafeAspectBox(cg, x, y, width, height, 9.0 / 16.0, new Color(255, 214, 10, 220));
				case "safe_16x9" -> drawSafeAspectBox(cg, x, y, width, height, 16.0 / 9.0, new Color(52, 199, 255, 220));
				default -> {
					// Unknown guide name ignored.
				}
			}
		}
		cg.dispose();
	}

	private static void drawSafeAspectBox(Graphics2D g, int x, int y, int width, int height, double targetRatio, Color color) {
		double currentRatio = (double) width / height;
		int boxW;
		int boxH;
		if (currentRatio > targetRatio) {
			boxH = height;
			boxW = Math.max(2, (int) Math.round(height * targetRatio));
		} else {
			boxW = width;
			boxH = Math.max(2, (int) Math.round(width / targetRatio));
		}
		int rx = x + (width - boxW) / 2;
		int ry = y + (height - boxH) / 2;
		int rw = Math.max(1, boxW - 1);
		int rh = Math.max(1, boxH - 1);
		g.setColor(new Color(0, 0, 0, 140));
		g.drawRect(rx + 1, ry + 1, Math.max(1, rw - 2), Math.max(1, rh - 2));
		g.setColor(color);
		g.drawRect(rx, ry, rw, rh);
	}

	private static void drawCrispLine(Graphics2D g, int x1, int y1, int x2, int y2, Color fg, Color shadow) {
		g.setColor(shadow);
		if (x1 == x2) {
			g.drawLine(x1 + 1, y1, x2 + 1, y2);
		} else {
			g.drawLine(x1, y1 + 1, x2, y2 + 1);
		}
		g.setColor(fg);
		g.drawLine(x1, y1, x2, y2);
	}

	private static final Map<Character, String> GLYPHS = Map.ofEntries(
			Map.entry('0', "111101101101111"),
			Map.entry('1', "010110010010111"),
			Map.entry('2', "111001111100111"),
			Map.entry('3', "111001111001111"),
			Map.entry('4', "101101111001001"),
			Map.entry('5', "111100111001111"),
			Map.entry('6', "111100111101111"),
			Map.entry('7', "111001001001001"),
			Map.entry('8', "111101111101111"),
			Map.entry('9', "111101111001111"),
			Map.entry('-', "000000111000000"),
			Map.entry('+', "000010111010000"),
			Map.entry('N', "101111111101101"),
			Map.entry('E', "111100110100111"),
			Map.entry('S', "011100010001110"),
			Map.entry('W', "101101111111101"),
			Map.entry('X', "101101010101101"),
			Map.entry('Z', "111001010100111"));

	/** Pixel width of a label rendered by {@link #drawText} (including its 1-cell border). */
	public static int textWidth(String text, int scale) {
		return text.length() * 4 * scale + scale;
	}

	/** Pixel height of a label rendered by {@link #drawText} (including its 1-cell border). */
	public static int textHeight(int scale) {
		return 7 * scale;
	}

	/** Draws supported bitmap glyphs (digits, '-', '+', N/E/S/W/X/Z) with a dark backing box. */
	public static void drawText(BufferedImage image, String text, int x, int y, int scale, int rgb) {
		int width = textWidth(text, scale);
		int height = textHeight(scale);
		for (int py = y; py < Math.min(image.getHeight(), y + height); py++) {
			for (int px = x; px < Math.min(image.getWidth(), x + width); px++) {
				if (px >= 0 && py >= 0) {
					image.setRGB(px, py, 0x000000);
				}
			}
		}
		int cursor = x + scale;
		for (char raw : text.toCharArray()) {
			String glyph = GLYPHS.get(Character.toUpperCase(raw));
			if (glyph != null) {
				for (int row = 0; row < 5; row++) {
					for (int col = 0; col < 3; col++) {
						if (glyph.charAt(row * 3 + col) == '1') {
							fill(image, cursor + col * scale, y + scale + row * scale, scale, rgb);
						}
					}
				}
			}
			cursor += 4 * scale;
		}
	}

	private static void fill(BufferedImage image, int x, int y, int size, int rgb) {
		for (int py = y; py < y + size; py++) {
			for (int px = x; px < x + size; px++) {
				if (px >= 0 && py >= 0 && px < image.getWidth() && py < image.getHeight()) {
					image.setRGB(px, py, rgb);
				}
			}
		}
	}
}
