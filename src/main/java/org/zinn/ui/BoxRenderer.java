package org.zinn.ui;

import java.util.Locale;

/**
 * Marcos Unicode redondeados, filas alineadas y barra de progreso.
 *
 * Todas las cadenas que produce ocupan exactamente {@link #boxWidth()}
 * columnas visuales: el uso de {@link AnsiStyle} ignora las secuencias de color
 * y respeta los caracteres anchos, así que el borde derecho queda alineado
 * aunque el contenido tenga acentos o emojis.
 */
public final class BoxRenderer {

    public static final int MIN_WIDTH = 48;
    public static final int MAX_WIDTH = 92;
    public static final int MIN_FALLBACK_WIDTH = 8;

    private final ThemePalette theme;
    private final int boxWidth;
    private final int contentWidth;

    public BoxRenderer(ThemePalette theme, int boxWidth) {
        this.theme = theme != null ? theme : ThemePalette.defaultTheme();
        this.boxWidth = Math.max(MIN_FALLBACK_WIDTH, boxWidth);
        this.contentWidth = Math.max(1, this.boxWidth - 4);
    }

    /**
     * Ancho responsivo: {@code min(terminalWidth - 2, 92)} con un mínimo de 48
     * columnas cuando hay espacio. En terminales más estrechas se degrada al
     * ancho real disponible para no provocar saltos de línea.
     */
    public static BoxRenderer forTerminalWidth(int terminalWidth, ThemePalette theme) {
        int available = Math.max(MIN_FALLBACK_WIDTH, terminalWidth - 2);
        int width = Math.min(MAX_WIDTH, available);
        if (width < MIN_WIDTH) {
            width = Math.max(MIN_FALLBACK_WIDTH, available);
        }
        return new BoxRenderer(theme, width);
    }

    public int boxWidth() {
        return boxWidth;
    }

    /** Columnas disponibles para contenido dentro de {@code │ … │}. */
    public int contentWidth() {
        return contentWidth;
    }

    public ThemePalette theme() {
        return theme;
    }

    public String topBorder(String title) {
        String label = normalizedLabel(title);
        if (label.isEmpty()) {
            return paint(theme.border(), "╭" + "─".repeat(boxWidth - 2) + "╮");
        }
        int maxLabel = Math.max(0, boxWidth - 4);
        label = AnsiStyle.fitToWidth(label, maxLabel);
        int labelWidth = AnsiStyle.visibleWidth(label);
        int fill = Math.max(1, boxWidth - 3 - labelWidth);
        return paint(theme.border(), "╭─")
                + paint(theme.accent(), label)
                + paint(theme.border(), "─".repeat(fill) + "╮");
    }

    public String sectionDivider(String title) {
        String label = normalizedLabel(title);
        int available = Math.max(0, boxWidth - 2);
        if (label.isEmpty()) {
            return paint(theme.border(), "├" + "─".repeat(available) + "┤");
        }
        label = AnsiStyle.fitToWidth(label, Math.max(0, available - 4));
        int labelWidth = AnsiStyle.visibleWidth(label);
        int remaining = Math.max(0, available - labelWidth);
        int left = remaining / 2;
        int right = remaining - left;
        return paint(theme.border(), "├" + "─".repeat(left))
                + paint(theme.accent(), label)
                + paint(theme.border(), "─".repeat(right) + "┤");
    }

    public String bottomBorder() {
        return paint(theme.border(), "╰" + "─".repeat(boxWidth - 2) + "╯");
    }

    public String row(String content) {
        String safe = AnsiStyle.ensureClosed(content);
        String fitted = AnsiStyle.fitToWidth(safe, contentWidth);
        String padded = AnsiStyle.padRight(fitted, contentWidth);
        return paint(theme.border(), "│")
                + " " + padded + " "
                + paint(theme.border(), "│");
    }

    public String centeredRow(String content) {
        return row(AnsiStyle.center(content, contentWidth));
    }

    /**
     * Alinea {@code left} a la izquierda y {@code right} a la derecha dentro
     * del mismo marco. Si no caben, se recorta primero el texto izquierdo.
     */
    public String splitRow(String left, String right) {
        String rightSafe = AnsiStyle.ensureClosed(right);
        int rightWidth = AnsiStyle.visibleWidth(rightSafe);
        int leftBudget = Math.max(0, contentWidth - rightWidth - 1);
        String leftSafe = AnsiStyle.fitToWidth(AnsiStyle.ensureClosed(left), leftBudget);
        int leftWidth = AnsiStyle.visibleWidth(leftSafe);
        if (leftWidth + rightWidth + 1 > contentWidth) {
            rightSafe = AnsiStyle.fitToWidth(rightSafe, Math.max(0, contentWidth - leftWidth - 1));
            rightWidth = AnsiStyle.visibleWidth(rightSafe);
        }
        int gap = Math.max(0, contentWidth - leftWidth - rightWidth);
        return row(leftSafe + " ".repeat(gap) + rightSafe);
    }

    /**
     * Barra {@code <actual> ━━━●──── <total>} ajustada a {@code innerWidth}
     * columnas. Con duración 0 o posición fuera de rango no divide por cero.
     */
    public static String renderProgressBar(long positionMs, long durationMs, int innerWidth,
                                           ThemePalette theme) {
        if (innerWidth <= 0) {
            return "";
        }
        ThemePalette active = theme != null ? theme : ThemePalette.defaultTheme();
        long duration = Math.max(0L, durationMs);
        long position = Math.max(0L, positionMs);
        if (duration > 0) {
            position = Math.min(position, duration);
        } else {
            position = 0L;
        }

        String left = formatTime(position);
        String right = formatTime(duration);
        int timeColumns = AnsiStyle.visibleWidth(left) + AnsiStyle.visibleWidth(right) + 2;
        if (innerWidth <= timeColumns + 1) {
            return AnsiStyle.fitToWidth(
                    paint(active, active.accent(), left) + " "
                            + paint(active, active.textMuted(), right),
                    innerWidth);
        }

        int trackWidth = innerWidth - timeColumns;
        double percent = duration > 0 ? (double) position / (double) duration : 0.0;
        percent = Math.max(0.0, Math.min(1.0, percent));
        int head = (int) Math.round(percent * (trackWidth - 1));
        head = Math.max(0, Math.min(trackWidth - 1, head));
        int filled = head;
        int empty = Math.max(0, trackWidth - head - 1);

        String bar = paint(active, active.progressFilled(), "━".repeat(filled))
                + paint(active, active.progressHead(), "●")
                + paint(active, active.progressEmpty(), "─".repeat(empty));

        return paint(active, active.accent(), left) + " " + bar + " "
                + paint(active, active.textMuted(), right);
    }

    /** Hora corta: {@code mm:ss} o {@code h:mm:ss} si supera una hora. */
    public static String formatTime(long milliseconds) {
        if (milliseconds <= 0) {
            return "00:00";
        }
        long totalSeconds = milliseconds / 1000;
        long hours = totalSeconds / 3600;
        long minutes = (totalSeconds % 3600) / 60;
        long seconds = totalSeconds % 60;
        if (hours > 0) {
            return String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format(Locale.ROOT, "%02d:%02d", minutes, seconds);
    }

    private String normalizedLabel(String title) {
        if (title == null) {
            return "";
        }
        String trimmed = title.trim();
        return trimmed.isEmpty() ? "" : " " + trimmed + " ";
    }

    private String paint(String color, String text) {
        return paint(theme, color, text);
    }

    private static String paint(ThemePalette palette, String color, String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        return AnsiStyle.fg(palette, color) + text + AnsiStyle.RESET;
    }
}
