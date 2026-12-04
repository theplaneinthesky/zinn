package org.zinn.ui;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Extrae una {@link ThemePalette} armónica a partir de los colores de una
 * portada.
 *
 * <p>La imagen se muestrea a {@code 32×32}, se cuantiza por cubos RGB de 5 bits
 * y se descartan los píxeles casi negros, casi blancos y los grises sin
 * saturación cuando hay color cromático. El acento se elige combinando
 * frecuencia, saturación y luminosidad intermedia; después se ajusta hasta
 * garantizar contraste legible sobre el fondo carbón tintado.</p>
 */
public final class CoverPaletteExtractor {

    /** Resolución de muestreo: suficiente para una paleta y muy rápida. */
    static final int SAMPLE_SIZE = 32;
    /** Contraste mínimo (WCAG AA) del acento frente al fondo. */
    static final double MIN_ACCENT_CONTRAST = 4.5;

    private static final String CARBON_BASE = "#101014";
    private static final String SURFACE_BASE = "#1A1A22";
    private static final String FALLBACK_BACKGROUND = "#121216";
    private static final String FALLBACK_SURFACE = "#1B1B23";
    private static final String FALLBACK_BORDER = "#3A3A46";
    private static final String FALLBACK_ACCENT = "#E6D9C4";
    private static final String FALLBACK_HIGHLIGHT = "#F5EFE4";
    private static final String PALETTE_NAME = "Color del álbum";

    /**
     * Devuelve siempre una paleta utilizable. Sin imagen, o con una portada
     * monocromática, se usa el respaldo carbón + blanco cálido.
     *
     * @param image   portada de origen
     * @param trackId identificador opcional usado para nombrar el tema
     */
    public ThemePalette extract(BufferedImage image, String trackId) {
        String id = dynamicPaletteId(trackId);
        if (image == null || image.getWidth() <= 0 || image.getHeight() <= 0) {
            return fallbackPalette(id);
        }

        Map<Integer, Bucket> buckets = sampleBuckets(image);
        if (buckets.isEmpty()) {
            return fallbackPalette(id);
        }

        Bucket best = null;
        double bestScore = -1.0;
        boolean hasChromatic = false;

        for (Bucket bucket : buckets.values()) {
            double[] rgb = bucket.average();
            float[] hsv = toHsv(rgb);
            boolean chromatic = isChromatic(hsv);
            if (chromatic) {
                hasChromatic = true;
            }
        }
        if (!hasChromatic) {
            return fallbackPalette(id);
        }

        for (Bucket bucket : buckets.values()) {
            double[] rgb = bucket.average();
            float[] hsv = toHsv(rgb);
            if (!isChromatic(hsv)) {
                continue;
            }
            double midtone = 1.0 - Math.min(1.0, Math.abs(hsv[2] - 0.55) / 0.55);
            double score = bucket.count * (0.35 + (hsv[1] * 1.2)) * (0.25 + (0.75 * midtone));
            if (score > bestScore) {
                bestScore = score;
                best = bucket;
            }
        }
        if (best == null) {
            return fallbackPalette(id);
        }

        String accent = refinedAccent(best.average());
        String background = ThemePalette.blend(CARBON_BASE, accent, 0.12);
        accent = ensureReadableAccent(accent, background);
        String surface = ThemePalette.blend(SURFACE_BASE, accent, 0.18);
        String border = ThemePalette.blend(background, accent, 0.40);
        String highlight = ThemePalette.blend(accent, "#FFFFFF", 0.32);

        return ThemePalette.fromCoverColors(id, PALETTE_NAME,
                background, surface, border, accent, highlight);
    }

    /**
     * Genera un degradado vertical suave (efecto difuminado ambiental) a partir
     * de los colores superior e inferior de la portada, oscurecidos sobre una
     * base carbón para garantizar la legibilidad de letras y controles.
     */
    public List<String> extractAmbientGradient(BufferedImage image, int totalRows) {
        int rows = Math.max(1, totalRows);
        List<String> gradient = new ArrayList<>(rows);
        if (image == null || image.getWidth() <= 0 || image.getHeight() <= 0) {
            for (int i = 0; i < rows; i++) {
                gradient.add(CARBON_BASE);
            }
            return gradient;
        }

        BufferedImage sample = scaleSquare(image, 16);
        String topTone = averageRegionHex(sample, 0, 8);
        String bottomTone = averageRegionHex(sample, 8, 16);
        String topBg = ThemePalette.blend(CARBON_BASE, topTone, 0.30);
        String midBg = ThemePalette.blend(CARBON_BASE, bottomTone, 0.16);
        String lowBg = ThemePalette.blend(CARBON_BASE, bottomTone, 0.05);

        for (int i = 0; i < rows; i++) {
            double t = rows == 1 ? 0.0 : (double) i / (double) (rows - 1);
            String color = t <= 0.55
                    ? ThemePalette.blend(topBg, midBg, t / 0.55)
                    : ThemePalette.blend(midBg, lowBg, (t - 0.55) / 0.45);
            gradient.add(color);
        }
        return gradient;
    }

    private static String averageRegionHex(BufferedImage sample, int yStart, int yEnd) {
        long sumR = 0, sumG = 0, sumB = 0;
        int count = 0;
        for (int y = Math.max(0, yStart); y < Math.min(sample.getHeight(), yEnd); y++) {
            for (int x = 0; x < sample.getWidth(); x++) {
                int rgb = sample.getRGB(x, y);
                sumR += (rgb >> 16) & 0xFF;
                sumG += (rgb >> 8) & 0xFF;
                sumB += rgb & 0xFF;
                count++;
            }
        }
        if (count == 0) {
            return CARBON_BASE;
        }
        int r = clamp((int) (sumR / count), 0, 255);
        int g = clamp((int) (sumG / count), 0, 255);
        int b = clamp((int) (sumB / count), 0, 255);
        return String.format(Locale.ROOT, "#%02X%02X%02X", r, g, b);
    }

    private static Map<Integer, Bucket> sampleBuckets(BufferedImage image) {
        BufferedImage sample = scaleSquare(image, SAMPLE_SIZE);
        Map<Integer, Bucket> buckets = new HashMap<>();
        for (int y = 0; y < sample.getHeight(); y++) {
            for (int x = 0; x < sample.getWidth(); x++) {
                int rgb = sample.getRGB(x, y);
                int red = (rgb >> 16) & 0xFF;
                int green = (rgb >> 8) & 0xFF;
                int blue = rgb & 0xFF;
                int key = ((red >> 3) << 10) | ((green >> 3) << 5) | (blue >> 3);
                buckets.computeIfAbsent(key, ignored -> new Bucket())
                        .add(red, green, blue);
            }
        }
        return buckets;
    }

    /** Escala el cuadrado central de la imagen a {@code size × size}. */
    private static BufferedImage scaleSquare(BufferedImage image, int size) {
        int sourceWidth = Math.max(1, image.getWidth());
        int sourceHeight = Math.max(1, image.getHeight());
        int side = Math.min(sourceWidth, sourceHeight);
        int left = (sourceWidth - side) / 2;
        int top = (sourceHeight - side) / 2;

        BufferedImage scaled = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = scaled.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(image, 0, 0, size, size,
                    left, top, left + side, top + side, null);
        } finally {
            graphics.dispose();
        }
        return scaled;
    }

    /**
     * Refuerza la saturación y eleva el brillo para obtener acentos vívidos
     * fieles a la portada, evitando tonos grisáceos o apagados.
     */
    private static String refinedAccent(double[] rgb) {
        float[] hsv = toHsv(rgb);
        float saturation = clamp(hsv[1] < 0.72f ? 0.72f : hsv[1], 0.72f, 0.98f);
        float brightness = clamp(hsv[2] < 0.78f ? 0.78f : hsv[2], 0.78f, 0.98f);
        return hex(Color.HSBtoRGB(hsv[0], saturation, brightness));
    }

    /**
     * Garantiza contraste legible preservando la viveza del color: primero sube
     * el brillo (V) en HSV hasta 1.0 manteniendo saturación alta, y solo reduce
     * la saturación suavemente si sigue faltando contraste (p. ej. azul rey).
     */
    private static String ensureReadableAccent(String accent, String background) {
        if (contrast(accent, background) >= MIN_ACCENT_CONTRAST) {
            return accent;
        }
        int[] rgb = parseHex(accent);
        if (rgb == null) {
            return accent;
        }
        float[] hsv = Color.RGBtoHSB(rgb[0], rgb[1], rgb[2], null);
        float hue = hsv[0];
        float saturation = hsv[1];
        float brightness = hsv[2];

        // Paso 1: subir brillo al máximo sin perder saturación.
        for (int step = 0; step < 12 && brightness < 1.0f; step++) {
            brightness = Math.min(1.0f, brightness + 0.04f);
            String candidate = hex(Color.HSBtoRGB(hue, saturation, brightness));
            if (contrast(candidate, background) >= MIN_ACCENT_CONTRAST) {
                return candidate;
            }
        }
        // Paso 2: si aún falta contraste (azules profundos), bajar saturación suavemente.
        String adjusted = hex(Color.HSBtoRGB(hue, saturation, brightness));
        for (int step = 0; step < 16 && contrast(adjusted, background) < MIN_ACCENT_CONTRAST; step++) {
            saturation = Math.max(0.42f, saturation - 0.035f);
            adjusted = hex(Color.HSBtoRGB(hue, saturation, brightness));
        }
        return adjusted;
    }

    static ThemePalette fallbackPalette(String id) {
        return ThemePalette.fromCoverColors(id, PALETTE_NAME,
                FALLBACK_BACKGROUND, FALLBACK_SURFACE, FALLBACK_BORDER,
                FALLBACK_ACCENT, FALLBACK_HIGHLIGHT);
    }

    /** Contraste relativo WCAG entre dos colores {@code #RRGGBB}. */
    static double contrast(String firstHex, String secondHex) {
        double first = relativeLuminance(firstHex);
        double second = relativeLuminance(secondHex);
        double lighter = Math.max(first, second);
        double darker = Math.min(first, second);
        return (lighter + 0.05) / (darker + 0.05);
    }

    static double relativeLuminance(String hex) {
        int[] rgb = parseHex(hex);
        if (rgb == null) {
            return 0.0;
        }
        double red = channelLuminance(rgb[0]);
        double green = channelLuminance(rgb[1]);
        double blue = channelLuminance(rgb[2]);
        return (0.2126 * red) + (0.7152 * green) + (0.0722 * blue);
    }

    private static double channelLuminance(int value) {
        double normalized = value / 255.0;
        return normalized <= 0.03928
                ? normalized / 12.92
                : Math.pow((normalized + 0.055) / 1.055, 2.4);
    }

    private static boolean isChromatic(float[] hsv) {
        if (hsv[1] < 0.18f || hsv[2] < 0.15f) {
            return false;
        }
        // Casi blanco solo se descarta si además es gris; un amarillo vivo
        // sigue siendo un acento válido aunque su brillo sea máximo.
        return !(hsv[2] >= 0.98f && hsv[1] < 0.35f);
    }

    private static float[] toHsv(double[] rgb) {
        int red = clamp((int) Math.round(rgb[0]), 0, 255);
        int green = clamp((int) Math.round(rgb[1]), 0, 255);
        int blue = clamp((int) Math.round(rgb[2]), 0, 255);
        return Color.RGBtoHSB(red, green, blue, null);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String hex(int rgb) {
        return String.format(Locale.ROOT, "#%02X%02X%02X",
                (rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF);
    }

    private static int[] parseHex(String hex) {
        if (hex == null) {
            return null;
        }
        String value = hex.startsWith("#") ? hex.substring(1) : hex;
        if (!value.matches("[0-9a-fA-F]{6}")) {
            return null;
        }
        return new int[] {
                Integer.parseInt(value.substring(0, 2), 16),
                Integer.parseInt(value.substring(2, 4), 16),
                Integer.parseInt(value.substring(4, 6), 16)
        };
    }

    /**
     * Identificador estable y corto derivado de la pista. Sin pista se usa
     * {@code portada}.
     */
    static String dynamicPaletteId(String trackId) {
        if (trackId == null || trackId.isBlank()) {
            return "portada";
        }
        String slug = trackId.trim().toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("(^-+)|(-+$)", "");
        if (slug.isBlank()) {
            return "portada";
        }
        return slug.length() > 24 ? "album-" + slug.substring(0, 24) : "album-" + slug;
    }

    /** Acumulador de un cubo RGB cuantizado. */
    private static final class Bucket {
        private int count;
        private long sumRed;
        private long sumGreen;
        private long sumBlue;

        void add(int red, int green, int blue) {
            count++;
            sumRed += red;
            sumGreen += green;
            sumBlue += blue;
        }

        double[] average() {
            int safeCount = Math.max(1, count);
            return new double[] {
                    (double) sumRed / safeCount,
                    (double) sumGreen / safeCount,
                    (double) sumBlue / safeCount
            };
        }
    }
}
