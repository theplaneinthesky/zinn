package org.zinn.ui;

import org.zinn.core.ZinnSettings;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Paleta TrueColor inmutable de la TUI. Cada token tiene un rol semántico
 * estable para que el renderizado no dependa de colores concretos:
 * {@code background} (fondo global), {@code surface} (fila seleccionada /
 * banda destacada), {@code border}, {@code accent}, {@code highlight},
 * {@code textPrimary}, {@code textMuted}, los tres tonos de letras y los tres
 * tramos de la barra de progreso.
 *
 * {@code background == null} significa que el tema respeta el fondo nativo de
 * la terminal (caso de {@code clasico}). Con {@code trueColor == false} las
 * secuencias RGB se sustituyen por colores ANSI estándar, pensado para
 * terminales que no soportan 24 bits.
 */
public record ThemePalette(
        String id,
        String displayName,
        boolean trueColor,
        String background,
        String surface,
        String border,
        String accent,
        String highlight,
        String textPrimary,
        String textMuted,
        String lyricActive,
        String lyricNeighbor,
        String lyricPast,
        String progressFilled,
        String progressHead,
        String progressEmpty,
        String success,
        String warning,
        String error) {

    /** Colores base usados al derivar una paleta a partir de una portada. */
    private static final String COVER_TEXT_PRIMARY = "#F4F1E8";
    private static final String SUCCESS_HEX = "#6FCF97";
    private static final String WARNING_HEX = "#E3D095";
    private static final String ERROR_HEX = "#E07A7A";

    private static final Map<String, ThemePalette> THEMES = new LinkedHashMap<>();

    static {
        register(medianoche());
        register(clasico());
        register(grafito());
        register(zinnia());
        register(salvia());
        register(cobalto());
    }

    private static void register(ThemePalette palette) {
        THEMES.put(palette.id(), palette);
    }

    /** Tema predeterminado: Medianoche. */
    public static ThemePalette medianoche() {
        String accent = "#7965C1";
        return new ThemePalette(
                ZinnSettings.THEME_MEDIANOCHE, "Medianoche", true,
                "#0B132B", // background
                "#0E2148", // surface
                "#483AA0", // border
                accent,
                "#E3D095", // highlight
                "#F4F1E8", // textPrimary
                "#8E95B8", // textMuted
                blend(accent, "#FFFFFF", 0.30), // lyricActive: variante luminosa del principal
                "#A9AFCE", // lyricNeighbor: más suave
                "#A9AFCE", // lyricPast: mismo tono que el próximo
                accent, // progressFilled
                "#E3D095", // progressHead
                "#483AA0", // progressEmpty
                SUCCESS_HEX, WARNING_HEX, ERROR_HEX);
    }

    /**
     * Preset minimalista sin secuencias RGB y con fondo nativo de la terminal
     * para no teñir la pantalla completa.
     */
    public static ThemePalette clasico() {
        return new ThemePalette(
                ZinnSettings.THEME_CLASICO, "Clásico Terminal", false,
                null,       // background: respeta el fondo real de la terminal
                "#555555",  // surface
                "#E0E0E0",  // border
                "#5FAFD7",  // accent
                "#FFFFFF",  // highlight
                "#FFFFFF",  // textPrimary
                "#A0A0A0",  // textMuted
                "#5FAFD7",  // lyricActive: azul limpio del tema
                "#A0A0A0",  // lyricNeighbor: gris puro (evita magenta en ansi16)
                "#A0A0A0",  // lyricPast: mismo tono que el próximo
                "#5FAFD7",  // progressFilled
                "#FFFFFF",  // progressHead
                "#404040",  // progressEmpty
                "#00D787", "#FFFF5F", "#FF5F5F");
    }

    /** Grafito cálido: reemplaza al antiguo tema {@code oceano}. */
    public static ThemePalette grafito() {
        String accent = "#D4A373";
        return new ThemePalette(
                ZinnSettings.THEME_GRAFITO, "Grafito Cálido", true,
                "#121216", // background
                "#1E1E26", // surface
                "#3D3D4D", // border
                accent,
                "#FAF3DD", // highlight
                "#ECEAE4", // textPrimary
                "#9C99A8", // textMuted
                blend(accent, "#FFFFFF", 0.30), // lyricActive
                "#ABA8B8", // lyricNeighbor: más suave
                "#ABA8B8", // lyricPast: mismo tono que el próximo
                accent, // progressFilled
                "#FAF3DD", // progressHead
                "#3D3D4D", // progressEmpty
                SUCCESS_HEX, WARNING_HEX, ERROR_HEX);
    }

    /** Zinnia Naranja: fondo carbón con un único naranja vívido. */
    public static ThemePalette zinnia() {
        String background = "#141110";
        String accent = "#FF6B2B";
        String textPrimary = "#F3ECE7";
        return new ThemePalette(
                ZinnSettings.THEME_ZINNIA, "Zinnia Naranja", true,
                background,
                "#231A16", // surface
                "#4E3429", // border
                accent,
                blend(accent, "#FFFFFF", 0.30), // highlight
                textPrimary,
                blend(textPrimary, background, 0.45), // textMuted
                "#FF7A3D", // lyricActive
                "#A69A94", // lyricNeighbor
                "#A69A94", // lyricPast: mismo tono que el próximo
                accent, // progressFilled
                blend(accent, "#FFFFFF", 0.30), // progressHead
                "#4E3429", // progressEmpty
                SUCCESS_HEX, WARNING_HEX, ERROR_HEX);
    }

    /** Salvia Nocturna: fondo carbón con un verde esmeralda suave. */
    public static ThemePalette salvia() {
        String background = "#101513";
        String accent = "#4EC991";
        String textPrimary = "#E8F1EC";
        return new ThemePalette(
                ZinnSettings.THEME_SALVIA, "Salvia Nocturna", true,
                background,
                "#192420", // surface
                "#2F463C", // border
                accent,
                blend(accent, "#FFFFFF", 0.30), // highlight
                textPrimary,
                blend(textPrimary, background, 0.45), // textMuted
                "#5AD49D", // lyricActive
                "#95A69E", // lyricNeighbor
                "#95A69E", // lyricPast: mismo tono que el próximo
                accent, // progressFilled
                blend(accent, "#FFFFFF", 0.30), // progressHead
                "#2F463C", // progressEmpty
                SUCCESS_HEX, WARNING_HEX, ERROR_HEX);
    }

    /** Cobalto Puro: fondo carbón con un azul limpio. */
    public static ThemePalette cobalto() {
        String background = "#10131A";
        String accent = "#4D9BFF";
        String textPrimary = "#EAEFF7";
        return new ThemePalette(
                ZinnSettings.THEME_COBALTO, "Cobalto Puro", true,
                background,
                "#19202E", // surface
                "#2F3E59", // border
                accent,
                blend(accent, "#FFFFFF", 0.30), // highlight
                textPrimary,
                blend(textPrimary, background, 0.45), // textMuted
                "#63A8FF", // lyricActive
                "#95A0B3", // lyricNeighbor
                "#95A0B3", // lyricPast: mismo tono que el próximo
                accent, // progressFilled
                blend(accent, "#FFFFFF", 0.30), // progressHead
                "#2F3E59", // progressEmpty
                SUCCESS_HEX, WARNING_HEX, ERROR_HEX);
    }

    /**
     * Fábrica pensada para la fase de portadas pixel-art: recibe los colores
     * base de la imagen y deriva el resto de tokens manteniendo contraste.
     *
     * @param id            identificador estable del tema
     * @param displayName   nombre mostrado en Ajustes
     * @param backgroundHex fondo global de la pantalla
     * @param surfaceHex    fondo de la fila seleccionada
     * @param borderHex     color de bordes
     * @param accentHex     color de acento
     * @param highlightHex  color de énfasis (letra actual, marca)
     */
    public static ThemePalette fromCoverColors(String id,
                                               String displayName,
                                               String backgroundHex,
                                               String surfaceHex,
                                               String borderHex,
                                               String accentHex,
                                               String highlightHex) {
        String background = normalizeHex(backgroundHex, "#121216");
        String surface = normalizeHex(surfaceHex, background);
        String border = normalizeHex(borderHex, "#3D3D4D");
        String accent = normalizeHex(accentHex, "#D4A373");
        String highlight = normalizeHex(highlightHex, "#FAF3DD");
        return new ThemePalette(
                id != null && !id.isBlank() ? id.trim().toLowerCase(Locale.ROOT) : "portada",
                displayName != null && !displayName.isBlank() ? displayName : "Portada",
                true,
                background,
                surface,
                border,
                accent,
                highlight,
                COVER_TEXT_PRIMARY,
                blend(COVER_TEXT_PRIMARY, background, 0.45),
                blend(accent, "#FFFFFF", 0.30), // lyricActive: variante luminosa del principal
                blend(COVER_TEXT_PRIMARY, background, 0.35), // lyricNeighbor suave
                blend(COVER_TEXT_PRIMARY, background, 0.35), // lyricPast igual que el próximo
                accent,
                highlight,
                border,
                SUCCESS_HEX, WARNING_HEX, ERROR_HEX);
    }

    /**
     * Variante más clara del color principal. Se usa para el título de la
     * canción, el estado {@code ▶ REPRODUCIENDO} y el verso actual.
     */
    public String accentLight() {
        return blend(accent, "#FFFFFF", 0.30);
    }

    /** Verdadero si el tema pinta un fondo global propio. */
    public boolean hasBackground() {
        return background != null && !background.isBlank();
    }

    /** Devuelve una copia con otro color de fondo (usado para el difuminado ambiental). */
    public ThemePalette withBackground(String newBackground) {
        if (newBackground == null || newBackground.isBlank()) {
            return this;
        }
        return new ThemePalette(
                id, displayName, trueColor,
                newBackground, surface, border, accent, highlight,
                textPrimary, textMuted, lyricActive, lyricNeighbor, lyricPast,
                progressFilled, progressHead, progressEmpty,
                success, warning, error);
    }

    /**
     * Devuelve el tema con ese id, con respaldo a Medianoche si falta o es
     * desconocido.
     */
    public static ThemePalette byId(String id) {
        String normalized = ZinnSettings.parseThemeId(id);
        ThemePalette palette = THEMES.get(normalized);
        return palette != null ? palette : THEMES.get(ZinnSettings.DEFAULT_THEME_ID);
    }

    public static ThemePalette defaultTheme() {
        return byId(ZinnSettings.DEFAULT_THEME_ID);
    }

    /** Temas integrados en el orden en que se ofrecen en Ajustes. */
    public static List<ThemePalette> availableThemes() {
        return List.copyOf(THEMES.values());
    }

    /** Siguiente tema del ciclo, útil para alternar con una sola tecla. */
    public static ThemePalette next(String currentId) {
        List<ThemePalette> themes = availableThemes();
        String normalized = ZinnSettings.parseThemeId(currentId);
        for (int index = 0; index < themes.size(); index++) {
            if (themes.get(index).id().equals(normalized)) {
                return themes.get((index + 1) % themes.size());
            }
        }
        return defaultTheme();
    }

    /** Verdadero si el id corresponde a un preset registrado. */
    public static boolean exists(String id) {
        if (id == null || id.isBlank()) {
            return false;
        }
        return THEMES.containsKey(id.trim().toLowerCase(Locale.ROOT).replace('_', '-'));
    }

    private static String normalizeHex(String hex, String fallback) {
        return hex != null && hex.matches("#?[0-9a-fA-F]{6}")
                ? (hex.startsWith("#") ? hex : "#" + hex)
                : fallback;
    }

    /**
     * Mezcla lineal de dos colores {@code #RRGGBB}. {@code ratio} es la
     * proporción del segundo color (0 = primero, 1 = segundo).
     */
    static String blend(String firstHex, String secondHex, double ratio) {
        int[] first = parseHex(firstHex);
        int[] second = parseHex(secondHex);
        if (first == null || second == null) {
            return firstHex;
        }
        double clamped = Math.max(0.0, Math.min(1.0, ratio));
        int red = (int) Math.round(first[0] + (second[0] - first[0]) * clamped);
        int green = (int) Math.round(first[1] + (second[1] - first[1]) * clamped);
        int blue = (int) Math.round(first[2] + (second[2] - first[2]) * clamped);
        return String.format(Locale.ROOT, "#%02X%02X%02X", red, green, blue);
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
}
