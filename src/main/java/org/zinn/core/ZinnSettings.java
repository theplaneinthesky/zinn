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

    /** Identificadores de los temas integrados en {@code org.zinn.ui.ThemePalette}. */
    public static final String THEME_MEDIANOCHE = "medianoche";
    public static final String THEME_CLASICO = "clasico";
    public static final String THEME_OCEANO = "oceano";
    public static final String DEFAULT_THEME_ID = THEME_MEDIANOCHE;
    public static final Set<String> KNOWN_THEME_IDS =
            Set.of(THEME_MEDIANOCHE, THEME_CLASICO, THEME_OCEANO);

    private final Path path;
    private final Properties properties = new Properties();
    private SearchSource defaultSearchSource = SearchSource.YOUTUBE_MUSIC;
    private Path localMusicDir;
    private String themeId = DEFAULT_THEME_ID;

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

    public void save() {
        if (path == null) {
            return;
        }

        properties.setProperty(SOURCE_KEY, serializeSource(defaultSearchSource));
        properties.setProperty(THEME_KEY, themeId);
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
        return KNOWN_THEME_IDS.contains(normalized) ? normalized : DEFAULT_THEME_ID;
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
