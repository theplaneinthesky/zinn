package org.zinn.model;

import java.util.List;

/**
 * Ventana de contexto de letras ya sincronizadas: las líneas anteriores,
 * la línea activa y las siguientes. Es inmutable y siempre publica listas
 * no modificables para que la TUI pueda leerla sin sincronización adicional.
 *
 * {@code currentLine} es {@code null} cuando la reproducción aún no ha
 * alcanzado el primer timestamp; en ese caso {@code nextLines} anticipa las
 * primeras líneas que están por venir.
 */
public record LyricWindow(List<String> previousLines, String currentLine, List<String> nextLines) {

    public LyricWindow {
        previousLines = previousLines == null ? List.of() : List.copyOf(previousLines);
        nextLines = nextLines == null ? List.of() : List.copyOf(nextLines);
    }

    /** Ventana vacía: sin letras sincronizadas disponibles. */
    public static LyricWindow empty() {
        return new LyricWindow(List.of(), null, List.of());
    }

    public boolean hasCurrentLine() {
        return currentLine != null;
    }

    public boolean isEmpty() {
        return currentLine == null && previousLines.isEmpty() && nextLines.isEmpty();
    }
}
