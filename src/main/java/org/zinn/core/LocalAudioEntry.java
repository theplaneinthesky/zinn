package org.zinn.core;

import java.nio.file.Path;

/**
 * Resultado ligero de una búsqueda local. No abre el archivo ni consulta
 * Lavaplayer: solo guarda la ruta y los metadatos deducidos del nombre.
 */
public record LocalAudioEntry(Path path, String displayTitle, String displayArtist) {

    public LocalAudioEntry {
        displayTitle = displayTitle == null ? "" : displayTitle.trim();
        displayArtist = displayArtist == null ? "" : displayArtist.trim();
    }
}
