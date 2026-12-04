package org.zinn.ui;

import org.zinn.core.ZinnSettings;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Marcos Unicode redondeados, filas alineadas y barra de progreso.
 *
 * Todas las cadenas que produce ocupan exactamente {@link #boxWidth()}
 * columnas visuales: el uso de {@link AnsiStyle} ignora las secuencias de color
 * y respeta los caracteres anchos, así que el borde derecho queda alineado
 * aunque el contenido tenga acentos o emojis. Cada fila pinta además el fondo
 * global del tema para que no aparezcan huecos negros en las tarjetas.
 */
public final class BoxRenderer {

    public static final int MIN_WIDTH = 48;
    public static final int MAX_WIDTH = 92;
    /** Tope de contenido de la escala compacta. */
    public static final int COMPACT_WIDTH = 64;
    /** Tope de contenido de la escala media (predeterminada). */
    public static final int MEDIUM_WIDTH = 76;
    /** Tope de contenido de la escala amplia. */
    public static final int WIDE_WIDTH = 92;
    public static final int MIN_FALLBACK_WIDTH = 8;

    /** Ancho mínimo del marco para reservar el bloque lateral de portada. */
    public static final int ARTWORK_MIN_WIDTH = 88;
    /** Columnas reservadas para la portada pixel-art (fase siguiente). */
    public static final int ARTWORK_COLUMNS = 20;

    private final ThemePalette theme;
    private final int boxWidth;
    private final int contentWidth;
    private final boolean showBorders;
    private final int leftMargin;

    public BoxRenderer(ThemePalette theme, int boxWidth) {
        this(theme, boxWidth, true);
    }

    public BoxRenderer(ThemePalette theme, int boxWidth, boolean showBorders) {
        this(theme, boxWidth, showBorders, 0);
    }

    public BoxRenderer(ThemePalette theme, int boxWidth, boolean showBorders, int leftMargin) {
        this.theme = theme != null ? theme : ThemePalette.defaultTheme();
        this.boxWidth = Math.max(MIN_FALLBACK_WIDTH, boxWidth);
        this.contentWidth = Math.max(1, this.boxWidth - 4);
        this.showBorders = showBorders;
        this.leftMargin = Math.max(0, leftMargin);
    }

    /**
     * Ancho responsivo: {@code min(terminalWidth - 2, 92)} con un mínimo de 48
     * columnas cuando hay espacio. En terminales más estrechas se degrada al
     * ancho real disponible para no provocar saltos de línea.
     */
    public static BoxRenderer forTerminalWidth(int terminalWidth, ThemePalette theme) {
        return forTerminalWidth(terminalWidth, theme, true);
    }

    public static BoxRenderer forTerminalWidth(int terminalWidth, ThemePalette theme,
                                              boolean showBorders) {
        return forTerminal(terminalWidth, theme, showBorders, null, 0);
    }

    /**
     * Fábrica con escala y margen izquierdo. El margen se recorta solo cuando
     * no cabe para garantizar siempre
     * {@code leftMargin + boxWidth <= terminalWidth - 1}.
     *
     * @param uiScale    {@code compacta}, {@code media} o {@code amplia}; null
     *                   o desconocido usa el ancho máximo histórico.
     * @param leftMargin columnas libres reservadas a la izquierda del bloque
     *                   (futura portada pixel-art).
     */
    public static BoxRenderer forTerminal(int terminalWidth, ThemePalette theme,
                                          boolean showBorders, String uiScale, int leftMargin) {
        int available = Math.max(MIN_FALLBACK_WIDTH, terminalWidth - 2);
        int width = Math.min(maxWidthForScale(uiScale), available);
        if (width < MIN_WIDTH) {
            width = Math.max(MIN_FALLBACK_WIDTH, available);
        }
        int free = terminalWidth - 1 - width;
        // En ventanas estrechas no hay margen: se colapsa a 0 para no provocar wraps.
        int margin = free < 6 ? 0 : Math.max(0, Math.min(leftMargin, free));
        return new BoxRenderer(theme, width, showBorders, margin);
    }

    /** Tope de ancho de contenido para una escala de interfaz. */
    public static int maxWidthForScale(String uiScale) {
        if (uiScale == null || uiScale.isBlank()) {
            return MAX_WIDTH;
        }
        return switch (ZinnSettings.parseUiScale(uiScale)) {
            case ZinnSettings.SCALE_COMPACT -> COMPACT_WIDTH;
            case ZinnSettings.SCALE_WIDE -> WIDE_WIDTH;
            default -> MEDIUM_WIDTH;
        };
    }

    public boolean showBorders() {
        return showBorders;
    }

    public int boxWidth() {
        return boxWidth;
    }

    /** Columnas libres reservadas a la izquierda del bloque. */
    public int leftMargin() {
        return leftMargin;
    }

    /** Columnas disponibles para contenido dentro de {@code │ … │}. */
    public int contentWidth() {
        return contentWidth;
    }

    public ThemePalette theme() {
        return theme;
    }

    public String topBorder(String title) {
        if (!showBorders) {
            String label = AnsiStyle.fitToWidth(normalizedLabel(title), boxWidth, theme);
            if (label.isEmpty()) {
                return blankLine();
            }
            return flatLine(paint(theme.accent(), label), "");
        }
        String label = AnsiStyle.fitToWidth(normalizedLabel(title), Math.max(0, boxWidth - 4));
        String background = AnsiStyle.lineBackground(theme);
        if (label.isEmpty()) {
            return withLeftMargin(background + paint(theme.border(), "╭" + "─".repeat(boxWidth - 2) + "╮")
                    + AnsiStyle.RESET);
        }
        int labelWidth = AnsiStyle.visibleWidth(label);
        int fill = Math.max(1, boxWidth - 3 - labelWidth);
        return withLeftMargin(background
                + paint(theme.border(), "╭─")
                + paint(theme.accent(), label)
                + paint(theme.border(), "─".repeat(fill) + "╮")
                + AnsiStyle.RESET);
    }

    /**
     * Borde superior con etiqueta a la izquierda y estado a la derecha, como
     * {@code ╭─ ZINN ───── ▶ REPRODUCIENDO ─╮}.
     */
    public String topBorder(String leftTitle, String rightTitle) {
        if (!showBorders) {
            String left = AnsiStyle.fitToWidth(normalizedLabel(leftTitle), boxWidth, theme);
            String right = AnsiStyle.fitToWidth(normalizedLabel(rightTitle), boxWidth, theme);
            return flatLine(paint(theme.accent(), left), paint(theme.highlight(), right));
        }
        String right = AnsiStyle.fitToWidth(normalizedLabel(rightTitle),
                Math.max(0, boxWidth - 14));
        if (right.isEmpty()) {
            return topBorder(leftTitle);
        }
        String left = AnsiStyle.fitToWidth(normalizedLabel(leftTitle),
                Math.max(0, boxWidth - AnsiStyle.visibleWidth(right) - 6));
        int leftWidth = AnsiStyle.visibleWidth(left);
        int rightWidth = AnsiStyle.visibleWidth(right);
        int fill = boxWidth - 4 - leftWidth - rightWidth;
        if (fill < 1) {
            return topBorder(leftTitle);
        }
        return withLeftMargin(AnsiStyle.lineBackground(theme)
                + paint(theme.border(), "╭─")
                + paint(theme.accent(), left)
                + paint(theme.border(), "─".repeat(fill))
                + paint(theme.highlight(), right)
                + paint(theme.border(), "─╮")
                + AnsiStyle.RESET);
    }

    public String sectionDivider(String title) {
        if (!showBorders) {
            String label = AnsiStyle.fitToWidth(normalizedLabel(title), boxWidth, theme);
            if (label.isEmpty()) {
                return blankLine();
            }
            return withLeftMargin(AnsiStyle.lineBackground(theme)
                    + AnsiStyle.center(paint(theme.accent(), label), boxWidth)
                    + AnsiStyle.RESET);
        }
        String label = normalizedLabel(title);
        String background = AnsiStyle.lineBackground(theme);
        int available = Math.max(0, boxWidth - 2);
        if (label.isEmpty()) {
            return withLeftMargin(background + paint(theme.border(), "├" + "─".repeat(available) + "┤")
                    + AnsiStyle.RESET);
        }
        label = AnsiStyle.fitToWidth(label, Math.max(0, available - 4));
        int labelWidth = AnsiStyle.visibleWidth(label);
        int remaining = Math.max(0, available - labelWidth);
        int left = remaining / 2;
        int right = remaining - left;
        return withLeftMargin(background
                + paint(theme.border(), "├" + "─".repeat(left))
                + paint(theme.accent(), label)
                + paint(theme.border(), "─".repeat(right) + "┤")
                + AnsiStyle.RESET);
    }

    public String bottomBorder() {
        if (!showBorders) {
            return blankLine();
        }
        String background = AnsiStyle.lineBackground(theme);
        return withLeftMargin(background + paint(theme.border(), "╰" + "─".repeat(boxWidth - 2) + "╯")
                + AnsiStyle.RESET);
    }

    /** Borde inferior con una pista alineada a la derecha. */
    public String bottomBorder(String rightLabel) {
        if (!showBorders) {
            String label = AnsiStyle.fitToWidth(normalizedLabel(rightLabel), boxWidth, theme);
            if (label.isEmpty()) {
                return blankLine();
            }
            return flatLine("", paint(theme.accent(), label));
        }
        String label = AnsiStyle.fitToWidth(normalizedLabel(rightLabel), Math.max(0, boxWidth - 6));
        if (label.isEmpty()) {
            return bottomBorder();
        }
        int labelWidth = AnsiStyle.visibleWidth(label);
        int fill = Math.max(0, boxWidth - 2 - labelWidth);
        return withLeftMargin(AnsiStyle.lineBackground(theme)
                + paint(theme.border(), "╰" + "─".repeat(fill))
                + paint(theme.accent(), label)
                + paint(theme.border(), "╯")
                + AnsiStyle.RESET);
    }

    public String row(String content) {
        String background = AnsiStyle.lineBackground(theme);
        String fitted = AnsiStyle.fitToWidth(content == null ? "" : content, contentWidth, theme);
        int used = AnsiStyle.visibleWidth(fitted);
        if (!showBorders) {
            return withLeftMargin(background + "  " + fitted
                    + background + " ".repeat(Math.max(0, contentWidth - used)) + "  "
                    + AnsiStyle.RESET);
        }
        StringBuilder line = new StringBuilder(boxWidth + 48);
        line.append(background)
                .append(paintEdge("│"))
                .append(background).append(' ')
                .append(fitted)
                .append(background).append(" ".repeat(Math.max(0, contentWidth - used))).append(' ')
                .append(paintEdge("│"))
                .append(AnsiStyle.RESET);
        return withLeftMargin(line.toString());
    }

    public String centeredRow(String content) {
        return row(AnsiStyle.center(content, contentWidth));
    }

    /**
     * Alinea {@code left} a la izquierda y {@code right} a la derecha dentro
     * del mismo marco. Si no caben, se recorta primero el texto izquierdo.
     */
    public String splitRow(String left, String right) {
        String background = AnsiStyle.lineBackground(theme);
        String rightSafe = AnsiStyle.ensureClosed(right);
        int rightWidth = AnsiStyle.visibleWidth(rightSafe);
        int leftBudget = Math.max(0, contentWidth - rightWidth - 1);
        String leftSafe = AnsiStyle.fitToWidth(AnsiStyle.ensureClosed(left), leftBudget, theme);
        int leftWidth = AnsiStyle.visibleWidth(leftSafe);
        if (leftWidth + rightWidth + 1 > contentWidth) {
            rightSafe = AnsiStyle.fitToWidth(rightSafe, Math.max(0, contentWidth - leftWidth - 1), theme);
            rightWidth = AnsiStyle.visibleWidth(rightSafe);
        }
        int gap = Math.max(0, contentWidth - leftWidth - rightWidth);
        return row(leftSafe + background + " ".repeat(gap) + rightSafe);
    }

    /**
     * Fila en dos columnas con ancho fijo para la columna izquierda, de modo
     * que la segunda columna quede alineada verticalmente entre varias filas.
     */
    public String twoColumnRow(String left, String right, int leftColumnWidth) {
        String background = AnsiStyle.lineBackground(theme);
        int clampedLeft = Math.max(1, Math.min(leftColumnWidth, Math.max(1, contentWidth - 2)));
        int rightBudget = Math.max(0, contentWidth - clampedLeft - 2);
        String leftSafe = AnsiStyle.fitToWidth(AnsiStyle.ensureClosed(left), clampedLeft, theme);
        int leftUsed = AnsiStyle.visibleWidth(leftSafe);
        int leftPad = Math.max(0, clampedLeft - leftUsed);
        String rightSafe = rightBudget > 0
                ? AnsiStyle.fitToWidth(AnsiStyle.ensureClosed(right), rightBudget, theme)
                : "";
        return row(leftSafe + background + " ".repeat(leftPad + 2) + rightSafe);
    }

    /**
     * Fila interactiva: cursor {@code ▸}, texto en negrita y banda de fondo
     * {@code surface} de extremo a extremo.
     */
    public String selectedRow(String left, String right) {
        String background = AnsiStyle.lineBackground(theme);
        String surface = AnsiStyle.bg(theme, theme.surface());

        String leftPlain = AnsiStyle.stripAnsi(left);
        String rightPlain = AnsiStyle.stripAnsi(right);
        int rightWidth = AnsiStyle.visibleWidth(rightPlain);
        int leftBudget = Math.max(0, contentWidth - 2 - rightWidth - 1);
        String leftSafe = AnsiStyle.fitToWidth(leftPlain, leftBudget);
        int leftWidth = AnsiStyle.visibleWidth(leftSafe);
        if (leftWidth + rightWidth + 3 > contentWidth) {
            rightPlain = AnsiStyle.fitToWidth(rightPlain, Math.max(0, contentWidth - leftWidth - 3));
            rightWidth = AnsiStyle.visibleWidth(rightPlain);
        }
        int gap = Math.max(0, contentWidth - 2 - leftWidth - rightWidth);

        StringBuilder inner = new StringBuilder(contentWidth + 32);
        inner.append(surface).append(AnsiStyle.BOLD)
                .append(AnsiStyle.fg(theme, theme.textPrimary()))
                .append(" ▸ ").append(leftSafe)
                .append(" ".repeat(gap)).append(rightPlain)
                .append(AnsiStyle.RESET).append(surface).append(' ');

        String edge = showBorders ? paintEdge("│") : AnsiStyle.lineBackground(theme) + " ";
        return withLeftMargin(background
                + edge
                + inner
                + AnsiStyle.RESET
                + edge
                + AnsiStyle.RESET);
    }

    /**
     * Bloque modular de "Now Playing": título, artista · álbum, hueco y barra
     * de progreso. Si {@code artworkLines} no está vacío y el marco mide al
     * menos {@link #ARTWORK_MIN_WIDTH} columnas, reserva una columna lateral
     * para la portada sin reescribir el reproductor.
     */
    public List<String> nowPlayingRows(String title,
                                       String artist,
                                       String album,
                                       long positionMs,
                                       long durationMs,
                                       List<String> artworkLines) {
        boolean withArtwork = artworkLines != null && !artworkLines.isEmpty()
                && boxWidth >= ARTWORK_MIN_WIDTH
                && contentWidth > ARTWORK_COLUMNS + 12;
        int metaWidth = withArtwork ? contentWidth - ARTWORK_COLUMNS - 2 : contentWidth;

        List<String> meta = new ArrayList<>();
        meta.add("");
        meta.add(AnsiStyle.trackTitle(theme, title == null || title.isBlank()
                ? "Cargando..." : title));
        String subtitle = buildSubtitle(artist, album);
        if (!subtitle.isEmpty()) {
            meta.add("  " + subtitle);
        }
        meta.add("");
        meta.add(renderProgressBar(positionMs, durationMs, metaWidth, theme));

        List<String> rows = new ArrayList<>();
        int total = withArtwork ? Math.max(meta.size(), artworkLines.size()) : meta.size();
        for (int index = 0; index < total; index++) {
            String right = index < meta.size() ? meta.get(index) : "";
            if (withArtwork) {
                String left = index < artworkLines.size() ? artworkLines.get(index) : "";
                String artwork = AnsiStyle.padRight(
                        AnsiStyle.fitToWidth(left, ARTWORK_COLUMNS), ARTWORK_COLUMNS);
                rows.add(row(artwork + "  " + AnsiStyle.fitToWidth(right, metaWidth)));
            } else {
                rows.add(row(right));
            }
        }
        return rows;
    }

    /** Compone {@code Artista — Álbum} omitiendo limpiamente los vacíos. */
    public String buildSubtitle(String artist, String album) {
        boolean hasArtist = artist != null && !artist.isBlank();
        boolean hasAlbum = album != null && !album.isBlank();
        if (hasArtist && hasAlbum) {
            return AnsiStyle.artist(theme, artist) + AnsiStyle.artist(theme, " — ")
                    + AnsiStyle.album(theme, album);
        }
        if (hasArtist) {
            return AnsiStyle.artist(theme, artist);
        }
        if (hasAlbum) {
            return AnsiStyle.album(theme, album);
        }
        return "";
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
                            + paint(active, active.accent(), right),
                    innerWidth);
        }

        int trackWidth = innerWidth - timeColumns;
        double percent = duration > 0 ? (double) position / (double) duration : 0.0;
        percent = Math.max(0.0, Math.min(1.0, percent));
        int head = (int) Math.round(percent * (trackWidth - 1));
        head = Math.max(0, Math.min(trackWidth - 1, head));
        int filled = head;
        int empty = Math.max(0, trackWidth - head - 1);

        String barColor = active.accentLight();
        String bar = paint(active, barColor, "━".repeat(filled))
                + paint(active, active.progressHead(), "●")
                + paint(active, active.progressEmpty(), "─".repeat(empty));

        return paint(active, barColor, left) + " " + bar + " "
                + paint(active, barColor, right);
    }

    /**
     * Hora corta: {@code m:ss} o {@code h:mm:ss}. Los minutos sin cero a la
     * izquierda y los segundos siempre a dos dígitos; con horas, minutos y
     * segundos también a dos dígitos.
     */
    public static String formatTime(long milliseconds) {
        long totalSeconds = Math.max(0L, milliseconds) / 1000;
        long hours = totalSeconds / 3600;
        long minutes = (totalSeconds % 3600) / 60;
        long seconds = totalSeconds % 60;
        if (hours > 0) {
            return String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format(Locale.ROOT, "%d:%02d", minutes, seconds);
    }

    /** Línea en blanco del ancho exacto del marco (modo sin bordes). */
    private String blankLine() {
        return withLeftMargin(AnsiStyle.lineBackground(theme) + " ".repeat(boxWidth) + AnsiStyle.RESET);
    }

    /**
     * Línea sin marco con un texto a la izquierda y otro a la derecha,
     * rellenando con espacios hasta {@code boxWidth}.
     */
    private String flatLine(String left, String right) {
        String background = AnsiStyle.lineBackground(theme);
        String leftSafe = AnsiStyle.fitToWidth(left == null ? "" : left, boxWidth, theme);
        int leftWidth = AnsiStyle.visibleWidth(leftSafe);
        String rightSafe = AnsiStyle.fitToWidth(right == null ? "" : right,
                Math.max(0, boxWidth - leftWidth), theme);
        int rightWidth = AnsiStyle.visibleWidth(rightSafe);
        int gap = Math.max(0, boxWidth - leftWidth - rightWidth);
        return withLeftMargin(background + leftSafe + background + " ".repeat(gap) + rightSafe
                + AnsiStyle.RESET);
    }

    /** Prefija el margen izquierdo con el fondo del tema en cada línea. */
    private String withLeftMargin(String line) {
        if (leftMargin <= 0 || line == null || line.isEmpty()) {
            return line == null ? "" : line;
        }
        return AnsiStyle.lineBackground(theme) + " ".repeat(leftMargin) + line;
    }

    private String normalizedLabel(String title) {
        if (title == null) {
            return "";
        }
        // strip() quita solo espacios en blanco Unicode y conserva ESC (\033),
        // a diferencia de trim() que elimina caracteres <= 0x20 y rompe ANSI.
        String stripped = title.strip();
        return stripped.isEmpty() ? "" : " " + stripped + " ";
    }

    private String paintEdge(String text) {
        return AnsiStyle.fg(theme, theme.border()) + text
                + AnsiStyle.resetToBackground(theme);
    }

    private String paint(String color, String text) {
        return paint(theme, color, text);
    }

    private static String paint(ThemePalette palette, String color, String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        return AnsiStyle.fg(palette, color) + text + AnsiStyle.resetToBackground(palette);
    }
}
