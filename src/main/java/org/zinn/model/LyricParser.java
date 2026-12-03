package org.zinn.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parser LRC tolerante: admite timestamps con centésimas o milésimas, varios
 * timestamps por línea, etiquetas de metadatos y el desplazamiento global
 * {@code [offset:+/-ms]}. La lectura es segura en concurrencia porque publica
 * una copia inmutable del mapa tras cada parseo.
 */
public final class LyricParser {

    private static final Pattern TIMESTAMP = Pattern.compile(
            "\\[(\\d{1,3}):(\\d{2})(?:[.,:](\\d{1,3}))?\\]");
    private static final Pattern OFFSET_TAG = Pattern.compile(
            "(?i)\\[offset:\\s*([+-]?\\d+)\\s*]");

    private volatile NavigableMap<Long, String> lines = Collections.emptyNavigableMap();

    /**
     * Procesa un texto LRC completo. Un texto nulo o vacío deja el parser sin líneas.
     */
    public synchronized void parse(String rawLrc) {
        TreeMap<Long, String> parsed = new TreeMap<>();
        if (rawLrc == null || rawLrc.isBlank()) {
            lines = Collections.unmodifiableNavigableMap(parsed);
            return;
        }

        long offsetMs = 0;
        List<PendingLine> pending = new ArrayList<>();

        for (String line : rawLrc.split("\\r?\\n")) {
            Matcher offsetMatcher = OFFSET_TAG.matcher(line);
            if (offsetMatcher.find()) {
                try {
                    offsetMs = Long.parseLong(offsetMatcher.group(1));
                } catch (NumberFormatException ignored) {
                    offsetMs = 0;
                }
                continue;
            }

            Matcher timestampMatcher = TIMESTAMP.matcher(line);
            List<Long> timestamps = new ArrayList<>();
            int lastEnd = -1;
            while (timestampMatcher.find()) {
                timestamps.add(toMilliseconds(timestampMatcher));
                lastEnd = timestampMatcher.end();
            }
            if (timestamps.isEmpty()) {
                // Etiquetas [ar:], [ti:], [al:], [by:] u otras: se ignoran limpiamente.
                continue;
            }

            String text = line.substring(lastEnd).trim();
            if (text.isEmpty()) {
                text = "~~~";
            }
            pending.add(new PendingLine(timestamps, text));
        }

        for (PendingLine pendingLine : pending) {
            for (long timestamp : pendingLine.timestamps()) {
                long adjusted = Math.max(0, timestamp - offsetMs);
                parsed.put(adjusted, pendingLine.text());
            }
        }

        lines = Collections.unmodifiableNavigableMap(parsed);
    }

    private static long toMilliseconds(Matcher matcher) {
        long minutes = Long.parseLong(matcher.group(1));
        long seconds = Long.parseLong(matcher.group(2));
        long millis = 0;
        String fraction = matcher.group(3);
        if (fraction != null) {
            millis = switch (fraction.length()) {
                case 1 -> Long.parseLong(fraction) * 100;
                case 2 -> Long.parseLong(fraction) * 10;
                default -> Long.parseLong(fraction.substring(0, 3));
            };
        }
        return (minutes * 60_000) + (seconds * 1_000) + millis;
    }

    /**
     * Devuelve la letra correspondiente al instante indicado. Antes de la primera
     * línea devuelve {@code "..."} para que la TUI pueda mostrar una pausa.
     */
    public String getLineForTime(long currentTimeMs) {
        var entry = lines.floorEntry(currentTimeMs);
        return entry != null ? entry.getValue() : "...";
    }

    /** Copia inmutable de las líneas indexadas por milisegundo. */
    public NavigableMap<Long, String> getLines() {
        return lines;
    }

    public boolean isEmpty() {
        return lines.isEmpty();
    }

    private record PendingLine(List<Long> timestamps, String text) {
    }
}
