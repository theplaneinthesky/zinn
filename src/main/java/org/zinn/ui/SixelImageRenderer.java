package org.zinn.ui;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Codifica una carátula redimensionada como imagen real usando el protocolo
 * <b>Sixel</b> ({@code \033P0;1;0q ... \033\\}), soportado nativamente por
 * Windows Terminal y otros emuladores modernos.
 *
 * <p>Usa cuantización adaptativa median-cut (hasta 64 colores) y compresión
 * RLE para producir secuencias compactas y nítidas sin dependencias externas.</p>
 */
public final class SixelImageRenderer {

    /** Relación estándar de una celda monoespaciada (8×16 px). */
    public static final int CELL_PIXEL_WIDTH = 8;
    public static final int CELL_PIXEL_HEIGHT = 16;

    private static final int MAX_PALETTE_COLORS = 64;
    private static final int CACHE_ENTRIES = 12;

    private final Map<String, String> cache = new LinkedHashMap<>(CACHE_ENTRIES * 2, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > CACHE_ENTRIES;
        }
    };

    /**
     * Devuelve la secuencia Sixel cacheada para la portada indicada ajustada al
     * tamaño en celdas {@code columns × rows}.
     */
    public String renderCached(String artworkUrl, BufferedImage image, int columns, int rows) {
        if (image == null || columns <= 0 || rows <= 0) {
            return "";
        }
        String url = artworkUrl == null ? "" : artworkUrl.trim();
        String key = url + '|' + columns + 'x' + rows;
        synchronized (cache) {
            String cached = cache.get(key);
            if (cached != null) {
                return cached;
            }
        }
        String encoded = render(image, columns * CELL_PIXEL_WIDTH, rows * CELL_PIXEL_HEIGHT);
        synchronized (cache) {
            cache.put(key, encoded);
        }
        return encoded;
    }

    /** Codifica una imagen al tamaño exacto en píxeles {@code widthPx × heightPx}. */
    public String render(BufferedImage image, int widthPx, int heightPx) {
        if (image == null || widthPx <= 0 || heightPx <= 0) {
            return "";
        }
        BufferedImage scaled = scaleCenteredSquare(image, widthPx, heightPx);
        int totalPixels = widthPx * heightPx;
        int[] pixels = scaled.getRGB(0, 0, widthPx, heightPx, null, 0, widthPx);

        int[][] palette = buildMedianCutPalette(pixels, MAX_PALETTE_COLORS);
        int[] indexed = new int[totalPixels];
        for (int i = 0; i < totalPixels; i++) {
            indexed[i] = nearestPaletteIndex(pixels[i], palette);
        }

        StringBuilder out = new StringBuilder(totalPixels / 2 + 512);
        // P1=0 (aspect 2:1 por defecto), P2=1 (fondo transparente), P3=0
        out.append("\033P0;1;0q\"1;1;").append(widthPx).append(';').append(heightPx);

        for (int c = 0; c < palette.length; c++) {
            int r = Math.round(palette[c][0] * 100f / 255f);
            int g = Math.round(palette[c][1] * 100f / 255f);
            int b = Math.round(palette[c][2] * 100f / 255f);
            out.append('#').append(c).append(";2;")
                    .append(r).append(';').append(g).append(';').append(b);
        }

        boolean[] usedInBand = new boolean[palette.length];
        byte[] sixelRow = new byte[widthPx];

        for (int bandY = 0; bandY < heightPx; bandY += 6) {
            Arrays.fill(usedInBand, false);
            int bandHeight = Math.min(6, heightPx - bandY);
            for (int dy = 0; dy < bandHeight; dy++) {
                int rowOffset = (bandY + dy) * widthPx;
                for (int x = 0; x < widthPx; x++) {
                    usedInBand[indexed[rowOffset + x]] = true;
                }
            }

            boolean firstColor = true;
            for (int c = 0; c < palette.length; c++) {
                if (!usedInBand[c]) {
                    continue;
                }
                if (!firstColor) {
                    out.append('$');
                }
                firstColor = false;
                out.append('#').append(c);

                for (int x = 0; x < widthPx; x++) {
                    int bits = 0;
                    for (int dy = 0; dy < bandHeight; dy++) {
                        if (indexed[(bandY + dy) * widthPx + x] == c) {
                            bits |= (1 << dy);
                        }
                    }
                    sixelRow[x] = (byte) (bits + 63);
                }
                appendRle(out, sixelRow, widthPx);
            }
            if (bandY + 6 < heightPx) {
                out.append('-');
            }
        }
        out.append("\033\\");
        return out.toString();
    }

    public void clearCache() {
        synchronized (cache) {
            cache.clear();
        }
    }

    private static void appendRle(StringBuilder out, byte[] row, int length) {
        int i = 0;
        while (i < length) {
            byte ch = row[i];
            int run = 1;
            while (i + run < length && row[i + run] == ch) {
                run++;
            }
            if (run >= 4) {
                out.append('!').append(run).append((char) ch);
            } else {
                for (int k = 0; k < run; k++) {
                    out.append((char) ch);
                }
            }
            i += run;
        }
    }

    private static int[][] buildMedianCutPalette(int[] pixels, int maxColors) {
        // Submuestreo ligero si hay muchos píxeles para mantenerlo en pocos ms.
        int step = Math.max(1, pixels.length / 4096);
        int sampleCount = (pixels.length + step - 1) / step;
        int[] sample = new int[sampleCount];
        int idx = 0;
        for (int i = 0; i < pixels.length && idx < sampleCount; i += step) {
            sample[idx++] = pixels[i];
        }

        List<ColorBox> boxes = new ArrayList<>();
        boxes.add(new ColorBox(sample, 0, idx));

        while (boxes.size() < maxColors) {
            int splitIndex = -1;
            int maxSpan = -1;
            for (int i = 0; i < boxes.size(); i++) {
                ColorBox box = boxes.get(i);
                if (box.size() < 2) {
                    continue;
                }
                int span = box.maxChannelSpan();
                if (span > maxSpan) {
                    maxSpan = span;
                    splitIndex = i;
                }
            }
            if (splitIndex < 0 || maxSpan <= 4) {
                break;
            }
            ColorBox target = boxes.remove(splitIndex);
            int channel = target.longestChannel();
            target.sortByChannel(channel);
            int mid = target.start + (target.size() / 2);
            boxes.add(new ColorBox(sample, target.start, mid));
            boxes.add(new ColorBox(sample, mid, target.end));
        }

        int[][] palette = new int[boxes.size()][3];
        for (int i = 0; i < boxes.size(); i++) {
            palette[i] = boxes.get(i).averageRgb();
        }
        return palette;
    }

    private static int nearestPaletteIndex(int rgb, int[][] palette) {
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;
        int best = 0;
        int bestDist = Integer.MAX_VALUE;
        for (int i = 0; i < palette.length; i++) {
            int dr = r - palette[i][0];
            int dg = g - palette[i][1];
            int db = b - palette[i][2];
            int dist = (dr * dr) + (dg * dg) + (db * db);
            if (dist < bestDist) {
                bestDist = dist;
                best = i;
                if (dist == 0) {
                    break;
                }
            }
        }
        return best;
    }

    private static BufferedImage scaleCenteredSquare(BufferedImage image, int width, int height) {
        int sourceWidth = Math.max(1, image.getWidth());
        int sourceHeight = Math.max(1, image.getHeight());
        int size = Math.min(sourceWidth, sourceHeight);
        int left = (sourceWidth - size) / 2;
        int top = (sourceHeight - size) / 2;

        BufferedImage current = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        Graphics2D copy = current.createGraphics();
        try {
            copy.drawImage(image, 0, 0, size, size, left, top, left + size, top + size, null);
        } finally {
            copy.dispose();
        }

        int currentW = size;
        int currentH = size;
        while (currentW / 2 >= width && currentH / 2 >= height) {
            currentW = Math.max(width, currentW / 2);
            currentH = Math.max(height, currentH / 2);
            current = resizeStep(current, currentW, currentH, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        }
        if (currentW != width || currentH != height) {
            current = resizeStep(current, width, height, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        }
        return current;
    }

    private static BufferedImage resizeStep(BufferedImage source, int targetW, int targetH, Object hint) {
        BufferedImage step = new BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = step.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, hint);
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.drawImage(source, 0, 0, targetW, targetH, null);
        } finally {
            graphics.dispose();
        }
        return step;
    }

    private static final class ColorBox {
        private final int[] data;
        private final int start;
        private final int end;
        private int minR = 255, maxR = 0;
        private int minG = 255, maxG = 0;
        private int minB = 255, maxB = 0;

        ColorBox(int[] data, int start, int end) {
            this.data = data;
            this.start = start;
            this.end = end;
            for (int i = start; i < end; i++) {
                int rgb = data[i];
                int r = (rgb >> 16) & 0xFF;
                int g = (rgb >> 8) & 0xFF;
                int b = rgb & 0xFF;
                if (r < minR) minR = r;
                if (r > maxR) maxR = r;
                if (g < minG) minG = g;
                if (g > maxG) maxG = g;
                if (b < minB) minB = b;
                if (b > maxB) maxB = b;
            }
        }

        int size() {
            return end - start;
        }

        int maxChannelSpan() {
            return Math.max(maxR - minR, Math.max(maxG - minG, maxB - minB));
        }

        int longestChannel() {
            int sr = maxR - minR;
            int sg = maxG - minG;
            int sb = maxB - minB;
            if (sr >= sg && sr >= sb) return 0;
            if (sg >= sr && sg >= sb) return 1;
            return 2;
        }

        void sortByChannel(int channel) {
            Integer[] boxed = new Integer[size()];
            for (int i = 0; i < boxed.length; i++) {
                boxed[i] = data[start + i];
            }
            int shift = channel == 0 ? 16 : (channel == 1 ? 8 : 0);
            Arrays.sort(boxed, (a, b) -> Integer.compare((a >> shift) & 0xFF, (b >> shift) & 0xFF));
            for (int i = 0; i < boxed.length; i++) {
                data[start + i] = boxed[i];
            }
        }

        int[] averageRgb() {
            long sumR = 0, sumG = 0, sumB = 0;
            int count = Math.max(1, size());
            for (int i = start; i < end; i++) {
                int rgb = data[i];
                sumR += (rgb >> 16) & 0xFF;
                sumG += (rgb >> 8) & 0xFF;
                sumB += rgb & 0xFF;
            }
            return new int[] {
                    (int) (sumR / count),
                    (int) (sumG / count),
                    (int) (sumB / count)
            };
        }
    }
}
