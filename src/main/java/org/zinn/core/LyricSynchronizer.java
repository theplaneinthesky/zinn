package org.zinn.core;

import org.zinn.api.LrcLibClient;
import org.zinn.api.LrcLibResult;
import org.zinn.model.LyricParser;
import org.zinn.model.TrackMetadata;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.NavigableMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Puente entre el reproductor y LRCLIB. Toda la red vive en {@link LrcLibClient}
 * y todo el parseo LRC en {@link LyricParser}. Un contador de generación evita
 * que una respuesta antigua sobrescriba las letras de la canción actual.
 */
public class LyricSynchronizer {

    public enum LyricStatus {
        IDLE,
        LOADING,
        SYNCHRONIZED,
        UNSYNCED,
        NOT_FOUND
    }

    private static final Logger log = LoggerFactory.getLogger(LyricSynchronizer.class);
    private static final long MIN_OFFSET_MS = -60_000L;
    private static final long MAX_OFFSET_MS = 60_000L;

    private final LrcLibClient client = new LrcLibClient();
    private final AtomicLong requestId = new AtomicLong();

    private volatile LyricStatus status = LyricStatus.IDLE;
    private volatile NavigableMap<Long, String> lyrics = Collections.emptyNavigableMap();
    private volatile String plainLyrics;
    private volatile long offsetMs = 0L;

    public void loadLyricsForTrack(String title, String artist, long durationInSeconds) {
        long generation = requestId.incrementAndGet();
        lyrics = Collections.emptyNavigableMap();
        plainLyrics = null;
        status = LyricStatus.LOADING;

        TrackMetadata metadata = TrackMetadata.from(title, artist, durationInSeconds);
        CompletableFuture.runAsync(() -> {
            LrcLibResult result = null;
            try {
                result = client.fetchLyrics(metadata);
            } catch (RuntimeException e) {
                log.warn("Fallo inesperado al buscar letras en LRCLIB", e);
            }
            if (requestId.get() != generation) {
                // La canción cambió o se detuvo mientras la consulta estaba en vuelo.
                return;
            }
            applyResult(result);
        });
    }

    private void applyResult(LrcLibResult result) {
        if (result != null && result.hasSyncedLyrics()) {
            LyricParser parser = new LyricParser();
            parser.parse(result.syncedLyrics());
            if (!parser.isEmpty()) {
                lyrics = parser.getLines();
                status = LyricStatus.SYNCHRONIZED;
                return;
            }
        }
        if (result != null && result.hasPlainLyrics()) {
            plainLyrics = result.plainLyrics();
            status = LyricStatus.UNSYNCED;
            return;
        }
        status = LyricStatus.NOT_FOUND;
    }

    /**
     * Letra visible para la posición actual. Mantiene el contrato anterior:
     * mientras se consulta devuelve un aviso y devuelve null cuando no hay
     * letras sincronizadas disponibles.
     */
    public String getLyricAtTime(long positionInMilliseconds) {
        if (status == LyricStatus.LOADING) {
            return "Buscando letras sincronizadas en LRCLIB...";
        }
        if (status != LyricStatus.SYNCHRONIZED) {
            return null;
        }
        long effectivePosition = Math.max(0L, positionInMilliseconds + offsetMs);
        var entry = lyrics.floorEntry(effectivePosition);
        return entry != null ? entry.getValue() : "~~~";
    }

    public long getOffsetMs() {
        return offsetMs;
    }

    public void setOffsetMs(long offsetMs) {
        this.offsetMs = clampOffset(offsetMs);
    }

    public void adjustOffsetMs(long deltaMs) {
        setOffsetMs(offsetMs + deltaMs);
    }

    public void resetOffset() {
        this.offsetMs = 0L;
    }

    private static long clampOffset(long value) {
        return Math.max(MIN_OFFSET_MS, Math.min(MAX_OFFSET_MS, value));
    }

    public LyricStatus getStatus() {
        return status;
    }

    public String getPlainLyrics() {
        return plainLyrics;
    }

    public void clear() {
        requestId.incrementAndGet();
        lyrics = Collections.emptyNavigableMap();
        plainLyrics = null;
        status = LyricStatus.IDLE;
        offsetMs = 0L;
    }
}
