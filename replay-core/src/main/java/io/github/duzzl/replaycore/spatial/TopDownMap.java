package io.github.duzzl.replaycore.spatial;

import io.github.duzzl.replaycore.vision.Images;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.List;

/**
 * Renders a {@link MapGrid} like a Minecraft map (color by surface block, shaded by height difference to the
 * north neighbor) with player paths, markers, optional coordinate grid and optional N/E/S/W compass drawn on top.
 * Unloaded areas are a dark checkerboard.
 */
public final class TopDownMap {
	/** Path colors, cycled per player. */
	public static final int[] PATH_COLORS = {0xFF3B30, 0x34C7FF, 0xFFD60A, 0xBF5AF2, 0x30D158, 0xFF9F0A};

	public record Path(List<double[]> points, int rgb) {
	}

	/** A marker drawn as a filled circle with a dark outline; world x/z. */
	public record Marker(double x, double z, int rgb) {
	}

	private TopDownMap() {
	}

	/** Integer scale so the image is about {@code targetSize} pixels on its longer side (at least 1). */
	public static int scaleFor(MapGrid grid, int targetSize) {
		return Math.max(1, targetSize / Math.max(grid.width(), grid.height()));
	}

	/** Renders terrain, paths and markers with no grid or compass overlay. */
	public static BufferedImage render(MapGrid grid, int scale, List<Path> paths, List<Marker> markers) {
		return render(grid, scale, paths, markers, null, false);
	}

	/**
	 * Renders terrain, optional coordinate grid (every {@code gridStep} blocks with coordinate labels), paths,
	 * markers and optional N/E/S/W compass overlay.
	 */
	public static BufferedImage render(MapGrid grid, int scale, List<Path> paths, List<Marker> markers,
									   Integer gridStep, boolean compass) {
		BufferedImage image = new BufferedImage(grid.width() * scale, grid.height() * scale, BufferedImage.TYPE_INT_RGB);
		for (int iz = 0; iz < grid.height(); iz++) {
			for (int ix = 0; ix < grid.width(); ix++) {
				int index = grid.index(ix, iz);
				int rgb;
				if (!grid.loaded()[index]) {
					rgb = ((ix + iz) & 1) == 0 ? 0x1E1E1E : 0x2A2A2A;
				} else {
					int north = iz > 0 && grid.loaded()[grid.index(ix, iz - 1)] ? grid.heights()[grid.index(ix, iz - 1)] : grid.heights()[index];
					double shade = grid.heights()[index] > north ? 1.0 : grid.heights()[index] < north ? 0.71 : 0.86;
					rgb = shade(grid.colors()[index] == 0 ? 0x7F7F7F : grid.colors()[index], shade);
				}
				for (int py = 0; py < scale; py++) {
					for (int px = 0; px < scale; px++) {
						image.setRGB(ix * scale + px, iz * scale + py, rgb);
					}
				}
			}
		}
		Graphics2D g = image.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

		boolean drawCompass = compass && image.getWidth() >= 56 && image.getHeight() >= 56;
		int compassBoxSize = Math.max(44, Math.min(64, Math.min(image.getWidth(), image.getHeight()) / 7));
		int compassRightReserved = drawCompass ? compassBoxSize + 12 : 0;

		if (gridStep != null && gridStep > 0) {
			drawGrid(image, g, grid, scale, gridStep, compassRightReserved);
		}

		float stroke = Math.max(1.5f, scale * 0.6f);
		for (Path path : paths) {
			if (path.points().size() < 2) {
				continue;
			}
			g.setStroke(new BasicStroke(stroke + 1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
			g.setColor(Color.BLACK);
			drawPolyline(g, grid, scale, path.points());
			g.setStroke(new BasicStroke(stroke, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
			g.setColor(new Color(path.rgb()));
			drawPolyline(g, grid, scale, path.points());
		}
		int radius = Math.max(4, Math.min(8, scale * 2));
		for (Marker marker : markers) {
			int px = toPixelX(grid, scale, marker.x());
			int py = toPixelY(grid, scale, marker.z());
			g.setColor(Color.BLACK);
			g.fillOval(px - radius - 1, py - radius - 1, 2 * radius + 2, 2 * radius + 2);
			g.setColor(new Color(marker.rgb()));
			g.fillOval(px - radius, py - radius, 2 * radius, 2 * radius);
		}
		if (drawCompass) {
			drawCompass(image, g, compassBoxSize);
		}
		g.dispose();
		return image;
	}

	private static void drawGrid(BufferedImage image, Graphics2D g, MapGrid grid, int scale, int gridStep, int compassRightReserved) {
		int imgW = image.getWidth();
		int imgH = image.getHeight();
		int minX = grid.minX();
		int maxXExcl = grid.maxXExclusive();
		int minZ = grid.minZ();
		int maxZExcl = grid.maxZExclusive();

		int textScale = Math.max(1, Math.min(2, Math.min(imgW, imgH) / 240));
		int labelH = Images.textHeight(textScale);

		g.setStroke(new BasicStroke(1.0f));
		// First multiple of gridStep >= minX / minZ.
		int firstX = Math.floorDiv(minX + gridStep - 1, gridStep) * gridStep;
		int firstZ = Math.floorDiv(minZ + gridStep - 1, gridStep) * gridStep;

		for (int gx = firstX; gx < maxXExcl; gx += gridStep) {
			int px = edgePixelX(grid, scale, gx);
			if (px >= 0 && px < imgW) {
				g.setColor(new Color(0, 0, 0, 80));
				if (px + 1 < imgW) {
					g.drawLine(px + 1, 0, px + 1, imgH - 1);
				}
				g.setColor(new Color(255, 255, 255, 130));
				g.drawLine(px, 0, px, imgH - 1);
			}
		}
		for (int gz = firstZ; gz < maxZExcl; gz += gridStep) {
			int py = edgePixelY(grid, scale, gz);
			if (py >= 0 && py < imgH) {
				g.setColor(new Color(0, 0, 0, 80));
				if (py + 1 < imgH) {
					g.drawLine(0, py + 1, imgW - 1, py + 1);
				}
				g.setColor(new Color(255, 255, 255, 130));
				g.drawLine(0, py, imgW - 1, py);
			}
		}

		// X labels along the top edge (skip if overlapping a prior label or the compass).
		boolean hasLastX = false;
		int lastXRight = 0;
		for (int gx = firstX; gx < maxXExcl; gx += gridStep) {
			int px = edgePixelX(grid, scale, gx);
			String label = Integer.toString(gx);
			int lw = Images.textWidth(label, textScale);
			int lx = px + 2;
			if (lx >= 2 && lx + lw < imgW - compassRightReserved && (!hasLastX || lx > lastXRight + 4)) {
				Images.drawText(image, label, lx, 2, textScale, 0xE8F4FF);
				hasLastX = true;
				lastXRight = lx + lw;
			}
		}
		// Z labels along the left edge (start below top X labels).
		int lastZBottom = labelH + 4;
		for (int gz = firstZ; gz < maxZExcl; gz += gridStep) {
			int py = edgePixelY(grid, scale, gz);
			String label = Integer.toString(gz);
			int ly = py + 2;
			if (ly > lastZBottom + 4 && ly + labelH < imgH - 2) {
				Images.drawText(image, label, 2, ly, textScale, 0xE8F4FF);
				lastZBottom = ly + labelH;
			}
		}
	}

	private static void drawCompass(BufferedImage image, Graphics2D g, int size) {
		int margin = 6;
		int bx = image.getWidth() - size - margin;
		int by = margin;
		g.setColor(new Color(18, 18, 22, 190));
		g.fillRoundRect(bx, by, size, size, 8, 8);
		g.setColor(new Color(255, 255, 255, 160));
		g.setStroke(new BasicStroke(1.0f));
		g.drawRoundRect(bx, by, size - 1, size - 1, 8, 8);

		int cx = bx + size / 2;
		int cy = by + size / 2;
		int arm = size / 2 - 14;
		if (arm >= 4) {
			g.setStroke(new BasicStroke(1.5f));
			g.setColor(new Color(220, 220, 220, 220));
			g.drawLine(cx - arm, cy, cx + arm, cy);
			g.drawLine(cx, cy, cx, cy + arm);
			// North arrow (-Z, up) highlighted in red.
			g.setColor(new Color(255, 75, 65, 245));
			g.drawLine(cx, cy, cx, cy - arm);
			g.drawLine(cx, cy - arm, cx - 3, cy - arm + 4);
			g.drawLine(cx, cy - arm, cx + 3, cy - arm + 4);
		}
		int ts = 1;
		int charW = Images.textWidth("N", ts);
		int charH = Images.textHeight(ts);
		Images.drawText(image, "N", cx - charW / 2, by + 2, ts, 0xFF4B41);
		Images.drawText(image, "S", cx - charW / 2, by + size - charH - 2, ts, 0xFFFFFF);
		Images.drawText(image, "W", bx + 2, cy - charH / 2, ts, 0xFFFFFF);
		Images.drawText(image, "E", bx + size - charW - 2, cy - charH / 2, ts, 0xFFFFFF);
	}

	/** Exact pixel coordinate of world block boundary {@code worldX} (left edge of column 0 = pixel 0). */
	public static int edgePixelX(MapGrid grid, int scale, double worldX) {
		return (int) Math.round((worldX - grid.minX()) / grid.step() * scale);
	}

	/** Exact pixel coordinate of world block boundary {@code worldZ} (top edge of row 0 = pixel 0). */
	public static int edgePixelY(MapGrid grid, int scale, double worldZ) {
		return (int) Math.round((worldZ - grid.minZ()) / grid.step() * scale);
	}

	private static void drawPolyline(Graphics2D g, MapGrid grid, int scale, List<double[]> points) {
		int[] xs = new int[points.size()];
		int[] ys = new int[points.size()];
		for (int i = 0; i < points.size(); i++) {
			xs[i] = toPixelX(grid, scale, points.get(i)[0]);
			ys[i] = toPixelY(grid, scale, points.get(i)[1]);
		}
		g.drawPolyline(xs, ys, xs.length);
	}

	public static int toPixelX(MapGrid grid, int scale, double worldX) {
		return edgePixelX(grid, scale, worldX);
	}

	public static int toPixelY(MapGrid grid, int scale, double worldZ) {
		return edgePixelY(grid, scale, worldZ);
	}

	static int shade(int rgb, double factor) {
		int r = (int) (((rgb >> 16) & 0xFF) * factor);
		int g = (int) (((rgb >> 8) & 0xFF) * factor);
		int b = (int) ((rgb & 0xFF) * factor);
		return (r << 16) | (g << 8) | b;
	}
}
