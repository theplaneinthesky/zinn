package org.zinn.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Persistencia ligera de los desfases de sincronía de letras por pista.
 * El archivo está ignorado por git y solo guarda identificadores y milisegundos.
 */
public final class LyricOffsetStore {

    private static final Logger log = LoggerFactory.getLogger(LyricOffsetStore.class);

    public static final String FILE_NAME = "zinn-offsets.properties";
    public static final long MAX_OFFSET_MS = 60_000L;

    private final Path path;
    private final Properties properties = new Properties();

    public LyricOffsetStore(Path path) {
        this.path = path;
        load();
    }

    /** Devuelve 0 si la pista no tiene desfase guardado o el valor no es válido. */
    public synchronized long get(String trackId) {
        if (trackId == null || trackId.isBlank()) {
            return 0L;
        }
        String value = properties.getProperty(trackId);
        if (value == null) {
            return 0L;
        }
        try {
            return clamp(Long.parseLong(value.trim()));
        } catch (NumberFormatException e) {
            log.warn("Desfase inválido para '{}' en {}: {}", trackId, path, value);
            return 0L;
        }
    }

    /**
     * Guarda el desfase de una pista. Un valor de 0 elimina la entrada para no
     * acumular claves sin efecto. Los errores de disco solo se registran en el log.
     */
    public synchronized void set(String trackId, long offsetMs) {
        if (trackId == null || trackId.isBlank()) {
            return;
        }

        long clamped = clamp(offsetMs);
        if (clamped == 0L) {
            if (properties.remove(trackId) == null) {
                return;
            }
        } else {
            String next = Long.toString(clamped);
            if (next.equals(properties.getProperty(trackId))) {
                return;
            }
            properties.setProperty(trackId, next);
        }
        persist();
    }

    public static long clamp(long offsetMs) {
        return Math.max(-MAX_OFFSET_MS, Math.min(MAX_OFFSET_MS, offsetMs));
    }

    private void load() {
        if (path == null || !Files.isRegularFile(path)) {
            return;
        }
        try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            properties.load(reader);
        } catch (IOException | RuntimeException e) {
            log.warn("No se pudo leer {}; se usarán desfases vacíos.", path, e);
        }
    }

    private void persist() {
        if (path == null) {
            return;
        }
        try {
            Path parent = path.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            try (var writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                properties.store(writer, "Zinn Terminal Player - desfases de letras por pista");
            }
        } catch (IOException | RuntimeException e) {
            log.warn("No se pudo guardar {}", path, e);
        }
    }
}
