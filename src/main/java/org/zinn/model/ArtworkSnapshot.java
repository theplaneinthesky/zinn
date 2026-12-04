package org.zinn.model;

import java.awt.image.BufferedImage;

/**
 * Instantánea inmutable de la carátula asociada a la pista actual.
 *
 * <p>{@code image == null} significa que la descarga terminó sin éxito (URL
 * caída, formato no soportado, pista local sin {@code artworkUrl}...) y la TUI
 * debe mostrar el reproductor sin portada.</p>
 */
public record ArtworkSnapshot(String url, BufferedImage image) {

    public static ArtworkSnapshot empty(String url) {
        return new ArtworkSnapshot(url, null);
    }

    public boolean hasImage() {
        return image != null;
    }
}
