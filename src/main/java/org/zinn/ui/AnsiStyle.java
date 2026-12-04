package org.zinn.ui;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Utilidades de estilo ANSI seguras para el redibujado in-place de la TUI.
 *
 * Todas las medidas se hacen en columnas de terminal: las secuencias CSI se
 * ignoran y los caracteres anchos (emoji, CJK) cuentan como dos columnas.
 * Cualquier recorte con {@code …} cierra la secuencia con {@link #RESET} para
 * que el color nunca sangre al borde derecho ni a la línea siguiente.
 */
public final class AnsiStyle {

    public static final String ESC = "\033[";
    public static final String RESET = "\033[0m";
    public static final String BOLD = "\033[1m";
    public static final String DIM = "\033[2m";
    public static final String ITALIC = "\033[3m";
    public static final String UNDERLINE = "\033[4m";

    /** Modificadores de peso aplicables con {@link #styled}. */
    public enum Style {
        BOLD,
        ITALIC,
        DIM,
        UNDERLINE
    }

    private static final Pattern CSI = Pattern.compile("\033\\[[0-9;?]*[A-Za-z]");
    private static final Pattern SGR = Pattern.compile("\033\\[[0-9;]*m");
    private static final Pattern HEX = Pattern.compile("#?([0-9a-fA-F]{6})");

    /** Paleta ANSI estándar usada por los temas sin TrueColor. */
    private static final int[][] ANSI16_RGB = {
            {0, 0, 0}, {205, 49, 49}, {13, 188, 121}, {229, 229, 16},
            {36, 114, 200}, {188, 63, 188}, {17, 168, 205}, {229, 229, 229},
            {102, 102, 102}, {241, 76, 76}, {35, 209, 139}, {245, 245, 67},
            {59, 142, 234}, {214, 112, 214}, {41, 184, 219}, {255, 255, 255}
    };

    private AnsiStyle() {
    }

    /** Secuencia TrueColor de primer plano para {@code #RRGGBB}. */
    public static String foreground(String hex) {
        int[] rgb = parseHex(hex);
        if (rgb == null) {
            return "";
        }
        return ESC + "38;2;" + rgb[0] + ";" + rgb[1] + ";" + rgb[2] + "m";
    }

    /** Secuencia TrueColor de fondo para {@code #RRGGBB}. */
    public static String background(String hex) {
        int[] rgb = parseHex(hex);
        if (rgb == null) {
            return "";
        }
        return ESC + "48;2;" + rgb[0] + ";" + rgb[1] + ";" + rgb[2] + "m";
    }

    /** Alias directo de {@link #background(String)}. */
    public static String bg(String hex) {
        return background(hex);
    }

    /**
     * Primer plano según el tema: TrueColor cuando el tema lo permite y color
     * ANSI estándar (16 colores) para presets minimalistas.
     */
    public static String fg(ThemePalette theme, String hex) {
        if (theme == null || theme.trueColor()) {
            return foreground(hex);
        }
        return ansi16(hex, false);
    }

    /** Fondo según el tema, con la misma regla que {@link #fg(ThemePalette, String)}. */
    public static String bg(ThemePalette theme, String hex) {
        if (theme == null || theme.trueColor()) {
            return background(hex);
        }
        return ansi16(hex, true);
    }

    /** Secuencia de fondo global del tema, o cadena vacía si no define uno. */
    public static String lineBackground(ThemePalette theme) {
        if (theme == null || !theme.hasBackground()) {
            return "";
        }
        return bg(theme, theme.background());
    }

    /**
     * Reset que vuelve al fondo del tema en lugar de al fondo nativo. Evita los
     * "huecos negros" que dejaría un {@code \033[0m} en medio de una tarjeta.
     */
    public static String resetToBackground(ThemePalette theme) {
        return RESET + lineBackground(theme);
    }

    /**
     * Aplica color de primer plano y/o fondo más un conjunto de modificadores
     * de peso. Cierra siempre volviendo al fondo del tema.
     */
    public static String styled(ThemePalette theme, String fgHex, String text, Style... styles) {
        return styledOn(theme, fgHex, null, text, styles);
    }

    /** Igual que {@link #styled} pero pinta también el fondo indicado. */
    public static String styledOn(ThemePalette theme, String fgHex, String bgHex, String text,
                                  Style... styles) {
        StringBuilder builder = new StringBuilder();
        if (fgHex != null && !fgHex.isBlank()) {
            builder.append(fg(theme, fgHex));
        }
        if (bgHex != null && !bgHex.isBlank()) {
            builder.append(bg(theme, bgHex));
        }
        if (styles != null) {
            for (Style style : styles) {
                if (style != null) {
                    builder.append(switch (style) {
                        case BOLD -> BOLD;
                        case ITALIC -> ITALIC;
                        case DIM -> DIM;
                        case UNDERLINE -> UNDERLINE;
                    });
                }
            }
        }
        builder.append(safe(text)).append(resetToBackground(theme));
        return builder.toString();
    }

    // --- Helpers semánticos de jerarquía tipográfica -------------------------

    public static String brand(ThemePalette theme, String text) {
        return styled(theme, theme.accent(), text, Style.BOLD);
    }

    public static String trackTitle(ThemePalette theme, String text) {
        return styled(theme, theme.accent(), text, Style.BOLD);
    }

    public static String artist(ThemePalette theme, String text) {
        return styled(theme, theme.lyricNeighbor(), text);
    }

    public static String album(ThemePalette theme, String text) {
        return styled(theme, theme.textMuted(), text, Style.ITALIC);
    }

    public static String lyricPast(ThemePalette theme, String text) {
        // Mismo tono que los versos próximos: pasado y futuro enmarcan
        // simétricamente al verso actual, que es el único protagonista.
        return styled(theme, theme.lyricNeighbor(), text);
    }

    public static String lyricCurrent(ThemePalette theme, String text) {
        return styled(theme, theme.lyricActive(), text, Style.BOLD);
    }

    public static String lyricUpcoming(ThemePalette theme, String text) {
        return styled(theme, theme.lyricNeighbor(), text);
    }

    public static String selectedRow(ThemePalette theme, String text) {
        return styledOn(theme, theme.textPrimary(), theme.surface(), text, Style.BOLD);
    }

    public static String keyHint(ThemePalette theme, String text) {
        return styled(theme, theme.accent(), text);
    }

    public static String bold(String text) {
        return BOLD + safe(text) + RESET;
    }

    public static String dim(String text) {
        return DIM + safe(text) + RESET;
    }

    public static String italic(String text) {
        return ITALIC + safe(text) + RESET;
    }

    public static String reset() {
        return RESET;
    }

    /** Elimina cualquier secuencia CSI del texto. */
    public static String stripAnsi(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        return CSI.matcher(text).replaceAll("");
    }

    /** Ancho visual en columnas, ignorando ANSI y respetando caracteres anchos. */
    public static int visibleWidth(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        String plain = stripAnsi(text);
        int width = 0;
        for (int index = 0; index < plain.length(); ) {
            int codePoint = plain.codePointAt(index);
            width += codePointWidth(codePoint);
            index += Character.charCount(codePoint);
        }
        return width;
    }

    /**
     * Recorta a {@code maxColumns} columnas conservando las secuencias ANSI.
     * Si hay recorte añade {@code …} y termina siempre en {@link #RESET}.
     */
    public static String fitToWidth(String text, int maxColumns) {
        return fitToWidth(text, maxColumns, null);
    }

    /**
     * Recorta a {@code maxColumns} columnas conservando las secuencias ANSI.
     * Si se indica {@code theme}, restaura el fondo del tema tras el {@code …}
     * para evitar parches negros en el resto de la fila.
     */
    public static String fitToWidth(String text, int maxColumns, ThemePalette theme) {
        if (text == null || text.isEmpty() || maxColumns <= 0) {
            return "";
        }
        if (visibleWidth(text) <= maxColumns) {
            return text;
        }

        int budget = Math.max(0, maxColumns - 1); // Una columna para el recorte.
        int used = 0;
        StringBuilder fitted = new StringBuilder();
        StringBuilder activeSgr = new StringBuilder();
        boolean truncated = false;

        for (int index = 0; index < text.length(); ) {
            char current = text.charAt(index);
            if (current == '\033' && index + 1 < text.length() && text.charAt(index + 1) == '[') {
                Matcher matcher = SGR.matcher(text);
                matcher.region(index, text.length());
                if (matcher.lookingAt()) {
                    String sequence = matcher.group();
                    fitted.append(sequence);
                    if (RESET.equals(sequence) || "\033[m".equals(sequence)) {
                        activeSgr.setLength(0);
                    } else {
                        activeSgr.append(sequence);
                    }
                    index = matcher.end();
                    continue;
                }
                // Otra secuencia CSI (cursor, borrado...): se copia sin medirla.
                Matcher csi = CSI.matcher(text);
                csi.region(index, text.length());
                if (csi.lookingAt()) {
                    fitted.append(csi.group());
                    index = csi.end();
                    continue;
                }
            }

            int codePoint = text.codePointAt(index);
            int width = codePointWidth(codePoint);
            if (used + width > budget) {
                truncated = true;
                break;
            }
            fitted.appendCodePoint(codePoint);
            used += width;
            index += Character.charCount(codePoint);
        }

        if (!truncated) {
            return fitted.toString();
        }
        String tailReset = theme != null ? resetToBackground(theme) : RESET;
        fitted.append(activeSgr).append('…').append(tailReset);
        return fitted.toString();
    }

    /** Rellena con espacios hasta {@code width} columnas, recortando si sobra. */
    public static String padRight(String text, int width) {
        if (width <= 0) {
            return "";
        }
        String fitted = fitToWidth(text, width);
        int current = visibleWidth(fitted);
        if (current >= width) {
            return fitted;
        }
        return fitted + " ".repeat(width - current);
    }

    /** Centra visualmente el texto en {@code width} columnas. */
    public static String center(String text, int width) {
        if (width <= 0) {
            return "";
        }
        String fitted = fitToWidth(text, width);
        int current = visibleWidth(fitted);
        int padding = Math.max(0, width - current);
        int left = padding / 2;
        int right = padding - left;
        return " ".repeat(left) + fitted + " ".repeat(right);
    }

    /**
     * Cierra cualquier estilo activo. Si el texto ya termina en una secuencia
     * SGR (por ejemplo {@code \033[0m} o un fondo repintado con
     * {@link #resetToBackground}) se deja intacto para no perder el fondo del
     * tema.
     */
    public static String ensureClosed(String text) {
        if (text == null) {
            return "";
        }
        if (!text.contains("\033[")) {
            return text;
        }
        int lastStart = text.lastIndexOf("\033[");
        if (lastStart >= 0) {
            String tail = text.substring(lastStart);
            if (tail.matches("\033\\[[0-9;]*m")) {
                return text;
            }
        }
        return text + RESET;
    }

    static int codePointWidth(int codePoint) {
        if (codePoint == 0) {
            return 0;
        }
        int type = Character.getType(codePoint);
        if (type == Character.NON_SPACING_MARK
                || type == Character.ENCLOSING_MARK
                || type == Character.COMBINING_SPACING_MARK
                || codePoint == 0xFE0F // selector de variación emoji
                || codePoint == 0x200D) { // zero width joiner
            return 0;
        }
        return isWideCodePoint(codePoint) ? 2 : 1;
    }

    private static boolean isWideCodePoint(int codePoint) {
        return (codePoint >= 0x1100 && codePoint <= 0x115F)      // Hangul Jamo
                || (codePoint >= 0x2E80 && codePoint <= 0xA4CF)  // Radicales CJK .. Yi
                || (codePoint >= 0xAC00 && codePoint <= 0xD7A3)  // Sílabas Hangul
                || (codePoint >= 0xF900 && codePoint <= 0xFAFF)  // Ideogramas CJK
                || (codePoint >= 0xFE30 && codePoint <= 0xFE6F)  // Formas CJK
                || (codePoint >= 0xFF00 && codePoint <= 0xFF60)  // Formas de ancho completo
                || (codePoint >= 0xFFE0 && codePoint <= 0xFFE6)
                || (codePoint >= 0x1F300 && codePoint <= 0x1F64F) // Emoji
                || (codePoint >= 0x1F900 && codePoint <= 0x1F9FF)
                || (codePoint >= 0x1FA70 && codePoint <= 0x1FAFF)
                || (codePoint >= 0x20000 && codePoint <= 0x3FFFD);
    }

    private static String ansi16(String hex, boolean background) {
        int[] rgb = parseHex(hex);
        if (rgb == null) {
            return "";
        }
        int bestIndex = 0;
        int bestDistance = Integer.MAX_VALUE;
        for (int index = 0; index < ANSI16_RGB.length; index++) {
            int[] candidate = ANSI16_RGB[index];
            int dr = rgb[0] - candidate[0];
            int dg = rgb[1] - candidate[1];
            int db = rgb[2] - candidate[2];
            int distance = (dr * dr) + (dg * dg) + (db * db);
            if (distance < bestDistance) {
                bestDistance = distance;
                bestIndex = index;
            }
        }
        int code;
        if (background) {
            code = bestIndex < 8 ? 40 + bestIndex : 100 + (bestIndex - 8);
        } else {
            code = bestIndex < 8 ? 30 + bestIndex : 90 + (bestIndex - 8);
        }
        return ESC + code + "m";
    }

    private static int[] parseHex(String hex) {
        if (hex == null) {
            return null;
        }
        Matcher matcher = HEX.matcher(hex.trim());
        if (!matcher.matches()) {
            return null;
        }
        String value = matcher.group(1);
        return new int[] {
                Integer.parseInt(value.substring(0, 2), 16),
                Integer.parseInt(value.substring(2, 4), 16),
                Integer.parseInt(value.substring(4, 6), 16)
        };
    }

    private static String safe(String text) {
        return text == null ? "" : text;
    }
}
