package org.zinn.ui;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Convierte una carátula en bloques {@code ▀} TrueColor de media altura.
 *
 * <p>Cada celda de terminal representa dos píxeles verticales: el superior se
 * pinta como color de primer plano y el inferior como color de fondo, de modo
 * que una rejilla {@code columnas × filas} equivale a
 * {@code columnas × (filas * 2)} píxeles cuadrados. Las filas miden
 * exactamente {@code columns} columnas visuales y cierran siempre con el fondo
 * del tema activo.</p>
 *
 * <p>En temas sin TrueColor ({@code Clásico Terminal}) se usa un modo degradado
 * de luminancia con {@code ░▒▓█}, sin secuencias RGB.</p>
 */
public final class PixelArtRenderer {

    /** Filas cacheadas; el bucle del reproductor redibuja cada ~300 ms. */
    private static final int CACHE_ENTRIES = 12;
    private static final char[] SHADES = { '░', '▒', '▓', '█' };
    /**
     * Las 7 particiones únicas de un bloque 2×2 (bits: TL=8, TR=4, BL=2, BR=1).
     * Sus complementos se obtienen invirtiendo primer plano y fondo.
     */
    private static final int[] QUADRANT_MASKS = {
            0b1100, // ▀ superior
            0b1010, // ▌ izquierda
            0b1000, // ▘ esquina sup-izq
            0b0100, // ▝ esquina sup-der
            0b0010, // ▖ esquina inf-izq
            0b0001, // ▗ esquina inf-der
            0b1001  // ▚ diagonal
    };
    private static final char[] QUADRANT_CHARS = {
            '▀', '▌', '▘', '▝', '▖', '▗', '▚'
    };

    private final Map<String, List<String>> cache = new LinkedHashMap<>(CACHE_ENTRIES * 2, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, List<String>> eldest) {
            return size() > CACHE_ENTRIES;
        }
    };

    /**
     * Renderiza la imagen sin caché.
     *
     * @param image    carátula de origen; {@code null} devuelve una lista vacía.
     * @param columns  columnas de terminal (ancho del bloque).
     * @param rows     filas de terminal (alto del bloque).
     * @param theme    tema activo, usado para cerrar el fondo de cada fila.
     */
    public List<String> render(BufferedImage image, int columns, int rows, ThemePalette theme) {
        if (image == null || columns <= 0 || rows <= 0) {
            return List.of();
        }
        ThemePalette active = theme != null ? theme : ThemePalette.defaultTheme();
        if (!active.trueColor()) {
            return renderShaded(image, columns, rows, active);
        }
        // Bloques de cuadrante 2×2: cada celda representa 4 subpíxeles reales
        // (doble resolución horizontal y vertical) con enfoque suave para
        // mantener la portada nítida y reconocible.
        BufferedImage scaled = sharpenSubtle(scaleCenteredSquare(image, columns * 2, rows * 2));
        String reset = AnsiStyle.resetToBackground(active);
        List<String> lines = new ArrayList<>(rows);
        for (int row = 0; row < rows; row++) {
            StringBuilder line = new StringBuilder(columns * 32);
            String lastForeground = null;
            String lastBackground = null;
            int py = row * 2;
            for (int column = 0; column < columns; column++) {
                int px = column * 2;
                QuadrantCell cell = bestQuadrant(
                        scaled.getRGB(px, py),
                        scaled.getRGB(px + 1, py),
                        scaled.getRGB(px, py + 1),
                        scaled.getRGB(px + 1, py + 1));
                if (!cell.foreground().equals(lastForeground)) {
                    line.append(AnsiStyle.foreground(cell.foreground()));
                    lastForeground = cell.foreground();
                }
                if (!cell.background().equals(lastBackground)) {
                    line.append(AnsiStyle.background(cell.background()));
                    lastBackground = cell.background();
                }
                line.append(cell.glyph());
            }
            line.append(reset);
            lines.add(line.toString());
        }
        return List.copyOf(lines);
    }

    /**
     * Variante con caché por {@code (url, columnas, filas, fondo del tema)},
     * pensada para no re-escalar la imagen en cada fotograma.
     */
    public List<String> renderCached(String artworkUrl,
                                     BufferedImage image,
                                     int columns,
                                     int rows,
                                     ThemePalette theme) {
        if (image == null || columns <= 0 || rows <= 0) {
            return List.of();
        }
        ThemePalette active = theme != null ? theme : ThemePalette.defaultTheme();
        String url = artworkUrl == null ? "" : artworkUrl.trim();
        String key = url + '|' + columns + 'x' + rows + '|'
                + (active.background() == null ? "" : active.background())
                + '|' + active.trueColor();
        synchronized (cache) {
            List<String> cached = cache.get(key);
            if (cached != null) {
                return cached;
            }
        }
        List<String> rendered = render(image, columns, rows, active);
        synchronized (cache) {
            cache.put(key, rendered);
        }
        return rendered;
    }

    /** Vacía la caché de bloques renderizados (principalmente para pruebas). */
    public void clearCache() {
        synchronized (cache) {
            cache.clear();
        }
    }

    /**
     * Modo degradado ANSI: escala a luminancia y usa los bloques {@code ░▒▓█}
     * con el acento del tema. Nunca emite secuencias TrueColor.
     */
    private List<String> renderShaded(BufferedImage image, int columns, int rows, ThemePalette theme) {
        BufferedImage scaled = scaleCenteredSquare(image, columns, rows);
        String shade = AnsiStyle.fg(theme, theme.accent());
        String reset = AnsiStyle.resetToBackground(theme);
        List<String> lines = new ArrayList<>(rows);
        for (int row = 0; row < rows; row++) {
            StringBuilder line = new StringBuilder(columns + 16);
            line.append(shade);
            for (int column = 0; column < columns; column++) {
                line.append(shadeFor(scaled.getRGB(column, row)));
            }
            line.append(reset);
            lines.add(line.toString());
        }
        return List.copyOf(lines);
    }

    private static char shadeFor(int rgb) {
        int red = (rgb >> 16) & 0xFF;
        int green = (rgb >> 8) & 0xFF;
        int blue = rgb & 0xFF;
        double luminance = ((0.2126 * red) + (0.7152 * green) + (0.0722 * blue)) / 255.0;
        if (luminance < 0.25) {
            return SHADES[0];
        }
        if (luminance < 0.5) {
            return SHADES[1];
        }
        if (luminance < 0.75) {
            return SHADES[2];
        }
        return SHADES[3];
    }

    /**
     * Escala el cuadrado central de la imagen a {@code width × height} mediante
     * reducción progresiva por mitades (evita el aliasing/bloques rotos del
     * escalado directo en Java2D cuando se reduce más de 2×).
     */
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
            current = resizeStep(current, currentW, currentH,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        }
        if (currentW != width || currentH != height) {
            current = resizeStep(current, width, height,
                    RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        }
        return current;
    }

    private static BufferedImage resizeStep(BufferedImage source, int targetW, int targetH,
                                            Object interpolation) {
        BufferedImage step = new BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = step.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, interpolation);
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING,
                    RenderingHints.VALUE_RENDER_QUALITY);
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                    RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.drawImage(source, 0, 0, targetW, targetH, null);
        } finally {
            graphics.dispose();
        }
        return step;
    }

    /**
     * Elige el glifo de cuadrante 2×2 y el par (primer plano, fondo) que
     * minimiza el error cuadrático RGB frente a los 4 subpíxeles reales.
     */
    private static QuadrantCell bestQuadrant(int tl, int tr, int bl, int br) {
        int[] r = { (tl >> 16) & 0xFF, (tr >> 16) & 0xFF, (bl >> 16) & 0xFF, (br >> 16) & 0xFF };
        int[] g = { (tl >> 8) & 0xFF, (tr >> 8) & 0xFF, (bl >> 8) & 0xFF, (br >> 8) & 0xFF };
        int[] b = { tl & 0xFF, tr & 0xFF, bl & 0xFF, br & 0xFF };

        long bestError = Long.MAX_VALUE;
        char bestGlyph = '▀';
        int bestFg = tl;
        int bestBg = bl;

        for (int m = 0; m < QUADRANT_MASKS.length; m++) {
            int mask = QUADRANT_MASKS[m];
            int fgCount = 0;
            int fgR = 0;
            int fgG = 0;
            int fgB = 0;
            int bgCount = 0;
            int bgR = 0;
            int bgG = 0;
            int bgB = 0;
            for (int p = 0; p < 4; p++) {
                boolean inFg = (mask & (8 >> p)) != 0;
                if (inFg) {
                    fgCount++;
                    fgR += r[p];
                    fgG += g[p];
                    fgB += b[p];
                } else {
                    bgCount++;
                    bgR += r[p];
                    bgG += g[p];
                    bgB += b[p];
                }
            }
            int avgFgR = fgR / fgCount;
            int avgFgG = fgG / fgCount;
            int avgFgB = fgB / fgCount;
            int avgBgR = bgR / bgCount;
            int avgBgG = bgG / bgCount;
            int avgBgB = bgB / bgCount;

            long error = 0;
            for (int p = 0; p < 4; p++) {
                boolean inFg = (mask & (8 >> p)) != 0;
                int dr = r[p] - (inFg ? avgFgR : avgBgR);
                int dg = g[p] - (inFg ? avgFgG : avgBgG);
                int db = b[p] - (inFg ? avgFgB : avgBgB);
                error += (long) dr * dr + (long) dg * dg + (long) db * db;
            }
            if (error < bestError) {
                bestError = error;
                bestGlyph = QUADRANT_CHARS[m];
                bestFg = (avgFgR << 16) | (avgFgG << 8) | avgFgB;
                bestBg = (avgBgR << 16) | (avgBgG << 8) | avgBgB;
            }
        }
        return new QuadrantCell(bestGlyph, hex(bestFg), hex(bestBg));
    }

    /** Enfoque sutil (unsharp mask ligero) para devolver nitidez tras el reescalado. */
    private static BufferedImage sharpenSubtle(BufferedImage source) {
        int width = source.getWidth();
        int height = source.getHeight();
        if (width < 3 || height < 3) {
            return source;
        }
        BufferedImage out = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        double amount = 0.35;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int center = source.getRGB(x, y);
                if (x == 0 || y == 0 || x == width - 1 || y == height - 1) {
                    out.setRGB(x, y, center);
                    continue;
                }
                int up = source.getRGB(x, y - 1);
                int down = source.getRGB(x, y + 1);
                int left = source.getRGB(x - 1, y);
                int right = source.getRGB(x + 1, y);

                int cr = (center >> 16) & 0xFF;
                int cg = (center >> 8) & 0xFF;
                int cb = center & 0xFF;
                int avgR = (((up >> 16) & 0xFF) + ((down >> 16) & 0xFF)
                        + ((left >> 16) & 0xFF) + ((right >> 16) & 0xFF)) / 4;
                int avgG = (((up >> 8) & 0xFF) + ((down >> 8) & 0xFF)
                        + ((left >> 8) & 0xFF) + ((right >> 8) & 0xFF)) / 4;
                int avgB = ((up & 0xFF) + (down & 0xFF) + (left & 0xFF) + (right & 0xFF)) / 4;

                int nr = clampByte((int) Math.round(cr + (cr - avgR) * amount));
                int ng = clampByte((int) Math.round(cg + (cg - avgG) * amount));
                int nb = clampByte((int) Math.round(cb + (cb - avgB) * amount));
                out.setRGB(x, y, (nr << 16) | (ng << 8) | nb);
            }
        }
        return out;
    }

    private static int clampByte(int value) {
        return Math.max(0, Math.min(255, value));
    }

    private record QuadrantCell(char glyph, String foreground, String background) {
    }

    private static String hex(int rgb) {
        return String.format(Locale.ROOT, "#%02X%02X%02X",
                (rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF);
    }
}
