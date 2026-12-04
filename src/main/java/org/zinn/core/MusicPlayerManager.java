package org.zinn.core;

import com.sedmelluq.discord.lavaplayer.player.AudioLoadResultHandler;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.player.DefaultAudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.player.event.AudioEventAdapter;
import com.sedmelluq.discord.lavaplayer.source.AudioSourceManagers;
import com.sedmelluq.discord.lavaplayer.source.http.HttpAudioSourceManager;
import com.sedmelluq.discord.lavaplayer.source.soundcloud.SoundCloudAudioSourceManager;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.track.AudioPlaylist;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.format.StandardAudioDataFormats;
import dev.lavalink.youtube.YoutubeAudioSourceManager;
import dev.lavalink.youtube.clients.AndroidVr;
import dev.lavalink.youtube.clients.ClientOptions;
import dev.lavalink.youtube.clients.Ios;
import dev.lavalink.youtube.clients.MWeb;
import dev.lavalink.youtube.clients.Music;
import dev.lavalink.youtube.clients.Tv;
import dev.lavalink.youtube.clients.TvHtml5Simply;
import dev.lavalink.youtube.clients.Web;
import dev.lavalink.youtube.clients.WebEmbedded;
import dev.lavalink.youtube.clients.skeleton.Client;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.zinn.api.ArtworkClient;
import org.zinn.model.ArtworkSnapshot;
import org.zinn.model.LyricWindow;

import javax.sound.sampled.LineUnavailableException;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

public class MusicPlayerManager {

    private static final Logger log = LoggerFactory.getLogger(MusicPlayerManager.class);
    private static final int MAX_SEARCH_RESULTS = 10;
    public static final String OAUTH_REFRESH_TOKEN_ENV = "ZINN_YT_REFRESH_TOKEN";
    public static final String LEGACY_OAUTH_REFRESH_TOKEN_ENV = "ZINN_YOUTUBE_OAUTH_REFRESH_TOKEN";
    private static final Path SETTINGS_PATH = Path.of(ZinnSettings.FILE_NAME);
    private static final Path OFFSETS_PATH = Path.of(LyricOffsetStore.FILE_NAME);

    public enum OauthFlowResult {
        STARTED,
        ALREADY_CONFIGURED,
        UNAVAILABLE,
        FAILED
    }

    private final DefaultAudioPlayerManager playerManager;
    private final YoutubeAudioSourceManager youtubeSourceManager;
    private final HttpAudioSourceManager httpSourceManager;
    private final YtDlpAudioResolver ytDlpResolver = new YtDlpAudioResolver();
    private final ZinnSettings settings = ZinnSettings.load(SETTINGS_PATH);
    private final LyricOffsetStore lyricOffsetStore = new LyricOffsetStore(OFFSETS_PATH);
    private final LocalMusicLibrary localLibrary = new LocalMusicLibrary(settings.getLocalMusicDir());
    private final AudioPlayer player;
    private final AudioOutput audioOutput;
    private final LyricSynchronizer lyricSynchronizer;
    private final ArtworkClient artworkClient = new ArtworkClient();
    private final AtomicLong artworkGeneration = new AtomicLong();
    private volatile ArtworkSnapshot currentArtwork;
    private AudioTrack currentTrack;
    private volatile String lastSearchError;
    private volatile String lastSearchNotice;
    private volatile String lastPlaybackError;
    private volatile SearchSource defaultSearchSource = SearchSource.YOUTUBE_MUSIC;
    private volatile SearchSource lastSearchSource = SearchSource.YOUTUBE_MUSIC;
    private volatile boolean lastErrorLoginBlock;
    private volatile boolean oauthConfigured;
    private volatile boolean oauthTokenPresent;

    public MusicPlayerManager() throws LineUnavailableException {
        this.playerManager = new DefaultAudioPlayerManager();
        this.playerManager.getConfiguration().setOutputFormat(StandardAudioDataFormats.COMMON_PCM_S16_BE);

        String refreshToken = findOauthRefreshToken();
        this.oauthTokenPresent = refreshToken != null;
        this.youtubeSourceManager = createYoutubeSourceManager(refreshToken);
        // Los resultados de búsqueda de SoundCloud incluyen previsualizaciones sin formatos
        // reproducibles; filtrarlas evita que una sola pista invalide toda la búsqueda.
        SoundCloudAudioSourceManager soundCloudSourceManager = SoundCloudAudioSourceManager.builder()
                .withFilterOutPreviewTracks(true)
                .build();
        this.httpSourceManager = new HttpAudioSourceManager();
        this.playerManager.registerSourceManager(youtubeSourceManager);
        this.playerManager.registerSourceManager(soundCloudSourceManager);
        this.playerManager.registerSourceManager(httpSourceManager);
        // El resto de fuentes remotas no debe sobrescribir nuestros gestores explícitos.
        AudioSourceManagers.registerRemoteSources(playerManager,
                com.sedmelluq.discord.lavaplayer.source.youtube.YoutubeAudioSourceManager.class,
                SoundCloudAudioSourceManager.class,
                HttpAudioSourceManager.class);
        AudioSourceManagers.registerLocalSource(playerManager);

        this.defaultSearchSource = settings.getDefaultSearchSource();
        if (localLibrary.isConfigured()) {
            log.info("Carpeta local de música: {}", localLibrary.getDirectory());
        } else if (settings.getLocalMusicDir() != null) {
            log.warn("La carpeta local configurada no existe: {}", settings.getLocalMusicDir());
        }

        this.player = playerManager.createPlayer();
        this.player.addListener(new AudioEventAdapter() {
            @Override
            public void onTrackException(AudioPlayer player, AudioTrack track, FriendlyException exception) {
                lastErrorLoginBlock = isLoginRequired(exception);
                lastPlaybackError = buildPlaybackError(exception);
                if (lastErrorLoginBlock) {
                    log.warn("Error al reproducir '{}': YouTube exige inicio de sesión. "
                                    + "Define {} con un refresh token válido para habilitar OAuth.",
                            trackTitle(track), OAUTH_REFRESH_TOKEN_ENV, exception);
                } else {
                    log.warn("Error al reproducir '{}'", trackTitle(track), exception);
                }
            }

            @Override
            public void onTrackStuck(AudioPlayer player, AudioTrack track, long thresholdMs) {
                lastErrorLoginBlock = false;
                lastPlaybackError = "La reproducción se detuvo inesperadamente. Prueba con otra canción.";
                log.warn("La pista '{}' se quedó atascada durante {} ms", trackTitle(track), thresholdMs);
            }
        });
        this.audioOutput = new AudioOutput(player);
        this.audioOutput.start();

        this.lyricSynchronizer = new LyricSynchronizer();
    }

    private String findOauthRefreshToken() {
        String token = System.getenv(OAUTH_REFRESH_TOKEN_ENV);
        if (token == null || token.isBlank()) {
            token = System.getenv(LEGACY_OAUTH_REFRESH_TOKEN_ENV);
        }
        return token == null || token.isBlank() ? null : token.trim();
    }

    private YoutubeAudioSourceManager createYoutubeSourceManager(String refreshToken) {
        if (refreshToken == null) {
            log.info("OAuth de YouTube deshabilitado: define {} para configurar una sesión.",
                    OAUTH_REFRESH_TOKEN_ENV);
            return buildSourceManager();
        }

        YoutubeAudioSourceManager oauthSourceManager = null;
        try {
            oauthSourceManager = buildSourceManager();
            oauthSourceManager.useOauth2(refreshToken, true);
            oauthConfigured = true;
            log.info("OAuth de YouTube habilitado automáticamente mediante variable de entorno.");
            return oauthSourceManager;
        } catch (LinkageError | RuntimeException e) {
            if (oauthSourceManager != null) {
                try {
                    oauthSourceManager.shutdown();
                } catch (RuntimeException shutdownError) {
                    log.debug("No se pudo liberar el gestor de YouTube con OAuth", shutdownError);
                }
            }
            // Un token caducado o una librería sin OAuth no debe impedir arrancar el reproductor.
            oauthConfigured = false;
            log.warn("No se pudo habilitar OAuth de YouTube con el token de {}: {}. "
                            + "Se continuará sin OAuth; las pistas restringidas pueden fallar.",
                    OAUTH_REFRESH_TOKEN_ENV, e.getMessage());
            return buildSourceManager();
        }
    }

    public boolean isOauthConfigured() {
        return oauthConfigured;
    }

    public boolean isOauthTokenPresent() {
        return oauthTokenPresent;
    }

    public OauthFlowResult startOauthDeviceFlow() {
        if (!isUseOauth2Available()) {
            return OauthFlowResult.UNAVAILABLE;
        }
        if (oauthConfigured) {
            return OauthFlowResult.ALREADY_CONFIGURED;
        }

        try {
            youtubeSourceManager.useOauth2(null, false);
            log.info("Flujo OAuth2 de dispositivo de YouTube iniciado desde Ajustes.");
            return OauthFlowResult.STARTED;
        } catch (LinkageError | RuntimeException e) {
            log.warn("No se pudo iniciar el flujo OAuth2 de dispositivo de YouTube", e);
            return OauthFlowResult.FAILED;
        }
    }

    private boolean isUseOauth2Available() {
        try {
            YoutubeAudioSourceManager.class.getMethod("useOauth2", String.class, boolean.class);
            return true;
        } catch (NoSuchMethodException e) {
            log.warn("La versión de youtube-source no expone useOauth2(String, boolean).", e);
            return false;
        }
    }

    public boolean isYtDlpAvailable() {
        return ytDlpResolver.isAvailable();
    }

    public String getYtDlpVersion() {
        return ytDlpResolver.getVersion();
    }

    public String getYtDlpExecutable() {
        return ytDlpResolver.getExecutable();
    }

    /**
     * Intenta obtener una URL directa con yt-dlp. Devuelve null si no está instalado o falla.
     */
    public AudioTrack resolveYtDlpFallback(AudioTrack failedTrack) {
        if (!isYtDlpAvailable() || failedTrack == null) {
            return null;
        }
        log.info("Resolviendo '{}' con yt-dlp como respaldo.", trackTitle(failedTrack));
        AudioTrack resolved = ytDlpResolver.resolve(failedTrack, playerManager, httpSourceManager);
        if (resolved == null) {
            log.warn("yt-dlp no pudo resolver '{}'.", trackTitle(failedTrack));
        }
        return resolved;
    }

    private YoutubeAudioSourceManager buildSourceManager() {
        List<Client> clients = new ArrayList<>();
        // Web va primero solo para búsquedas (ytsearch:): si Ios va antes, devuelve noMatches()
        // sin dejar que Web ejecute la búsqueda. Con playback=false, la reproducción pasa directo a Ios/Tv.
        ClientOptions searchOnly = ClientOptions.DEFAULT.copy();
        searchOnly.setPlayback(false);
        clients.add(new Web(searchOnly));
        clients.add(new MWeb(searchOnly));
        // Music es el único cliente que resuelve ytmsearch:; Web/MWeb rechazan
        // la búsqueda musical de forma no fatal y el router continúa con este.
        clients.add(new Music(searchOnly));

        // Ios es el cliente principal de reproducción con el snapshot fijado.
        clients.add(new Ios());
        clients.add(new AndroidVr());
        clients.add(new TvHtml5Simply());
        clients.add(new WebEmbedded());
        // Tv es el cliente compatible con OAuth; se registra siempre para el flujo de dispositivo.
        clients.add(new Tv());
        return new YoutubeAudioSourceManager(true, clients.toArray(new Client[0]));
    }

    public List<AudioTrack> searchTracks(String queryInput) {
        return searchTracks(queryInput, defaultSearchSource);
    }

    public List<AudioTrack> searchTracks(String queryInput, SearchSource source) {
        lastSearchError = null;
        lastSearchNotice = null;
        lastErrorLoginBlock = false;
        SearchSource effectiveSource = source != null ? source : SearchSource.YOUTUBE_MUSIC;
        lastSearchSource = effectiveSource;
        if (queryInput == null || queryInput.isBlank()) {
            return List.of();
        }

        String trimmedQuery = queryInput.trim();

        // Una ruta de archivo local pegada en el buscador se reproduce directamente,
        // sin importar la fuente seleccionada.
        if (isExistingAudioFile(trimmedQuery)) {
            AudioTrack localTrack = localLibrary.load(Path.of(trimmedQuery), playerManager);
            if (localTrack == null) {
                lastSearchError = "No se pudo abrir el archivo local indicado.";
                return List.of();
            }
            return List.of(localTrack);
        }

        return switch (effectiveSource) {
            case LOCAL -> searchLocal(trimmedQuery);
            case YOUTUBE_YTDLP -> searchWithYtDlp(trimmedQuery);
            case SOUNDCLOUD -> searchWithLavaplayer(trimmedQuery, SearchSource.SOUNDCLOUD);
            case YOUTUBE_MUSIC -> searchYoutubeMusicWithFallback(trimmedQuery);
            case YOUTUBE -> searchYoutubeWithFallback(trimmedQuery);
        };
    }

    private List<AudioTrack> searchLocal(String query) {
        List<LocalAudioEntry> entries = searchLocalEntries(query);
        if (entries.isEmpty()) {
            return List.of();
        }

        List<AudioTrack> tracks = new ArrayList<>();
        for (LocalAudioEntry entry : entries) {
            if (tracks.size() >= MAX_SEARCH_RESULTS) {
                break;
            }
            AudioTrack track = loadLocalTrack(entry);
            if (track != null) {
                tracks.add(track);
            }
        }
        return List.copyOf(tracks);
    }

    /**
     * Busca en la carpeta local sin cargar los archivos en Lavaplayer. Devuelve
     * todas las coincidencias ordenadas por relevancia para que la TUI pagine.
     */
    public List<LocalAudioEntry> searchLocalEntries(String queryInput) {
        lastSearchError = null;
        lastSearchNotice = null;
        lastErrorLoginBlock = false;
        lastSearchSource = SearchSource.LOCAL;

        String query = queryInput == null || queryInput.isBlank() ? "*" : queryInput.trim();

        // Una ruta de archivo pegada se ofrece como único resultado, sin escanear.
        if (isExistingAudioFile(query)) {
            Path path = Path.of(query).toAbsolutePath().normalize();
            return List.of(new LocalAudioEntry(path,
                    LocalMusicLibrary.inferTitle(path), LocalMusicLibrary.inferAuthor(path)));
        }

        if (!localLibrary.isConfigured()) {
            lastSearchError = "No hay una carpeta local configurada. Configúrala en Ajustes (opción 3).";
            return List.of();
        }

        List<LocalAudioEntry> entries = localLibrary.scanAll(query);
        if (entries.isEmpty()) {
            lastSearchError = "No se encontraron archivos de audio en la carpeta local para «" + query + "».";
        }
        return entries;
    }

    /** Carga en Lavaplayer únicamente la entrada local elegida por el usuario. */
    public AudioTrack loadLocalTrack(LocalAudioEntry entry) {
        if (entry == null) {
            lastSearchError = "No se seleccionó ningún archivo local.";
            return null;
        }
        AudioTrack track = localLibrary.load(entry.path(), playerManager);
        if (track == null) {
            lastSearchError = "No se pudo abrir el archivo local: " + entry.path().getFileName();
        }
        return track;
    }

    private List<AudioTrack> searchWithYtDlp(String query) {
        if (!isYtDlpAvailable()) {
            lastSearchError = "yt-dlp no está disponible. Instálalo o define ZINN_YTDLP_PATH.";
            return List.of();
        }

        if (isUrl(query)) {
            AudioTrack directTrack = ytDlpResolver.resolveUrlAsTrack(query, playerManager, httpSourceManager);
            if (directTrack == null) {
                lastSearchError = "yt-dlp no pudo resolver ese enlace de YouTube.";
                return List.of();
            }
            return List.of(directTrack);
        }

        List<AudioTrack> tracks = ytDlpResolver.search(query, MAX_SEARCH_RESULTS, playerManager, httpSourceManager);
        if (tracks.isEmpty()) {
            lastSearchError = "yt-dlp no devolvió resultados para «" + query + "».";
        }
        return tracks;
    }

    private List<AudioTrack> searchYoutubeMusicWithFallback(String query) {
        List<AudioTrack> results = searchWithLavaplayer(query, SearchSource.YOUTUBE_MUSIC);
        if (!results.isEmpty()) {
            return results;
        }

        log.info("YouTube Music no devolvió resultados para '{}'; se reintenta con YouTube.", query);
        List<AudioTrack> fallback = searchYoutubeWithFallback(query);
        if (!fallback.isEmpty()) {
            lastErrorLoginBlock = false;
            lastSearchError = null;
            lastSearchNotice = "YouTube Music no devolvió resultados; se muestran resultados de YouTube.";
        }
        return fallback;
    }

    private List<AudioTrack> searchYoutubeWithFallback(String query) {
        List<AudioTrack> results = searchWithLavaplayer(query, SearchSource.YOUTUBE);
        if (!results.isEmpty() || !isYtDlpAvailable()) {
            return results;
        }

        boolean wasLoginBlock = lastErrorLoginBlock;
        log.info("YouTube (Lavaplayer) no devolvió resultados para '{}'; se reintenta con yt-dlp.", query);
        List<AudioTrack> fallback = ytDlpResolver.search(query, MAX_SEARCH_RESULTS, playerManager, httpSourceManager);
        if (!fallback.isEmpty()) {
            lastErrorLoginBlock = false;
            lastSearchError = null;
            lastSearchNotice = wasLoginBlock
                    ? "YouTube bloqueó el cliente integrado; los resultados se obtuvieron con yt-dlp."
                    : "YouTube (Lavaplayer) no devolvió resultados; se obtuvieron con yt-dlp.";
        }
        return fallback;
    }

    private List<AudioTrack> searchWithLavaplayer(String trimmedQuery, SearchSource source) {
        String searchPrefix = switch (source) {
            case SOUNDCLOUD -> SoundCloudAudioSourceManager.SEARCH_PREFIX_DEFAULT;
            case YOUTUBE_MUSIC -> "ytmsearch:";
            default -> "ytsearch:";
        };
        String query = isUrl(trimmedQuery) ? trimmedQuery : searchPrefix + trimmedQuery;
        final CountDownLatch latch = new CountDownLatch(1);
        final List<AudioTrack> results = new ArrayList<>();

        AudioLoadResultHandler handler = new AudioLoadResultHandler() {
            @Override
            public void trackLoaded(AudioTrack track) {
                results.add(track);
                latch.countDown();
            }

            @Override
            public void playlistLoaded(AudioPlaylist playlist) {
                // Tomamos como máximo las 10 primeras opciones devueltas por la fuente.
                playlist.getTracks().stream()
                        .limit(MAX_SEARCH_RESULTS)
                        .forEach(results::add);
                latch.countDown();
            }

            @Override
            public void noMatches() {
                log.warn("La búsqueda '{}' en {} no devolvió coincidencias (noMatches).", query, source);
                latch.countDown();
            }

            @Override
            public void loadFailed(FriendlyException exception) {
                registerSearchError(exception, source, query);
                latch.countDown();
            }
        };

        try {
            playerManager.loadItem(query, handler);
        } catch (RuntimeException e) {
            registerSearchError(e, source, query);
            latch.countDown();
        }

        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                lastSearchError = "La búsqueda tardó demasiado. Comprueba tu conexión.";
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            lastSearchError = "La búsqueda fue interrumpida.";
        }
        return List.copyOf(results);
    }

    private void registerSearchError(Throwable exception, SearchSource source, String query) {
        lastErrorLoginBlock = isYoutubeSource(source) && isLoginRequired(exception);
        lastSearchError = buildUserFacingError(exception, source);
        log.warn("No se pudo cargar la búsqueda '{}' en {}", query, source, exception);
    }

    private String buildUserFacingError(Throwable exception, SearchSource source) {
        if (isYoutubeSource(source) && isLoginRequired(exception)) {
            return "YouTube requiere iniciar sesión o ha bloqueado el acceso. Prueba con yt-dlp o música local.";
        }
        if (source == SearchSource.YOUTUBE_MUSIC) {
            return "No se pudo cargar la búsqueda desde YouTube Music.";
        }
        return source == SearchSource.SOUNDCLOUD
                ? "No se pudo cargar la búsqueda desde SoundCloud."
                : "No se pudo cargar la pista desde YouTube.";
    }

    private boolean isYoutubeSource(SearchSource source) {
        return source == SearchSource.YOUTUBE || source == SearchSource.YOUTUBE_MUSIC;
    }

    private String buildPlaybackError(Throwable exception) {
        if (isLoginRequired(exception)) {
            return "YouTube requiere iniciar sesión o ha bloqueado la reproducción. Prueba con yt-dlp o música local.";
        }
        return "No se pudo reproducir la pista. Revisa zinn.log para más detalles.";
    }

    private boolean isLoginRequired(Throwable exception) {
        for (Throwable current = exception; current != null; current = current.getCause()) {
            String message = current.getMessage();
            if (message == null) {
                continue;
            }
            String normalized = message.toLowerCase(Locale.ROOT);
            if (normalized.contains("requires login")
                    || normalized.contains("sign in")
                    || normalized.contains("not a bot")
                    || normalized.contains("page needs to be reloaded")
                    || normalized.contains("all clients failed")) {
                return true;
            }
        }
        return false;
    }

    private String trackTitle(AudioTrack track) {
        return track != null && track.getInfo() != null ? track.getInfo().title : "desconocida";
    }

    public String getLastSearchError() {
        return lastSearchError;
    }

    public String getLastSearchNotice() {
        return lastSearchNotice;
    }

    public String getLastPlaybackError() {
        return lastPlaybackError;
    }

    public SearchSource getDefaultSearchSource() {
        return defaultSearchSource;
    }

    public void setDefaultSearchSource(SearchSource source) {
        this.defaultSearchSource = source != null ? source : SearchSource.YOUTUBE_MUSIC;
        settings.setDefaultSearchSource(this.defaultSearchSource);
        settings.save();
    }

    public SearchSource getLastSearchSource() {
        return lastSearchSource;
    }

    public String getThemeId() {
        return settings.getThemeId();
    }

    public void setThemeId(String themeId) {
        settings.setThemeId(themeId);
        settings.save();
    }

    public boolean isBordersEnabled() {
        return settings.isBordersEnabled();
    }

    public void setBordersEnabled(boolean enabled) {
        settings.setBordersEnabled(enabled);
        settings.save();
    }

    public boolean isSectionLabelsEnabled() {
        return settings.isSectionLabelsEnabled();
    }

    public void setSectionLabelsEnabled(boolean enabled) {
        settings.setSectionLabelsEnabled(enabled);
        settings.save();
    }

    public String getUiScale() {
        return settings.getUiScale();
    }

    public void setUiScale(String scale) {
        settings.setUiScale(scale);
        settings.save();
    }

    public boolean isArtworkEnabled() {
        return settings.isArtworkEnabled();
    }

    public void setArtworkEnabled(boolean enabled) {
        settings.setArtworkEnabled(enabled);
        settings.save();
    }

    public boolean isDynamicThemeEnabled() {
        return settings.isDynamicThemeEnabled();
    }

    public void setDynamicThemeEnabled(boolean enabled) {
        settings.setDynamicThemeEnabled(enabled);
        settings.save();
    }

    public boolean isAmbientBlurEnabled() {
        return settings.isAmbientBlurEnabled();
    }

    public void setAmbientBlurEnabled(boolean enabled) {
        settings.setAmbientBlurEnabled(enabled);
        settings.save();
    }

    public boolean isLastErrorLoginBlock() {
        return lastErrorLoginBlock;
    }

    public Path getLocalMusicDir() {
        return localLibrary.getDirectory();
    }

    public boolean isLocalMusicConfigured() {
        return localLibrary.isConfigured();
    }

    /**
     * Configura la carpeta local validando que exista. Con null la elimina de los ajustes.
     */
    public boolean setLocalMusicDir(Path directory) {
        if (directory == null) {
            localLibrary.setDirectory(null);
            settings.setLocalMusicDir(null);
            settings.save();
            return true;
        }

        Path normalized = directory.toAbsolutePath().normalize();
        if (!Files.isDirectory(normalized)) {
            return false;
        }

        localLibrary.setDirectory(normalized);
        settings.setLocalMusicDir(normalized);
        settings.save();
        log.info("Carpeta local de música configurada: {}", normalized);
        return true;
    }

    private boolean isExistingAudioFile(String query) {
        try {
            Path path = Path.of(query);
            return Files.isRegularFile(path) && LocalMusicLibrary.isSupportedFile(path);
        } catch (InvalidPathException e) {
            return false;
        }
    }

    private boolean isUrl(String query) {
        return query.startsWith("http://") || query.startsWith("https://");
    }

    public void playTrack(AudioTrack track) {
        startPlayback(track);
    }

    private void startPlayback(AudioTrack track) {
        if (track == null) {
            return;
        }
        lastPlaybackError = null;
        lastErrorLoginBlock = false;
        this.currentTrack = track;
        // Cada pista recupera su último desfase de letras; si no existe, se usa 0.
        lyricSynchronizer.setOffsetMs(lyricOffsetStore.get(track.getIdentifier()));
        player.setPaused(false);
        player.playTrack(track);
        lyricSynchronizer.loadLyricsForTrack(track.getInfo().title, track.getInfo().author, track.getDuration() / 1000);
        loadArtworkFor(track);
    }

    public void stop() {
        player.setPaused(false);
        player.stopTrack();
        audioOutput.flush();
        currentTrack = null;
        lastPlaybackError = null;
        lastErrorLoginBlock = false;
        lyricSynchronizer.clear();
        artworkGeneration.incrementAndGet();
        currentArtwork = null;
    }

    /**
     * Lanza la descarga de la portada en segundo plano. El contador de
     * generación descarta respuestas tardías de una pista anterior.
     */
    private void loadArtworkFor(AudioTrack track) {
        long generation = artworkGeneration.incrementAndGet();
        currentArtwork = null;
        if (track == null || track.getInfo() == null) {
            return;
        }
        if (!isArtworkEnabled() && !isDynamicThemeEnabled() && !isAmbientBlurEnabled()) {
            return;
        }
        List<String> candidates = resolveArtworkCandidates(track);
        if (candidates.isEmpty()) {
            return;
        }
        CompletableFuture.runAsync(() -> {
            for (String candidateUrl : candidates) {
                BufferedImage image = artworkClient.fetchSquare(candidateUrl);
                if (generation != artworkGeneration.get()) {
                    return;
                }
                if (image != null) {
                    currentArtwork = new ArtworkSnapshot(candidateUrl, image);
                    log.info("Portada cargada para '{}' desde {}", track.getInfo().title, candidateUrl);
                    return;
                }
            }
            if (generation == artworkGeneration.get()) {
                currentArtwork = ArtworkSnapshot.empty(candidates.get(0));
            }
        }).exceptionally(error -> {
            log.warn("No se pudo preparar la portada de '{}'", track.getInfo().title, error);
            return null;
        });
    }

    /**
     * Construye las URLs candidatas de portada para una pista. El cliente Music
     * de YouTube suele devolver {@code artworkUrl == null}, por lo que se añade
     * el respaldo directo de miniaturas {@code i.ytimg.com} a partir del ID.
     */
    static List<String> resolveArtworkCandidates(AudioTrack track) {
        if (track == null || track.getInfo() == null) {
            return List.of();
        }
        List<String> urls = new ArrayList<>();
        String direct = track.getInfo().artworkUrl;
        if (direct != null && !direct.isBlank()) {
            urls.add(direct.trim());
        }
        String videoId = extractYoutubeVideoId(track);
        if (videoId != null) {
            String hq = "https://i.ytimg.com/vi/" + videoId + "/hqdefault.jpg";
            String mq = "https://i.ytimg.com/vi/" + videoId + "/mqdefault.jpg";
            if (!urls.contains(hq)) {
                urls.add(hq);
            }
            if (!urls.contains(mq)) {
                urls.add(mq);
            }
        }
        return urls;
    }

    private static String extractYoutubeVideoId(AudioTrack track) {
        if (track == null || track.getInfo() == null) {
            return null;
        }
        String uri = track.getInfo().uri;
        String id = track.getInfo().identifier;
        boolean youtubeUri = uri != null && (uri.contains("youtube.com") || uri.contains("youtu.be"));
        if (youtubeUri && id != null && id.matches("[A-Za-z0-9_-]{11}")) {
            return id;
        }
        if (uri != null) {
            int vIndex = uri.indexOf("v=");
            if (vIndex >= 0 && vIndex + 13 <= uri.length()) {
                String extracted = uri.substring(vIndex + 2, vIndex + 13);
                if (extracted.matches("[A-Za-z0-9_-]{11}")) {
                    return extracted;
                }
            }
            int shortIndex = uri.indexOf("youtu.be/");
            if (shortIndex >= 0 && shortIndex + 20 <= uri.length()) {
                String extracted = uri.substring(shortIndex + 9, shortIndex + 20);
                if (extracted.matches("[A-Za-z0-9_-]{11}")) {
                    return extracted;
                }
            }
        }
        return null;
    }

    /** Instantánea de la portada actual, o {@code null} si aún no hay ninguna. */
    public ArtworkSnapshot getCurrentArtwork() {
        return currentArtwork;
    }

    /** Imagen de la portada actual, o {@code null} si no está disponible. */
    public BufferedImage getCurrentArtworkImage() {
        ArtworkSnapshot snapshot = currentArtwork;
        return snapshot != null ? snapshot.image() : null;
    }

    /** URL de la portada actual, o {@code null} si no hay ninguna. */
    public String getCurrentArtworkUrl() {
        ArtworkSnapshot snapshot = currentArtwork;
        return snapshot != null ? snapshot.url() : null;
    }

    public void togglePause() {
        player.setPaused(!player.isPaused());
    }

    public void restartTrack() {
        if (currentTrack == null) {
            return;
        }
        lastPlaybackError = null;
        lastErrorLoginBlock = false;
        player.setPaused(false);
        if (currentTrack.isSeekable()) {
            // Reinicio inmediato sin clonar ni reabrir el stream (evita cortes
            // y carreras con stop() si el usuario vuelve enseguida al menú).
            currentTrack.setPosition(0L);
            audioOutput.flush();
            return;
        }
        AudioTrack clone = currentTrack.makeClone();
        this.currentTrack = clone;
        audioOutput.flush();
        player.playTrack(clone);
    }

    public void nextTrack() {
        stop();
    }

    public void seekForward(int seconds) {
        if (currentTrack != null) {
            long newPos = Math.min(currentTrack.getDuration(), currentTrack.getPosition() + (seconds * 1000L));
            currentTrack.setPosition(newPos);
        }
    }

    public void seekBackward(int seconds) {
        if (currentTrack != null) {
            long newPos = Math.max(0, currentTrack.getPosition() - (seconds * 1000L));
            currentTrack.setPosition(newPos);
        }
    }

    public boolean isPlaying() {
        return player.getPlayingTrack() != null;
    }

    public boolean isPaused() {
        return player.isPaused();
    }

    public String getCurrentTitle() {
        return currentTrack != null ? currentTrack.getInfo().title : null;
    }

    public String getCurrentArtist() {
        return currentTrack != null ? currentTrack.getInfo().author : null;
    }

    /** Álbum provisto por LRCLIB, o {@code null} si no existe. */
    public String getCurrentAlbum() {
        if (currentTrack == null) {
            return null;
        }
        return lyricSynchronizer.getAlbumName();
    }

    public long getCurrentPosition() {
        return currentTrack != null ? currentTrack.getPosition() : 0;
    }

    public long getTotalDuration() {
        return currentTrack != null ? currentTrack.getDuration() : 0;
    }

    public String getCurrentLyric() {
        if (currentTrack == null) return null;
        return lyricSynchronizer.getLyricAtTime(currentTrack.getPosition());
    }

    /**
     * Ventana de letras alrededor de la posición actual para la vista
     * multi-línea del reproductor.
     */
    public LyricWindow getCurrentLyricWindow(int contextRadius) {
        if (currentTrack == null) {
            return LyricWindow.empty();
        }
        return lyricSynchronizer.getLyricWindow(currentTrack.getPosition(), contextRadius);
    }

    public long getLyricOffsetMs() {
        return lyricSynchronizer.getOffsetMs();
    }

    public void adjustLyricOffset(long deltaMs) {
        lyricSynchronizer.adjustOffsetMs(deltaMs);
        persistCurrentLyricOffset();
    }

    public void resetLyricOffset() {
        lyricSynchronizer.resetOffset();
        persistCurrentLyricOffset();
    }

    private void persistCurrentLyricOffset() {
        if (currentTrack != null) {
            lyricOffsetStore.set(currentTrack.getIdentifier(), lyricSynchronizer.getOffsetMs());
        }
    }

    public LyricSynchronizer.LyricStatus getLyricStatus() {
        return lyricSynchronizer.getStatus();
    }
}
