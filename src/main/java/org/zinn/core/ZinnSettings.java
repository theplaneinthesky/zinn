package org.zinn.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;

/**
 * Ajustes locales persistidos en zinn-settings.properties.
 * El archivo está ignorado por git y nunca almacena credenciales ni cookies.
 */
public final class ZinnSettings {

    private static final Logger log = LoggerFactory.getLogger(ZinnSettings.class);

    public static final String FILE_NAME = "zinn-settings.properties";
    public static final String SOURCE_KEY = "search.source";
    public static final String LOCAL_DIR_KEY = "local.music.dir";
    public static final String THEME_KEY = "ui.theme";
    public static final String BORDERS_KEY = "ui.borders";
    public static final String SECTION_LABELS_KEY = "ui.section.labels";
    public static final String UI_SCALE_KEY = "ui.scale";
    public static final String ARTWORK_KEY = "ui.artwork";
    public static final String DYNAMIC_THEME_KEY = "ui.dynamic.theme";
    public static final String AMBIENT_BLUR_KEY = "ui.ambient.blur";

    /** Escala compacta: contenido angosto y centrado en pantallas pequeñas. */
    public static final String SCALE_COMPACT = "compacta";
    /** Escala media (predeterminada): ancho equilibrado. */
    public static final String SCALE_MEDIUM = "media";
    /** Escala amplia: aprovecha terminales anchas. */
    public static final String SCALE_WIDE = "amplia";

    /** Identificadores de los temas integrados en {@code org.zinn.ui.ThemePalette}. */
    public static final String THEME_MEDIANOCHE = "medianoche";
    public static final String THEME_CLASICO = "clasico";
    public static final String THEME_GRAFITO = "grafito";
    public static final String THEME_ZINNIA = "zinnia";
    public static final String THEME_SALVIA = "salvia";
    public static final String THEME_COBALTO = "cobalto";
    public static final String DEFAULT_THEME_ID = THEME_MEDIANOCHE;
    public static final Set<String> KNOWN_THEME_IDS = Set.of(
            THEME_MEDIANOCHE, THEME_CLASICO, THEME_GRAFITO,
            THEME_ZINNIA, THEME_SALVIA, THEME_COBALTO);

    /** Id del tema retirado que se migra automáticamente a {@link #THEME_GRAFITO}. */
    private static final String LEGACY_THEME_OCEANO = "oceano";

    private final Path path;
    private final Properties properties = new Properties();
    private SearchSource defaultSearchSource = SearchSource.YOUTUBE_MUSIC;
    private Path localMusicDir;
    private String themeId = DEFAULT_THEME_ID;
    private boolean bordersEnabled = true;
    private boolean sectionLabelsEnabled = true;
    private String uiScale = SCALE_MEDIUM;
    private boolean artworkEnabled = true;
    private boolean dynamicThemeEnabled = true;
    private boolean ambientBlurEnabled = true;

    private ZinnSettings(Path path) {
        this.path = path;
    }

    public static ZinnSettings load(Path path) {
        ZinnSettings settings = new ZinnSettings(path);
        if (path == null || !Files.isRegularFile(path)) {
            settings.localMusicDir = defaultDownloadsDir();
            return settings;
        }

        try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            settings.properties.load(reader);
            settings.defaultSearchSource = parseSource(settings.properties.getProperty(SOURCE_KEY));
            settings.themeId = parseThemeId(settings.properties.getProperty(THEME_KEY));
            settings.bordersEnabled = parseBordersEnabled(settings.properties.getProperty(BORDERS_KEY));
            settings.sectionLabelsEnabled = parseSectionLabelsEnabled(
                    settings.properties.getProperty(SECTION_LABELS_KEY));
            settings.uiScale = parseUiScale(settings.properties.getProperty(UI_SCALE_KEY));
            settings.artworkEnabled = parseToggle(settings.properties.getProperty(ARTWORK_KEY));
            settings.dynamicThemeEnabled = parseToggle(settings.properties.getProperty(DYNAMIC_THEME_KEY));
            settings.ambientBlurEnabled = parseToggle(settings.properties.getProperty(AMBIENT_BLUR_KEY));
            if (settings.properties.containsKey(LOCAL_DIR_KEY)) {
                settings.localMusicDir = parsePath(settings.properties.getProperty(LOCAL_DIR_KEY));
            } else {
                settings.localMusicDir = defaultDownloadsDir();
            }
        } catch (IOException | RuntimeException e) {
            log.warn("No se pudo leer {}; se usarán los valores predeterminados.", path, e);
            settings.localMusicDir = defaultDownloadsDir();
        }
        return settings;
    }

    private static Path defaultDownloadsDir() {
        String userHome = System.getProperty("user.home");
        if (userHome == null || userHome.isBlank()) {
            return null;
        }
        for (String folderName : new String[] { "Downloads", "Descargas" }) {
            Path candidate = Path.of(userHome, folderName).toAbsolutePath().normalize();
            if (Files.isDirectory(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    public SearchSource getDefaultSearchSource() {
        return defaultSearchSource;
    }

    public void setDefaultSearchSource(SearchSource source) {
        this.defaultSearchSource = source != null ? source : SearchSource.YOUTUBE_MUSIC;
    }

    public Path getLocalMusicDir() {
        return localMusicDir;
    }

    public void setLocalMusicDir(Path directory) {
        this.localMusicDir = directory == null ? null : directory.toAbsolutePath().normalize();
    }

    public String getThemeId() {
        return themeId;
    }

    public void setThemeId(String themeId) {
        this.themeId = parseThemeId(themeId);
    }

    public boolean isBordersEnabled() {
        return bordersEnabled;
    }

    public void setBordersEnabled(boolean bordersEnabled) {
        this.bordersEnabled = bordersEnabled;
    }

    public boolean isSectionLabelsEnabled() {
        return sectionLabelsEnabled;
    }

    public void setSectionLabelsEnabled(boolean sectionLabelsEnabled) {
        this.sectionLabelsEnabled = sectionLabelsEnabled;
    }

    public String getUiScale() {
        return uiScale;
    }

    public void setUiScale(String scale) {
        this.uiScale = parseUiScale(scale);
    }

    public boolean isArtworkEnabled() {
        return artworkEnabled;
    }

    public void setArtworkEnabled(boolean enabled) {
        this.artworkEnabled = enabled;
    }

    public boolean isDynamicThemeEnabled() {
        return dynamicThemeEnabled;
    }

    public void setDynamicThemeEnabled(boolean enabled) {
        this.dynamicThemeEnabled = enabled;
    }

    public boolean isAmbientBlurEnabled() {
        return ambientBlurEnabled;
    }

    public void setAmbientBlurEnabled(boolean enabled) {
        this.ambientBlurEnabled = enabled;
    }

    public void save() {
        if (path == null) {
            return;
        }

        properties.setProperty(SOURCE_KEY, serializeSource(defaultSearchSource));
        properties.setProperty(THEME_KEY, themeId);
        properties.setProperty(BORDERS_KEY, Boolean.toString(bordersEnabled));
        properties.setProperty(SECTION_LABELS_KEY, Boolean.toString(sectionLabelsEnabled));
        properties.setProperty(UI_SCALE_KEY, uiScale);
        properties.setProperty(ARTWORK_KEY, Boolean.toString(artworkEnabled));
        properties.setProperty(DYNAMIC_THEME_KEY, Boolean.toString(dynamicThemeEnabled));
        properties.setProperty(AMBIENT_BLUR_KEY, Boolean.toString(ambientBlurEnabled));
        if (localMusicDir != null) {
            // Se guardan con barras normales: el archivo queda legible y portable,
            // y Path.of las acepta igualmente en Windows.
            properties.setProperty(LOCAL_DIR_KEY, localMusicDir.toString().replace('\\', '/'));
        } else {
            // Guardar cadena vacía distingue "quitado manualmente" de "clave ausente".
            properties.setProperty(LOCAL_DIR_KEY, "");
        }

        try (var writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
            properties.store(writer, "Zinn Terminal Player - ajustes locales");
        } catch (IOException e) {
            log.warn("No se pudo guardar {}", path, e);
        }
    }

    /**
     * Normaliza el tema guardado. Un valor ausente o desconocido cae siempre a
     * {@code medianoche}, igual que haría {@code ThemePalette.byId}.
     */
    public static String parseThemeId(String value) {
        if (value == null || value.isBlank()) {
            return DEFAULT_THEME_ID;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        if (LEGACY_THEME_OCEANO.equals(normalized)) {
            return THEME_GRAFITO;
        }
        return switch (normalized) {
            case THEME_MEDIANOCHE, "medianoche-azul" -> THEME_MEDIANOCHE;
            case THEME_CLASICO, "clásico", "terminal" -> THEME_CLASICO;
            case THEME_GRAFITO, "grafito-calido", "grafito-cálido" -> THEME_GRAFITO;
            case THEME_ZINNIA, "zinnia-naranja", "naranja", "orange" -> THEME_ZINNIA;
            case THEME_SALVIA, "salvia-nocturna", "verde", "esmeralda", "green" -> THEME_SALVIA;
            case THEME_COBALTO, "cobalto-puro", "azul", "blue" -> THEME_COBALTO;
            default -> DEFAULT_THEME_ID;
        };
    }

    /** Los bordes están activados salvo que el archivo diga explícitamente {@code false}. */
    static boolean parseBordersEnabled(String value) {
        return parseToggle(value);
    }

    /** Las etiquetas de sección están activadas salvo que el archivo diga {@code false}. */
    static boolean parseSectionLabelsEnabled(String value) {
        return parseToggle(value);
    }

    /** Ajustes de portada y color dinámico activados salvo {@code false} explícito. */
    static boolean parseToggle(String value) {
        if (value == null || value.isBlank()) {
            return true;
        }
        return !"false".equalsIgnoreCase(value.trim());
    }

    /**
     * Normaliza la escala de interfaz guardada. Acepta alias en español e
     * inglés y cae siempre a {@link #SCALE_MEDIUM} cuando el valor falta o no
     * se reconoce.
     */
    public static String parseUiScale(String value) {
        if (value == null || value.isBlank()) {
            return SCALE_MEDIUM;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case SCALE_COMPACT, "compact", "pequena", "pequeña", "small" -> SCALE_COMPACT;
            case SCALE_MEDIUM, "medium", "normal", "default" -> SCALE_MEDIUM;
            case SCALE_WIDE, "wide", "grande", "large" -> SCALE_WIDE;
            default -> SCALE_MEDIUM;
        };
    }

    static SearchSource parseSource(String value) {
        if (value == null || value.isBlank()) {
            return SearchSource.YOUTUBE_MUSIC;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            // "youtube" era el valor predeterminado de versiones anteriores; se migra
            // a YouTube Music. La elección explícita de videos se guarda como
            // "youtube-videos" para que siga siendo persistente.
            case "youtube", "youtube-music", "ytmusic", "ytm" -> SearchSource.YOUTUBE_MUSIC;
            case "youtube-videos", "youtube-video", "videos" -> SearchSource.YOUTUBE;
            case "youtube-ytdlp", "yt-dlp", "ytdlp" -> SearchSource.YOUTUBE_YTDLP;
            case "local", "local-files" -> SearchSource.LOCAL;
            case "soundcloud" -> SearchSource.SOUNDCLOUD;
            default -> SearchSource.YOUTUBE_MUSIC;
        };
    }

    static String serializeSource(SearchSource source) {
        if (source == null) {
            return "youtube-music";
        }
        return switch (source) {
            case YOUTUBE_MUSIC -> "youtube-music";
            case YOUTUBE_YTDLP -> "youtube-ytdlp";
            case LOCAL -> "local";
            case SOUNDCLOUD -> "soundcloud";
            case YOUTUBE -> "youtube-videos";
        };
    }

    private static Path parsePath(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Path.of(value.trim()).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            log.warn("La ruta local guardada en los ajustes no es válida: {}", value);
            return null;
        }
    }
}
