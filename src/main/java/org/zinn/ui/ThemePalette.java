package org.zinn.ui;

import org.zinn.core.ZinnSettings;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Paleta TrueColor inmutable de la TUI. Cada token tiene un rol semántico
 * estable para que el renderizado no dependa de colores concretos:
 * {@code surface}, {@code border}, {@code accent}, {@code highlight},
 * {@code textPrimary}, {@code textMuted}, los tres tonos de letras y los tres
 * tramos de la barra de progreso.
 *
 * Con {@code trueColor == false} las secuencias RGB se sustituyen por colores
 * ANSI estándar, pensado para terminales que no soportan 24 bits.
 */
public record ThemePalette(
        String id,
        String displayName,
        boolean trueColor,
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

    private static final Map<String, ThemePalette> THEMES = new LinkedHashMap<>();

    static {
        register(medianoche());
        register(clasico());
        register(oceano());
    }

    private static void register(ThemePalette palette) {
        THEMES.put(palette.id(), palette);
    }

    /** Tema predeterminado: Medianoche. */
    public static ThemePalette medianoche() {
        return new ThemePalette(
                ZinnSettings.THEME_MEDIANOCHE, "Medianoche", true,
                "#0E2148", "#483AA0", "#7965C1", "#E3D095",
                "#F4F1E8", "#8E95B8",
                "#E3D095", "#7965C1", "#8E95B8",
                "#7965C1", "#E3D095", "#483AA0",
                "#6FCF97", "#E3D095", "#E07A7A");
    }

    /** Preset minimalista sin secuencias RGB. */
    public static ThemePalette clasico() {
        return new ThemePalette(
                ZinnSettings.THEME_CLASICO, "Clásico Terminal", false,
                "#111111", "#E0E0E0", "#5FAFD7", "#FFFFFF",
                "#FFFFFF", "#A0A0A0",
                "#FFFFFF", "#C0C0C0", "#808080",
                "#5FAFD7", "#FFFFFF", "#404040",
                "#00D787", "#FFFF5F", "#FF5F5F");
    }

    /** Preset alternativo para validar el cambio de tema. */
    public static ThemePalette oceano() {
        return new ThemePalette(
                ZinnSettings.THEME_OCEANO, "Océano Nocturno", true,
                "#061A2B", "#125078", "#2E8BC0", "#FFE29A",
                "#E6F4FA", "#8FB3C7",
                "#FFE29A", "#9ED8F0", "#5E8CA0",
                "#2E8BC0", "#FFE29A", "#125078",
                "#7ADFA0", "#FFD27A", "#FF8A8A");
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
}
