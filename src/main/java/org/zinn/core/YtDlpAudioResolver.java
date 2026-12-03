package org.zinn.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sedmelluq.discord.lavaplayer.player.AudioLoadResultHandler;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.source.AudioSourceManager;
import com.sedmelluq.discord.lavaplayer.source.http.HttpAudioSourceManager;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.track.AudioPlaylist;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import com.sedmelluq.discord.lavaplayer.track.DelegatedAudioTrack;
import com.sedmelluq.discord.lavaplayer.track.InternalAudioTrack;
import com.sedmelluq.discord.lavaplayer.track.playback.LocalAudioTrackExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Resuelve búsquedas y URL directas de audio con yt-dlp y las reproduce mediante
 * HttpAudioSourceManager. yt-dlp es un ejecutable externo opcional: nunca se incluye
 * ni se instala automáticamente.
 */
public class YtDlpAudioResolver {

    private static final Logger log = LoggerFactory.getLogger(YtDlpAudioResolver.class);
    private static final String EXECUTABLE_ENV = "ZINN_YTDLP_PATH";
    private static final String COOKIES_ENV = "ZINN_YTDLP_COOKIES_FROM_BROWSER";
    private static final int TIMEOUT_SECONDS = 45;
    private static final int SEARCH_TIMEOUT_SECONDS = 30;
    // Se priorizan streams HTTP progresivos decodificables por Lavaplayer;
    // los manifiestos HLS/DASH quedan como último recurso y se rechazan al reproducir.
    private static final String FORMAT_SELECTOR =
            "bestaudio[protocol^=http][ext=m4a]/bestaudio[protocol^=http][ext=webm]/"
                    + "bestaudio[protocol^=http]/bestaudio/best";

    private final String executable;
    private final String cookiesFromBrowser;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private volatile Boolean available;
    private volatile String version;

    public YtDlpAudioResolver() {
        this.executable = readEnv(EXECUTABLE_ENV, "yt-dlp");
        this.cookiesFromBrowser = readEnv(COOKIES_ENV, null);
        if (cookiesFromBrowser != null) {
            log.info("yt-dlp usará cookies del navegador configurado en {}.", COOKIES_ENV);
        }
    }

    private static String readEnv(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    public boolean isAvailable() {
        if (available == null) {
            CommandResult result = runCommand(List.of(executable, "--version"), 10);
            available = result.exitCode == 0;
            if (available) {
                version = result.output.trim();
                log.info("yt-dlp detectado: {} ({})", executable, version);
            } else {
                log.info("yt-dlp no disponible: define {} si está instalado en una ruta personalizada.",
                        EXECUTABLE_ENV);
            }
        }
        return available;
    }

    public String getVersion() {
        isAvailable();
        return version == null ? "" : version;
    }

    public String getExecutable() {
        return executable;
    }

    /**
     * Busca en YouTube usando solo yt-dlp (sin InnerTube). Los resultados son pistas
     * ligeras que resuelven su URL directa en el momento de reproducir.
     */
    public List<AudioTrack> search(String query, int limit, AudioPlayerManager playerManager,
                                   HttpAudioSourceManager httpSourceManager) {
        if (!isAvailable() || query == null || query.isBlank()) {
            return List.of();
        }

        int maxResults = Math.max(1, Math.min(limit, 25));
        List<String> command = baseCommand();
        command.add("--flat-playlist");
        command.add("--socket-timeout");
        command.add("15");
        command.add("--dump-single-json");
        command.add("ytsearch" + maxResults + ":" + query.trim());

        CommandResult result = runCommand(command, SEARCH_TIMEOUT_SECONDS);
        if (result.exitCode != 0) {
            log.warn("yt-dlp terminó con código {} al buscar «{}».", result.exitCode, query);
            return List.of();
        }

        List<AudioTrack> tracks = new ArrayList<>();
        try {
            JsonNode root = objectMapper.readTree(result.output);
            JsonNode entries = root.path("entries");
            if (!entries.isArray()) {
                log.warn("yt-dlp no devolvió resultados para «{}».", query);
                return List.of();
            }
            for (JsonNode entry : entries) {
                AudioTrack track = toSearchTrack(entry, playerManager, httpSourceManager);
                if (track != null) {
                    tracks.add(track);
                }
            }
        } catch (Exception e) {
            log.warn("No se pudo procesar la búsqueda de yt-dlp para «{}».", query, e);
            return List.of();
        }
        return tracks;
    }

    private AudioTrack toSearchTrack(JsonNode entry, AudioPlayerManager playerManager,
                                     HttpAudioSourceManager httpSourceManager) {
        if (entry == null || !entry.isObject()) {
            return null;
        }

        String videoId = entry.path("id").asText("").trim();
        String videoUrl = firstNonBlank(
                entry.path("webpage_url").asText(""),
                httpUrl(entry.path("url").asText("")),
                videoId.isBlank() ? "" : "https://www.youtube.com/watch?v=" + videoId);
        if (videoUrl.isBlank()) {
            return null;
        }

        String title = firstNonBlank(entry.path("title").asText(""), "Resultado de yt-dlp");
        String author = firstNonBlank(
                entry.path("channel").asText(""),
                entry.path("uploader").asText(""),
                entry.path("artist").asText(""),
                "YouTube");
        long durationMs = Math.max(0, Math.round(entry.path("duration").asDouble(0) * 1000));
        String artworkUrl = lastThumbnailUrl(entry.path("thumbnails"));

        AudioTrackInfo info = new AudioTrackInfo(
                title,
                author,
                durationMs,
                videoId.isBlank() ? videoUrl : videoId,
                false,
                videoUrl,
                artworkUrl.isBlank() ? null : artworkUrl,
                null
        );
        return new SearchTrack(info, this, playerManager, httpSourceManager);
    }

    private String lastThumbnailUrl(JsonNode thumbnails) {
        if (!thumbnails.isArray() || thumbnails.isEmpty()) {
            return "";
        }
        return thumbnails.get(thumbnails.size() - 1).path("url").asText("");
    }

    private String httpUrl(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        String trimmed = value.trim();
        return trimmed.startsWith("http://") || trimmed.startsWith("https://") ? trimmed : "";
    }

    /**
     * Devuelve una pista respaldada por HTTP, o null si yt-dlp no pudo resolver el audio.
     */
    public DirectTrack resolve(AudioTrack failedTrack, AudioPlayerManager playerManager,
                               HttpAudioSourceManager httpSourceManager) {
        if (failedTrack == null || playerManager == null || httpSourceManager == null) {
            return null;
        }
        String videoUrl = failedTrack.getInfo().uri;
        if (videoUrl == null || videoUrl.isBlank()
                || (!videoUrl.contains("youtube.com/watch") && !videoUrl.contains("youtu.be/"))) {
            videoUrl = "https://www.youtube.com/watch?v=" + failedTrack.getIdentifier();
        }
        return resolveFromUrl(videoUrl, failedTrack.getInfo(), playerManager, httpSourceManager);
    }

    /**
     * Resuelve un enlace pegado directamente por el usuario y devuelve una pista
     * lista para reproducir con sus metadatos reales.
     */
    public DirectTrack resolveUrlAsTrack(String videoUrl, AudioPlayerManager playerManager,
                                         HttpAudioSourceManager httpSourceManager) {
        return resolveFromUrl(videoUrl, null, playerManager, httpSourceManager);
    }

    DirectTrack resolveFromUrl(String videoUrl, AudioTrackInfo baseInfo, AudioPlayerManager playerManager,
                               HttpAudioSourceManager httpSourceManager) {
        if (!isAvailable() || videoUrl == null || videoUrl.isBlank()) {
            return null;
        }

        List<String> command = baseCommand();
        command.add("--no-playlist");
        command.add("--socket-timeout");
        command.add("15");
        command.add("--retries");
        command.add("1");
        command.add("--dump-single-json");
        command.add("-f");
        command.add(FORMAT_SELECTOR);
        command.add(videoUrl);

        CommandResult result = runCommand(command, TIMEOUT_SECONDS);
        if (result.exitCode != 0) {
            log.warn("yt-dlp terminó con código {} al resolver {}", result.exitCode, videoUrl);
            return null;
        }

        try {
            JsonNode json = objectMapper.readTree(result.output);
            String directUrl = extractDirectUrl(json);
            if (directUrl.isBlank()) {
                log.warn("yt-dlp no devolvió una URL directa para {}", videoUrl);
                return null;
            }
            if (isHlsManifest(directUrl)) {
                log.warn("yt-dlp solo devolvió un manifiesto HLS para {}; "
                        + "Lavaplayer no puede reproducirlo sin un decodificador adicional.", videoUrl);
                return null;
            }

            long durationSeconds = json.path("duration").asLong(baseInfo == null ? 0 : baseInfo.length / 1000);
            String title = firstNonBlank(json.path("title").asText(""),
                    baseInfo == null ? "" : baseInfo.title);
            String author = firstNonBlank(
                    json.path("channel").asText(""),
                    json.path("uploader").asText(""),
                    baseInfo == null ? "" : baseInfo.author);
            AudioTrackInfo info = new AudioTrackInfo(
                    title.isBlank() ? "Pista de YouTube" : title,
                    author.isBlank() ? "YouTube" : author,
                    durationSeconds * 1000L,
                    baseInfo == null ? videoUrl : baseInfo.identifier,
                    false,
                    videoUrl,
                    baseInfo == null ? null : baseInfo.artworkUrl,
                    null
            );

            AudioTrack httpTrack = loadHttpTrack(playerManager, directUrl);
            if (!(httpTrack instanceof InternalAudioTrack internalTrack)) {
                log.warn("La pista HTTP resuelta no es reproducible internamente.");
                return null;
            }
            return new DirectTrack(info, internalTrack, httpSourceManager);
        } catch (Exception e) {
            log.warn("No se pudo procesar la respuesta de yt-dlp para {}", videoUrl, e);
            return null;
        }
    }

    private String extractDirectUrl(JsonNode json) {
        String directUrl = json.path("url").asText("").trim();
        if (!directUrl.isBlank()) {
            return directUrl;
        }
        JsonNode requestedFormats = json.path("requested_formats");
        if (requestedFormats.isArray()) {
            for (JsonNode format : requestedFormats) {
                String candidate = format.path("url").asText("").trim();
                if (!candidate.isBlank()) {
                    return candidate;
                }
            }
        }
        JsonNode formats = json.path("formats");
        if (formats.isArray()) {
            for (int i = formats.size() - 1; i >= 0; i--) {
                String candidate = formats.get(i).path("url").asText("").trim();
                if (!candidate.isBlank()) {
                    return candidate;
                }
            }
        }
        return "";
    }

    private boolean isHlsManifest(String url) {
        String withoutQuery = url.split("\\?", 2)[0].toLowerCase(java.util.Locale.ROOT);
        return withoutQuery.endsWith(".m3u8") || url.toLowerCase(java.util.Locale.ROOT).contains("manifest.googlevideo");
    }

    private List<String> baseCommand() {
        List<String> command = new ArrayList<>();
        command.add(executable);
        command.add("--no-warnings");
        if (cookiesFromBrowser != null) {
            command.add("--cookies-from-browser");
            command.add(cookiesFromBrowser);
        }
        return command;
    }

    private AudioTrack loadHttpTrack(AudioPlayerManager playerManager, String directUrl) {
        CountDownLatch latch = new CountDownLatch(1);
        final AudioTrack[] loaded = new AudioTrack[1];
        playerManager.loadItem(directUrl, new AudioLoadResultHandler() {
            @Override
            public void trackLoaded(AudioTrack track) {
                loaded[0] = track;
                latch.countDown();
            }

            @Override
            public void playlistLoaded(AudioPlaylist playlist) {
                if (!playlist.getTracks().isEmpty()) {
                    loaded[0] = playlist.getTracks().get(0);
                }
                latch.countDown();
            }

            @Override
            public void noMatches() {
                latch.countDown();
            }

            @Override
            public void loadFailed(FriendlyException exception) {
                log.warn("No se pudo cargar la URL directa de yt-dlp", exception);
                latch.countDown();
            }
        });

        try {
            if (!latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                log.warn("Carga de la URL directa de yt-dlp agotada por tiempo.");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return loaded[0];
    }

    private CommandResult runCommand(List<String> command, int timeoutSeconds) {
        Process process = null;
        try {
            process = new ProcessBuilder(command)
                    .redirectErrorStream(true)
                    .start();
            Process runningProcess = process;
            // La lectura se hace en paralelo: si yt-dlp se cuelga, el tiempo de espera
            // no queda bloqueado esperando el final del flujo de salida.
            CompletableFuture<String> outputFuture = CompletableFuture.supplyAsync(() -> {
                try {
                    return new String(runningProcess.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                } catch (IOException e) {
                    return "";
                }
            });

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                log.warn("yt-dlp no terminó en {} segundos; se cancela la ejecución.", timeoutSeconds);
                process.destroyForcibly();
                return new CommandResult(-1, "");
            }

            String output = outputFuture.get(5, TimeUnit.SECONDS);
            return new CommandResult(process.exitValue(), output);
        } catch (Exception e) {
            log.warn("No se pudo ejecutar yt-dlp ({})", executable, e);
            if (process != null) {
                process.destroyForcibly();
            }
            return new CommandResult(-1, "");
        }
    }

    private String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank() && !"null".equalsIgnoreCase(value.trim())) {
                return value.trim();
            }
        }
        return "";
    }

    private record CommandResult(int exitCode, String output) {
    }

    /** Pista con metadatos de yt-dlp que delega la reproducción en HttpAudioSourceManager. */
    public static class DirectTrack extends DelegatedAudioTrack {
        private final InternalAudioTrack delegate;
        private final AudioSourceManager sourceManager;
        private final AudioTrackInfo trackInfo;

        public DirectTrack(AudioTrackInfo trackInfo, InternalAudioTrack delegate,
                           AudioSourceManager sourceManager) {
            super(trackInfo);
            this.trackInfo = trackInfo;
            this.delegate = delegate;
            this.sourceManager = sourceManager;
        }

        @Override
        public void process(LocalAudioTrackExecutor executor) throws Exception {
            processDelegate(delegate, executor);
        }

        @Override
        public AudioSourceManager getSourceManager() {
            return sourceManager;
        }

        @Override
        public DirectTrack makeClone() {
            return new DirectTrack(trackInfo, (InternalAudioTrack) delegate.makeClone(), sourceManager);
        }
    }

    /**
     * Resultado de búsqueda de yt-dlp: guarda los metadatos ya obtenidos y resuelve
     * la URL directa solo cuando empieza la reproducción.
     */
    static final class SearchTrack extends DelegatedAudioTrack {
        private final YtDlpAudioResolver resolver;
        private final AudioPlayerManager playerManager;
        private final HttpAudioSourceManager httpSourceManager;

        SearchTrack(AudioTrackInfo info, YtDlpAudioResolver resolver, AudioPlayerManager playerManager,
                    HttpAudioSourceManager httpSourceManager) {
            super(info);
            this.resolver = resolver;
            this.playerManager = playerManager;
            this.httpSourceManager = httpSourceManager;
        }

        @Override
        public void process(LocalAudioTrackExecutor executor) throws Exception {
            DirectTrack resolved = resolver.resolveFromUrl(trackInfo.uri, trackInfo, playerManager, httpSourceManager);
            if (resolved == null) {
                throw new FriendlyException("yt-dlp no pudo resolver el audio de esta canción.",
                        FriendlyException.Severity.COMMON, null);
            }
            processDelegate(resolved, executor);
        }

        @Override
        public AudioSourceManager getSourceManager() {
            return httpSourceManager;
        }

        @Override
        public SearchTrack makeClone() {
            return new SearchTrack(trackInfo, resolver, playerManager, httpSourceManager);
        }
    }
}
