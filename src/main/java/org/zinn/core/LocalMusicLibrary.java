package org.zinn.core;

import com.sedmelluq.discord.lavaplayer.player.AudioLoadResultHandler;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.source.AudioSourceManager;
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
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Escanea una carpeta local de música y carga los archivos en Lavaplayer.
 * Funciona sin conexión y nunca falla por permisos: los directorios inaccesibles
 * se omiten y el resto del escaneo continúa.
 */
public class LocalMusicLibrary {

    private static final Logger log = LoggerFactory.getLogger(LocalMusicLibrary.class);
    private static final Set<String> SUPPORTED_EXTENSIONS =
            Set.of(".mp3", ".flac", ".wav", ".ogg", ".m4a", ".opus", ".aac");
    private static final int MAX_DEPTH = 4;
    private static final int MAX_SCANNED_FILES = 5000;
    private static final int LOAD_TIMEOUT_SECONDS = 15;

    private volatile Path directory;

    public LocalMusicLibrary(Path directory) {
        this.directory = normalize(directory);
    }

    public Path getDirectory() {
        return directory;
    }

    public void setDirectory(Path directory) {
        this.directory = normalize(directory);
    }

    public boolean isConfigured() {
        return directory != null && Files.isDirectory(directory);
    }

    /**
     * Devuelve los archivos de audio que coinciden con la consulta, sin límite de
     * resultados ni carga previa en Lavaplayer. Una consulta vacía o "*" lista todo.
     */
    public List<LocalAudioEntry> scanAll(String query) {
        if (!isConfigured()) {
            return List.of();
        }

        String normalizedQuery = query == null ? "" : query.trim();
        List<LocalAudioEntry> candidates = new ArrayList<>();
        int[] scanned = {0};

        try {
            Files.walkFileTree(directory, Set.of(), MAX_DEPTH, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    if (++scanned[0] > MAX_SCANNED_FILES) {
                        return FileVisitResult.TERMINATE;
                    }
                    if (!attributes.isRegularFile() || !isSupportedFile(file)) {
                        return FileVisitResult.CONTINUE;
                    }
                    if (matchesQuery(file, directory, normalizedQuery)) {
                        candidates.add(toEntry(file));
                        if (candidates.size() >= MAX_SCANNED_FILES) {
                            return FileVisitResult.TERMINATE;
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exception) {
                    // Archivos o carpetas sin permisos: se omiten sin detener el escaneo.
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException | RuntimeException e) {
            log.warn("No se pudo recorrer la carpeta local {}", directory, e);
        }

        candidates.sort(comparatorFor(normalizedQuery, directory));
        return List.copyOf(candidates);
    }

    /**
     * Devuelve hasta {@code limit} archivos de audio que coinciden con la consulta.
     * Una consulta vacía o "*" lista los primeros archivos encontrados.
     */
    public List<Path> scan(String query, int limit) {
        if (limit <= 0) {
            return List.of();
        }
        List<LocalAudioEntry> entries = scanAll(query);
        return entries.stream()
                .limit(limit)
                .map(LocalAudioEntry::path)
                .toList();
    }

    private boolean matchesQuery(Path file, Path root, String query) {
        return query.isEmpty() || "*".equals(query) || matches(file, root, query);
    }

    private static LocalAudioEntry toEntry(Path file) {
        return new LocalAudioEntry(file, inferTitle(file), inferAuthor(file));
    }

    private static Comparator<LocalAudioEntry> comparatorFor(String query, Path root) {
        String normalizedQuery = normalizeForMatch(query).trim();
        return Comparator
                .comparingInt((LocalAudioEntry entry) -> matchRank(entry.path(), root, normalizedQuery))
                .thenComparing(entry -> normalizeForMatch(entry.path().getFileName().toString()));
    }

    /**
     * Prioridad de coincidencia: 0 igualdad, 1 empieza por la consulta,
     * 2 contiene la frase exacta, 3 contiene todas las palabras y 4 solo
     * coincide en la ruta relativa. Los valores bajos se muestran primero.
     */
    private static int matchRank(Path file, Path root, String normalizedQuery) {
        if (normalizedQuery.isBlank()) {
            return 0;
        }
        String fileName = normalizeForMatch(baseName(file));
        if (fileName.equals(normalizedQuery)) {
            return 0;
        }
        if (fileName.startsWith(normalizedQuery)) {
            return 1;
        }
        if (fileName.contains(normalizedQuery)) {
            return 2;
        }
        if (containsAllTokens(fileName, normalizedQuery)) {
            return 3;
        }
        return 4;
    }

    private static boolean containsAllTokens(String text, String normalizedQuery) {
        for (String token : normalizedQuery.split("\\s+")) {
            if (!token.isBlank() && !text.contains(token)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Carga un archivo local y corrige metadatos vacíos ("Unknown title") a partir del nombre.
     * Devuelve null si Lavaplayer no puede abrirlo.
     */
    public AudioTrack load(Path file, AudioPlayerManager playerManager) {
        if (file == null || playerManager == null) {
            return null;
        }

        CountDownLatch latch = new CountDownLatch(1);
        final AudioTrack[] loaded = new AudioTrack[1];

        playerManager.loadItem(file.toAbsolutePath().normalize().toString(), new AudioLoadResultHandler() {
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
                log.warn("No se pudo cargar el archivo local {}", file, exception);
                latch.countDown();
            }
        });

        try {
            if (!latch.await(LOAD_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                log.warn("La carga del archivo local {} agotó el tiempo de espera.", file);
                return null;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }

        AudioTrack track = loaded[0];
        return track == null ? null : applyFallbackMetadata(track, file);
    }

    private AudioTrack applyFallbackMetadata(AudioTrack track, Path file) {
        AudioTrackInfo info = track.getInfo();
        boolean unknownTitle = info.title == null || info.title.isBlank()
                || info.title.toLowerCase(Locale.ROOT).contains("unknown title");
        boolean unknownAuthor = info.author == null || info.author.isBlank()
                || info.author.toLowerCase(Locale.ROOT).contains("unknown artist");

        if (!unknownTitle && !unknownAuthor) {
            return track;
        }

        String title = unknownTitle ? inferTitle(file) : info.title;
        String author = unknownAuthor ? inferAuthor(file) : info.author;
        if (author == null || author.isBlank()) {
            author = "Desconocido";
        }

        log.info("Metadatos locales incompletos en {}; se usará «{}» de «{}».", file, title, author);
        AudioTrackInfo patched = new AudioTrackInfo(
                title,
                author,
                info.length,
                info.identifier,
                info.isStream,
                info.uri,
                info.artworkUrl,
                info.isrc
        );
        return new MetadataTrack(patched, track, track.getSourceManager());
    }

    public static boolean isSupportedFile(Path file) {
        if (file == null) {
            return false;
        }
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        return SUPPORTED_EXTENSIONS.stream().anyMatch(name::endsWith);
    }

    /** Título limpio inferido del nombre del archivo, sin número de pista ni extensión. */
    public static String inferTitle(Path file) {
        String base = baseName(file);
        int separator = base.indexOf(" - ");
        if (separator > 0 && separator + 3 < base.length()) {
            return base.substring(separator + 3).trim();
        }
        return base;
    }

    /** Autor inferido del patrón «Artista - Título». Devuelve cadena vacía si no se puede deducir. */
    public static String inferAuthor(Path file) {
        String base = baseName(file);
        int separator = base.indexOf(" - ");
        if (separator > 0) {
            return base.substring(0, separator).trim();
        }
        return "";
    }

    public static boolean matches(Path file, Path root, String query) {
        String haystack = normalizeForMatch(relativeText(file, root));
        for (String token : normalizeForMatch(query).split("\\s+")) {
            if (!token.isBlank() && !haystack.contains(token)) {
                return false;
            }
        }
        return true;
    }

    static String normalizeForMatch(String text) {
        if (text == null) {
            return "";
        }
        String decomposed = Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFD);
        return decomposed.replaceAll("\\p{M}+", "");
    }

    private static String relativeText(Path file, Path root) {
        try {
            return root.relativize(file).toString();
        } catch (IllegalArgumentException e) {
            return file.toString();
        }
    }

    private static String baseName(Path file) {
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            name = name.substring(0, dot);
        }
        name = name.replace('_', ' ');
        // Quita el número de pista («01. », «01 - », «01) ») antes de normalizar puntos.
        name = name.replaceFirst("^\\s*\\d{1,3}\\s*[-.)]\\s*", "");
        name = name.replace('.', ' ').replaceAll("\\s+", " ").trim();
        return name;
    }

    private static Path normalize(Path path) {
        return path == null ? null : path.toAbsolutePath().normalize();
    }

    /**
     * Envoltorio que conserva los metadatos corregidos y delega la reproducción
     * en la pista local original.
     */
    private static final class MetadataTrack extends DelegatedAudioTrack {

        private final AudioTrack delegate;
        private final AudioSourceManager sourceManager;

        private MetadataTrack(AudioTrackInfo info, AudioTrack delegate, AudioSourceManager sourceManager) {
            super(info);
            this.delegate = delegate;
            this.sourceManager = sourceManager;
        }

        @Override
        public void process(LocalAudioTrackExecutor executor) throws Exception {
            if (delegate instanceof InternalAudioTrack internalTrack) {
                processDelegate(internalTrack, executor);
            } else {
                throw new FriendlyException("El archivo local no se puede reproducir internamente.",
                        FriendlyException.Severity.COMMON, null);
            }
        }

        @Override
        public AudioSourceManager getSourceManager() {
            return sourceManager;
        }

        @Override
        public MetadataTrack makeClone() {
            return new MetadataTrack(trackInfo, delegate.makeClone(), sourceManager);
        }
    }
}
