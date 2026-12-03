package org.zinn.model;

/**
 * Consulta candidata para buscar letras en LRCLIB.
 * El título y el artista llegan ya limpios de ruido de YouTube o del nombre de archivo.
 */
public record SearchCandidate(String trackName, String artistName) {

    public SearchCandidate {
        trackName = trackName == null ? "" : trackName.trim();
        artistName = artistName == null ? "" : artistName.trim();
    }

    public boolean hasArtist() {
        return !artistName.isBlank();
    }

    public boolean isEmpty() {
        return trackName.isBlank();
    }
}
