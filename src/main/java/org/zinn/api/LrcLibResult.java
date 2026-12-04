package org.zinn.api;

/**
 * Resultado de una búsqueda en LRCLIB. Puede traer letras sincronizadas,
 * solo letras planas, o ambas.
 */
public record LrcLibResult(
        String syncedLyrics,
        String plainLyrics,
        String matchedTrack,
        String matchedArtist,
        String albumName,
        long matchedDurationSeconds
) {

    public boolean hasSyncedLyrics() {
        return syncedLyrics != null && !syncedLyrics.isBlank();
    }

    public boolean hasPlainLyrics() {
        return plainLyrics != null && !plainLyrics.isBlank();
    }

    public boolean hasAnyLyrics() {
        return hasSyncedLyrics() || hasPlainLyrics();
    }
}
