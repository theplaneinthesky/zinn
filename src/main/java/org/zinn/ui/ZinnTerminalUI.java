package org.zinn.ui;

import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import org.jline.reader.EndOfFileException;
import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import org.jline.reader.UserInterruptException;
import org.jline.reader.impl.DefaultParser;
import org.jline.terminal.Attributes;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;
import org.jline.utils.NonBlockingReader;
import org.zinn.core.LocalAudioEntry;
import org.zinn.core.LyricSynchronizer.LyricStatus;
import org.zinn.core.MusicPlayerManager;
import org.zinn.core.MusicPlayerManager.OauthFlowResult;
import org.zinn.core.SearchSource;
import org.zinn.core.ZinnSettings;
import org.zinn.model.ArtworkSnapshot;
import org.zinn.model.LyricWindow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * TUI de Zinn. La navegación de menús, resultados y ajustes se hace en modo raw
 * con las flechas {@code ↑/↓/←/→}; la entrada de texto libre sigue delegando en
 * JLine para no perder edición, historial ni acentos.
 */
public class ZinnTerminalUI {

    private static final Logger log = LoggerFactory.getLogger(ZinnTerminalUI.class);
    private static final int ESC = 27;
    private static final int CTRL_C = 3;
    private static final int CTRL_D = 4;

    /** Marcadores internos de {@link #readEvent}. */
    private static final int KEY_EOF = -1;
    private static final int KEY_TIMEOUT = -2;
    private static final int KEY_IGNORED = -3;
    private static final int KEY_UP = -10;
    private static final int KEY_DOWN = -11;
    private static final int KEY_LEFT = -12;
    private static final int KEY_RIGHT = -13;

    private static final int ESCAPE_SEQUENCE_TIMEOUT_MS = 100;
    private static final int KEY_POLL_MS = 300;
    private static final int KEY_POLL_FAST_MS = 100;
    private static final long HELP_VISIBLE_MS = 4_500L;
    private static final long PLAYER_CONTROLS_VISIBLE_MS = 4_500L;
    private static final int LOCAL_PAGE_SIZE = 15;
    private static final int LOCAL_MIN_PAGE_SIZE = 3;
    private static final int LOCAL_CHROME_ROWS = 11;
    private static final int MAX_QUICK_SELECT_DIGITS = 4;
    private static final int DEFAULT_TERMINAL_WIDTH = 80;
    private static final int DEFAULT_TERMINAL_HEIGHT = 24;

    private static final String ENTER_ALTERNATE_SCREEN = "\033[?1049h\033[H\033[2J";
    private static final String LEAVE_ALTERNATE_SCREEN = "\033[H\033[?25h\033[?1049l";
    private static final String OSC_RESET_BACKGROUND = "\033]111\007";
    private static final String CLEAR_SCREEN = "\033[2J";
    private static final String HOME = "\033[H";
    private static final String ERASE_TO_END = "\033[J";
    private static final String ERASE_LINE = "\033[K";
    private static final String LINE_BREAK = "\r\n";
    private static final String HIDE_CURSOR = "\033[?25l";
    private static final String SHOW_CURSOR = "\033[?25h";

    private static final String[] LOGO = {
            "███████╗██╗███╗   ██╗███╗   ██╗",
            "╚══███╔╝██║████╗  ██║████╗  ██║",
            "  ███╔╝ ██║██╔██╗ ██║██╔██╗ ██║",
            " ███╔╝  ██║██║╚██╗██║██║╚██╗██║",
            "███████╗██║██║ ╚████║██║ ╚████║",
            "╚══════╝╚═╝╚═╝  ╚═══╝╚═╝  ╚═══╝"
    };

    private Terminal terminal;
    private LineReader lineReader;
    private volatile boolean running = true;
    private boolean farewell;
    private final MusicPlayerManager playerManager;
    private final StringBuilder frameBuffer = new StringBuilder();
    private boolean frameActive;
    private volatile boolean inAlternateScreen;
    private volatile Attributes rawModeSnapshot;
    private volatile boolean terminalResized;
    private boolean mainMenuHelpShown;
    private ThemePalette theme;
    private final PixelArtRenderer pixelArtRenderer = new PixelArtRenderer();
    private final SixelImageRenderer sixelRenderer = new SixelImageRenderer();
    private final CoverPaletteExtractor coverPaletteExtractor = new CoverPaletteExtractor();
    private String dynamicThemeKey;
    private List<String> activeAmbientGradient;
    private int frameRowIndex;
    private String pendingSixelOverlay;

    public ZinnTerminalUI(MusicPlayerManager playerManager) {
        this.playerManager = playerManager;
        this.theme = resolveTheme();
        Terminal built = null;
        try {
            built = TerminalBuilder.builder()
                    .system(true)
                    .encoding(StandardCharsets.UTF_8)
                    .build();
        } catch (IOException e) {
            System.err.println("Error al inicializar JLine: " + e.getMessage());
        }
        this.terminal = built;
        this.lineReader = buildLineReader(built);
    }

    /**
     * Constructor pensado para pruebas automatizadas con una terminal simulada
     * (por ejemplo, una {@code DumbTerminal}).
     */
    ZinnTerminalUI(MusicPlayerManager playerManager, Terminal terminal) {
        this.playerManager = playerManager;
        this.terminal = terminal;
        this.lineReader = buildLineReader(terminal);
        this.theme = resolveTheme();
    }

    private ThemePalette resolveTheme() {
        String themeId = playerManager != null ? playerManager.getThemeId() : null;
        return ThemePalette.byId(themeId);
    }

    private void reloadTheme() {
        this.dynamicThemeKey = null;
        this.theme = resolveTheme();
        applyTerminalBackground();
    }

    private static LineReader buildLineReader(Terminal terminal) {
        if (terminal == null) {
            return null;
        }
        DefaultParser parser = new DefaultParser();
        // En Windows las rutas usan '\'; desactivar escapes evita que JLine los elimine.
        parser.setEscapeChars(new char[0]);
        parser.setQuoteChars(new char[0]);
        return LineReaderBuilder.builder()
                .terminal(terminal)
                .parser(parser)
                .build();
    }

    public void start() {
        if (lineReader == null) {
            System.err.println("No se pudo inicializar la terminal interactiva.");
            return;
        }

        Thread shutdownHook = new Thread(this::restoreTerminalState, "zinn-terminal-restore");
        Runtime.getRuntime().addShutdownHook(shutdownHook);
        Terminal.SignalHandler previousIntHandler = installInterruptHandler();
        Terminal.SignalHandler previousWinchHandler = installResizeHandler();
        farewell = false;

        try {
            enterAlternateScreen();

            while (running) {
                MenuAction action = runMainMenu();
                if (!running || action == null) {
                    break;
                }
                if (action.kind() == MenuKind.EXIT) {
                    requestShutdown();
                    farewell = true;
                    break;
                }
                if (action.kind() == MenuKind.SETTINGS) {
                    showSettings();
                    continue;
                }
                if (action.kind() == MenuKind.LOCAL) {
                    performLocalSearchAndPlay("*");
                    continue;
                }

                String query = runSearchPrompt(action.initialText());
                if (!running) {
                    break;
                }
                routeQuery(query);
            }
        } finally {
            restoreInterruptHandler(previousIntHandler);
            restoreResizeHandler(previousWinchHandler);
            try {
                Runtime.getRuntime().removeShutdownHook(shutdownHook);
            } catch (IllegalStateException ignored) {
                // La JVM ya está cerrando: el hook se encarga de restaurar la terminal.
            }
            exitAlternateScreen();
            if (farewell) {
                printLine("¡Gracias por usar Zinn Terminal Player!");
            }
            closeTerminalSafely();
        }
    }

    // ---------------------------------------------------------------------
    // Menú principal interactivo
    // ---------------------------------------------------------------------

    private MenuAction runMainMenu() {
        Attributes previous = beginRawInput();
        NonBlockingReader reader = terminal.reader();
        boolean helpVisible = !mainMenuHelpShown;
        mainMenuHelpShown = true;
        long helpUntil = System.currentTimeMillis() + HELP_VISIBLE_MS;
        boolean needsRender = true;
        int lastWidth = terminalWidth();

        try {
            while (running) {
                if (helpVisible && System.currentTimeMillis() >= helpUntil) {
                    helpVisible = false;
                    needsRender = true;
                }
                if (terminalResized) {
                    terminalResized = false;
                    needsRender = true;
                }
                // Red de seguridad para terminales que no entregan WINCH.
                int currentWidth = terminalWidth();
                if (currentWidth != lastWidth) {
                    lastWidth = currentWidth;
                    needsRender = true;
                }
                if (needsRender) {
                    beginFrame(true);
                    printMainMenu(helpVisible);
                    endFrame();
                    needsRender = false;
                }

                int key = readEvent(reader, helpVisible ? KEY_POLL_FAST_MS : KEY_POLL_MS);
                if (key == KEY_TIMEOUT || key == KEY_IGNORED) {
                    continue;
                }
                if (key == KEY_EOF) {
                    requestShutdown();
                    return new MenuAction(MenuKind.EXIT, "");
                }

                switch (key) {
                    case 'b', 'B', '/', '\r', '\n':
                        return new MenuAction(MenuKind.SEARCH, "");
                    case 'l', 'L':
                        return new MenuAction(MenuKind.LOCAL, "");
                    case 'a', 'A':
                        return new MenuAction(MenuKind.SETTINGS, "");
                    case '?', 'h', 'H':
                        helpVisible = !helpVisible;
                        if (helpVisible) {
                            helpUntil = Long.MAX_VALUE;
                        }
                        needsRender = true;
                        continue;
                    case 'q', 'Q', ESC, CTRL_C, CTRL_D:
                        requestShutdown();
                        return new MenuAction(MenuKind.EXIT, "");
                    default:
                        if (key >= 32 && key != 127 && !Character.isISOControl(key)) {
                            return new MenuAction(MenuKind.SEARCH, Character.toString(key));
                        }
                        continue;
                }
            }
        } catch (IOException e) {
            log.error("Error de lectura en el menú principal", e);
        } finally {
            endRawInput(previous);
        }
        return new MenuAction(MenuKind.EXIT, "");
    }

    private void printMainMenu(boolean helpVisible) {
        printMainMenu(helpVisible, null);
    }

    private void printMainMenu(boolean helpVisible, String searchText) {
        boolean searching = searchText != null;
        BoxRenderer box = currentBox();
        int colWidth = Math.max(24, box.contentWidth() / 2);
        printLine(box.topBorder("ZINN"));
        printLine(box.row(""));
        if (terminalWidth() >= 60) {
            for (String line : LOGO) {
                printLine(box.centeredRow(AnsiStyle.brand(theme, line)));
            }
        } else {
            printLine(box.centeredRow(""));
            printLine(box.centeredRow(AnsiStyle.brand(theme, "Z I N N")));
            printLine(box.centeredRow(""));
        }
        printLine(box.row(""));
        if (searching) {
            printLine(box.sectionDivider("BUSCAR"));
            String prefix = "▸ " + searchLabel() + ": ";
            int textBudget = Math.max(1,
                    box.contentWidth() - AnsiStyle.visibleWidth(prefix) - 2);
            String visibleText = AnsiStyle.fitToWidth(searchText, textBudget, theme);
            printLine(box.row(AnsiStyle.keyHint(theme, prefix)
                    + highlight(visibleText)
                    + AnsiStyle.keyHint(theme, "_")));
            printLine(box.row(muted("Escribe el texto y pulsa Enter · ESC cancela · Backspace borra.")));
            printLine(box.bottomBorder("[Enter] buscar · [ESC] cancelar"));
        } else {
            printLine(box.row(""));
            if (helpVisible) {
                printLine(box.sectionDivider(sectionLabel("CONTROLES")));
                printLine(box.row(muted("Atajos: [B], [/] o [Enter] buscar · [L] local · [A] ajustes · [Q] salir")));
                printLine(box.row(muted("También acepta palabras: local, local <texto>, ajustes y exit.")));
                printLine(box.row(""));
            }
            String helpAction = AnsiStyle.keyHint(theme, "[?]")
                    + muted(helpVisible ? " Ocultar" : " Ayuda");
            String allCommands = AnsiStyle.keyHint(theme, "[B]/[Enter]") + muted(" Buscar  ·  ")
                    + AnsiStyle.keyHint(theme, "[L]") + muted(" Local  ·  ")
                    + AnsiStyle.keyHint(theme, "[A]") + muted(" Ajustes  ·  ")
                    + AnsiStyle.keyHint(theme, "[Q]") + muted(" Salir  ·  ")
                    + helpAction;
            if (AnsiStyle.visibleWidth(allCommands) <= box.contentWidth()) {
                printLine(box.centeredRow(allCommands));
            } else {
                printLine(box.twoColumnRow(
                        AnsiStyle.keyHint(theme, "[B]/[Enter]") + muted(" Buscar"),
                        AnsiStyle.keyHint(theme, "[L]") + muted(" Local"),
                        colWidth));
                printLine(box.row(
                        AnsiStyle.keyHint(theme, "[A]") + muted(" Ajustes  ·  ")
                                + AnsiStyle.keyHint(theme, "[Q]") + muted(" Salir  ·  ")
                                + helpAction));
            }
            printLine(box.bottomBorder());
        }
    }

    private String searchLabel() {
        return currentSourceOrDefault() == SearchSource.LOCAL
                ? "Buscar en música local"
                : "Buscar canción";
    }

    private SearchSource currentSourceOrDefault() {
        return playerManager != null
                ? playerManager.getDefaultSearchSource()
                : SearchSource.YOUTUBE_MUSIC;
    }

    /**
     * Buscador integrado en un único frame: dibuja el menú y la línea de texto
     * en el mismo {@code beginFrame}/{@code endFrame}, de modo que un
     * redimensionado repinta todo sin recortes ni prompts duplicados.
     */
    private String runSearchPrompt(String initial) {
        Attributes previous = beginRawInput();
        NonBlockingReader reader = terminal.reader();
        StringBuilder text = new StringBuilder(initial == null ? "" : initial);
        boolean needsRender = true;
        int lastWidth = terminalWidth();
        int lastHeight = terminalHeight();

        try {
            while (running) {
                if (terminalResized) {
                    terminalResized = false;
                    needsRender = true;
                }
                int currentWidth = terminalWidth();
                int currentHeight = terminalHeight();
                if (currentWidth != lastWidth || currentHeight != lastHeight) {
                    lastWidth = currentWidth;
                    lastHeight = currentHeight;
                    needsRender = true;
                }
                if (needsRender) {
                    beginFrame(true);
                    printMainMenu(false, text.toString());
                    endFrame();
                    needsRender = false;
                }

                int key = readEvent(reader, KEY_POLL_FAST_MS);
                if (key == KEY_TIMEOUT) {
                    continue;
                }
                if (key == KEY_EOF) {
                    requestShutdown();
                    return null;
                }
                if (key == KEY_IGNORED) {
                    continue;
                }
                if (key == ESC) {
                    return null;
                }
                if (key == CTRL_C || key == CTRL_D) {
                    requestShutdown();
                    return null;
                }
                if (key == '\r' || key == '\n') {
                    return text.toString();
                }
                if (key == 8 || key == 127) {
                    deleteLastCodePoint(text);
                    needsRender = true;
                    continue;
                }
                if (key == KEY_UP || key == KEY_DOWN || key == KEY_LEFT || key == KEY_RIGHT) {
                    continue;
                }
                if (key >= 32 && !Character.isISOControl(key)) {
                    if (Character.isHighSurrogate((char) key)) {
                        int low = reader.read(ESCAPE_SEQUENCE_TIMEOUT_MS);
                        if (low >= 0 && Character.isLowSurrogate((char) low)) {
                            text.append((char) key).append((char) low);
                        } else {
                            text.append((char) key);
                            if (low >= 0) {
                                text.appendCodePoint(low);
                            }
                        }
                    } else {
                        text.appendCodePoint(key);
                    }
                    needsRender = true;
                }
            }
        } catch (IOException e) {
            log.error("Error de lectura en el buscador", e);
        } finally {
            endRawInput(previous);
        }
        return null;
    }

    private static void deleteLastCodePoint(StringBuilder text) {
        if (text.length() == 0) {
            return;
        }
        int last = text.length() - 1;
        if (Character.isLowSurrogate(text.charAt(last))
                && last > 0
                && Character.isHighSurrogate(text.charAt(last - 1))) {
            text.delete(last - 1, text.length());
        } else {
            text.deleteCharAt(last);
        }
    }

    private void routeQuery(String query) {
        if (query == null) {
            return;
        }
        String trimmed = query.trim();
        if (trimmed.isEmpty()) {
            if (playerManager.getDefaultSearchSource() == SearchSource.LOCAL) {
                performLocalSearchAndPlay("*");
            }
            return;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        switch (lower) {
            case "exit" -> {
                farewell = true;
                requestShutdown();
                return;
            }
            case "ajustes", "settings" -> {
                showSettings();
                return;
            }
            case "local" -> {
                performLocalSearchAndPlay("*");
                return;
            }
            default -> {
                // continúa abajo
            }
        }
        if (lower.startsWith("local:") || lower.startsWith("local ")) {
            String localQuery = trimmed.substring(6).trim();
            performLocalSearchAndPlay(localQuery.isEmpty() ? "*" : localQuery);
            return;
        }
        performSearchAndPlay(trimmed, playerManager.getDefaultSearchSource());
    }

    // ---------------------------------------------------------------------
    // Ajustes
    // ---------------------------------------------------------------------

    private void showSettings() {
        reloadTheme();
        while (running) {
            int selected = runMenuSelector(
                    "AJUSTES",
                    muted("yt-dlp: " + ytDlpStatusLabel()),
                    List.of(
                            new MenuOption("Fuente predeterminada", sourceLabel(
                                    playerManager.getDefaultSearchSource())),
                            new MenuOption("Iniciar sesión en YouTube (OAuth2)", oauthStatusLabel()),
                            new MenuOption("Carpeta local de música", localDirLabel()),
                            new MenuOption("Tema visual", theme.displayName()),
                            new MenuOption("Portada del álbum",
                                    artworkEnabled() ? "Activada" : "Desactivada"),
                            new MenuOption("Color dinámico por álbum",
                                    dynamicThemeEnabled() ? "Activado" : "Desactivado"),
                            new MenuOption("Fondo difuminado",
                                    ambientBlurEnabled() ? "Activado" : "Desactivado"),
                            new MenuOption("Bordes del marco",
                                    bordersEnabled() ? "Activados" : "Desactivados"),
                            new MenuOption("Etiquetas de sección",
                                    sectionLabelsEnabled() ? "Activadas" : "Desactivadas"),
                            new MenuOption("Tamaño de interfaz", uiScaleLabel()),
                            new MenuOption("Volver al menú", "")),
                    "[↑/↓] mover · [Enter] elegir · [ESC] volver");

            if (!running || selected < 0 || selected == 10) {
                return;
            }

            switch (selected) {
                case 0 -> {
                    changeSearchSource();
                    return;
                }
                case 1 -> {
                    showOauthLogin();
                    return;
                }
                case 2 -> {
                    changeLocalMusicDir();
                    return;
                }
                case 3 -> {
                    changeTheme();
                    return;
                }
                case 4 -> {
                    playerManager.setArtworkEnabled(!playerManager.isArtworkEnabled());
                    // Con la portada desactivada, el color dinámico deja de tener imagen.
                    if (!playerManager.isArtworkEnabled() && dynamicThemeKey != null) {
                        reloadTheme();
                    }
                }
                case 5 -> {
                    playerManager.setDynamicThemeEnabled(!playerManager.isDynamicThemeEnabled());
                    if (!playerManager.isDynamicThemeEnabled() && dynamicThemeKey != null) {
                        reloadTheme();
                    }
                }
                case 6 -> playerManager.setAmbientBlurEnabled(!playerManager.isAmbientBlurEnabled());
                case 7 -> playerManager.setBordersEnabled(!playerManager.isBordersEnabled());
                case 8 -> playerManager.setSectionLabelsEnabled(!playerManager.isSectionLabelsEnabled());
                case 9 -> {
                    changeUiScale();
                    return;
                }
                default -> {
                    return;
                }
            }
            // Al alternar una opción se vuelve a dibujar Ajustes de inmediato.
        }
    }

    private void changeTheme() {
        List<ThemePalette> themes = ThemePalette.availableThemes();
        List<MenuOption> options = new ArrayList<>();
        for (ThemePalette candidate : themes) {
            options.add(new MenuOption(candidate.displayName(), candidate.id()));
        }
        options.add(new MenuOption("Cancelar", ""));

        int selected = runMenuSelector("TEMA VISUAL",
                muted("Tema activo: ") + highlight(theme.displayName()),
                options,
                "[↑/↓] mover · [Enter] aplicar · [ESC] cancelar");

        if (!running || selected < 0 || selected >= themes.size()) {
            return;
        }

        ThemePalette chosen = themes.get(selected);
        playerManager.setThemeId(chosen.id());
        reloadTheme();
        printLine(success("✓") + " Tema visual: " + chosen.displayName() + ".");
        printLine(muted("  El cambio ya se aplica y queda guardado en zinn-settings.properties."));
        pause(1500);
    }

    private void changeUiScale() {
        List<String> scales = List.of(
                ZinnSettings.SCALE_COMPACT, ZinnSettings.SCALE_MEDIUM, ZinnSettings.SCALE_WIDE);
        List<MenuOption> options = new ArrayList<>();
        for (String scale : scales) {
            options.add(new MenuOption(scaleDisplayName(scale), scale));
        }
        options.add(new MenuOption("Cancelar", ""));

        int selected = runMenuSelector("TAMAÑO DE INTERFAZ",
                muted("Escala activa: ") + highlight(uiScaleLabel()),
                options,
                "[↑/↓] mover · [Enter] aplicar · [ESC] cancelar");

        if (!running || selected < 0 || selected >= scales.size()) {
            return;
        }

        String chosen = scales.get(selected);
        playerManager.setUiScale(chosen);
        printLine(success("✓") + " Tamaño de interfaz: " + scaleDisplayName(chosen) + ".");
        printLine(muted("  El cambio ya se aplica y queda guardado en zinn-settings.properties."));
        pause(1500);
    }

    private static String scaleDisplayName(String scale) {
        return switch (ZinnSettings.parseUiScale(scale)) {
            case ZinnSettings.SCALE_COMPACT -> "Compacta";
            case ZinnSettings.SCALE_WIDE -> "Amplia";
            default -> "Media";
        };
    }

    private String uiScaleLabel() {
        return playerManager == null
                ? scaleDisplayName(ZinnSettings.SCALE_MEDIUM)
                : scaleDisplayName(playerManager.getUiScale());
    }

    private boolean sectionLabelsEnabled() {
        return playerManager == null || playerManager.isSectionLabelsEnabled();
    }

    /** Etiqueta de sección vacía cuando el usuario las desactiva en Ajustes. */
    private String sectionLabel(String label) {
        return sectionLabelsEnabled() ? label : "";
    }

    private void changeSearchSource() {
        List<MenuOption> options = List.of(
                new MenuOption("YouTube Music", "recomendado"),
                new MenuOption("YouTube", "videos"),
                new MenuOption("YouTube (yt-dlp)",
                        playerManager.isYtDlpAvailable() ? "disponible" : "no disponible"),
                new MenuOption("Música local",
                        playerManager.isLocalMusicConfigured() ? "carpeta configurada" : "sin carpeta"),
                new MenuOption("SoundCloud", "experimental"),
                new MenuOption("Cancelar", ""));

        int selected = runMenuSelector("FUENTE DE BÚSQUEDA",
                muted("La elección se guarda en zinn-settings.properties."),
                options,
                "[↑/↓] mover · [Enter] aplicar · [ESC] cancelar");

        if (!running || selected < 0 || selected >= 5) {
            return;
        }

        SearchSource chosen = switch (selected) {
            case 0 -> SearchSource.YOUTUBE_MUSIC;
            case 1 -> SearchSource.YOUTUBE;
            case 2 -> SearchSource.YOUTUBE_YTDLP;
            case 3 -> SearchSource.LOCAL;
            default -> SearchSource.SOUNDCLOUD;
        };

        if (chosen == SearchSource.YOUTUBE_YTDLP && !playerManager.isYtDlpAvailable()) {
            printLine(warning("!") + " yt-dlp no está disponible en este equipo.");
            printLine("  Instálalo o define ZINN_YTDLP_PATH. La fuente se guardará igualmente.");
        }
        if (chosen == SearchSource.LOCAL && !playerManager.isLocalMusicConfigured()) {
            printLine(warning("!") + " Aún no hay una carpeta local válida. Configúrala en Ajustes.");
        }
        if (chosen == SearchSource.SOUNDCLOUD) {
            printLine(warning("!") + " SoundCloud es experimental con Lavaplayer 2.2.7:");
            printLine("  sus flujos HLS fMP4/AAC no están soportados y la búsqueda puede fallar.");
        }

        playerManager.setDefaultSearchSource(chosen);
        printLine(success("✓") + " Fuente de búsqueda predeterminada: " + sourceLabel(chosen));
        pause(1800);
    }

    private String ytDlpStatusLabel() {
        if (!playerManager.isYtDlpAvailable()) {
            return "no disponible";
        }
        String version = playerManager.getYtDlpVersion();
        String executable = playerManager.getYtDlpExecutable();
        return "disponible" + (version.isBlank() ? "" : " (versión " + version + ")")
                + " · " + executable;
    }

    private String localDirLabel() {
        Path directory = playerManager.getLocalMusicDir();
        if (directory == null) {
            return "sin configurar";
        }
        return playerManager.isLocalMusicConfigured()
                ? directory.toString()
                : directory + " (no existe)";
    }

    private void changeLocalMusicDir() {
        beginFrame(true);
        printHeader();
        BoxRenderer box = currentBox();
        printLine(box.topBorder("CARPETA LOCAL"));
        printLine(box.row(accent("Carpeta actual: ") + highlight(localDirLabel())));
        printLine(box.row(muted("Escribe una ruta, '-' para quitarla o Enter para cancelar.")));
        printLine(box.bottomBorder());
        printLine("");
        endFrame();

        String input = readPrompt(accent("▸ Ruta de la carpeta de música (Enter cancelar, '-' quitarla): "));
        if (!running) {
            return;
        }
        if (input == null || input.isEmpty()) {
            printLine(arrow("Sin cambios."));
            pause(800);
            return;
        }
        // Al arrastrar y soltar en la terminal la ruta puede llegar entre comillas.
        input = input.replaceAll("^\"|\"$", "").trim();
        if (input.isEmpty()) {
            printLine(arrow("Sin cambios."));
            pause(800);
            return;
        }

        if ("-".equals(input)) {
            playerManager.setLocalMusicDir(null);
            printLine(success("✓") + " Carpeta local eliminada de los ajustes.");
            pause(1500);
            return;
        }

        Path directory;
        try {
            directory = Path.of(input);
        } catch (InvalidPathException e) {
            printLine(warning("!") + " La ruta introducida no es válida.");
            pause(2000);
            return;
        }

        if (!playerManager.setLocalMusicDir(directory)) {
            printLine(warning("!") + " La ruta no existe o no es una carpeta.");
            pause(2500);
            return;
        }

        printLine(success("✓") + " Carpeta local configurada: " + playerManager.getLocalMusicDir());
        pause(1800);
    }

    private String oauthStatusLabel() {
        if (playerManager.isOauthConfigured()) {
            return "sesión configurada";
        }
        if (playerManager.isOauthTokenPresent()) {
            return "token presente, pero no válido";
        }
        return "sin configurar";
    }

    private void showOauthLogin() {
        beginFrame(true);
        printHeader();
        BoxRenderer box = currentBox();
        printLine(box.topBorder("INICIO DE SESIÓN · YOUTUBE (OAUTH2)"));
        printLine(box.row(accent("Estado actual: ") + highlight(oauthStatusLabel())));
        printLine(box.bottomBorder());
        printLine("");
        endFrame();

        if (playerManager.isOauthConfigured()) {
            printLine(success("✓") + " Ya hay una sesión de YouTube configurada mediante la variable de entorno.");
            pause(2000);
            return;
        }

        OauthFlowResult result = playerManager.startOauthDeviceFlow();
        if (result == OauthFlowResult.ALREADY_CONFIGURED) {
            printLine(success("✓") + " Ya hay una sesión de YouTube configurada.");
            pause(2000);
            return;
        }
        if (result == OauthFlowResult.UNAVAILABLE) {
            printLine(warning("×") + " La versión instalada de la librería de YouTube no admite OAuth2.");
            pause(3000);
            return;
        }
        if (result == OauthFlowResult.FAILED) {
            printLine(warning("×") + " No se pudo iniciar el inicio de sesión con YouTube. Revisa zinn.log.");
            pause(3000);
            return;
        }

        printLine(success("✓") + " Se ha iniciado el inicio de sesión por dispositivo de YouTube.");
        printLine("");
        printLine("Sigue estos pasos:");
        printLine("  1) Revisa zinn.log para ver la URL y el código de activación.");
        printLine("  2) Abre la URL en el navegador e introduce el código con una cuenta secundaria.");
        printLine("  3) Copia el refreshToken que aparece en zinn.log y guárdalo en la variable");
        printLine("     de entorno " + MusicPlayerManager.OAUTH_REFRESH_TOKEN_ENV + ".");
        printLine("     (También se admite " + MusicPlayerManager.LEGACY_OAUTH_REFRESH_TOKEN_ENV + ".)");
        printLine("  4) Reinicia Zinn para usar la sesión configurada.");
        printLine("");
        printLine(warning("!") + " No escribas el token en el código ni lo subas a GitHub.");
        pause(8000);
    }

    // ---------------------------------------------------------------------
    // Búsqueda remota con navegación por flechas
    // ---------------------------------------------------------------------

    private void performSearchAndPlay(String query, SearchSource source) {
        if (source == SearchSource.LOCAL) {
            performLocalSearchAndPlay(query);
            return;
        }

        beginFrame(true);
        printHeader();
        BoxRenderer searchingBox = currentBox();
        printLine(searchingBox.topBorder("BUSCANDO"));
        printLine(searchingBox.row(accent("Fuente: ") + highlight(sourceLabel(source))));
        printLine(searchingBox.row(accent("Consulta: ") + highlight("\"" + query + "\"")));
        printLine(searchingBox.row(muted("Consultando resultados...")));
        printLine(searchingBox.bottomBorder());
        printLine("");
        endFrame();

        List<AudioTrack> results;
        try {
            results = playerManager.searchTracks(query, source);
        } catch (RuntimeException e) {
            log.error("Error al buscar en {}", sourceLabel(source), e);
            results = List.of();
        }

        // Ctrl+C puede llegar como señal mientras la búsqueda está en curso.
        if (!running) {
            return;
        }

        if (results.isEmpty()) {
            String searchError = playerManager.getLastSearchError();
            beginFrame(true);
            printHeader();
            BoxRenderer errorBox = currentBox();
            printLine(errorBox.topBorder("RESULTADOS · " + sourceLabel(source)));
            printLine(errorBox.row(accent("Consulta: ") + highlight("\"" + query + "\"")));
            printLine(errorBox.row(warning("×") + " " + (searchError != null && !searchError.isBlank()
                    ? searchError
                    : "No se encontraron resultados o hubo un error al cargar.")));
            printLine(errorBox.bottomBorder());
            printLine("");
            endFrame();
            handleSearchFailure(query, source);
            return;
        }

        String notice = playerManager.getLastSearchNotice();
        int selectedIndex = promptTrackSelection(results, query, source, notice);
        if (selectedIndex < 0) {
            if (!running) {
                return;
            }
            printLine(arrow("Búsqueda cancelada."));
            pause(800);
            return;
        }

        AudioTrack selectedTrack = results.get(selectedIndex);
        printLine(arrow("Cargando: " + selectedTrack.getInfo().title + "..."));
        playerManager.playTrack(selectedTrack);
        startPlayerUI();

        if (!running) {
            return;
        }
        if (playerManager.getLastPlaybackError() == null) {
            pause(400);
            return;
        }
        handlePlaybackFailure(selectedTrack, source);
    }

    private int promptTrackSelection(List<AudioTrack> results, String query, SearchSource source,
                                     String notice) {
        Attributes previous = beginRawInput();
        NonBlockingReader reader = terminal.reader();
        int selected = 0;
        StringBuilder typed = new StringBuilder();

        try {
            while (running) {
                beginFrame(true);
                printHeader();
                BoxRenderer box = currentBox();
                printLine(box.topBorder("RESULTADOS · " + sourceLabel(source)));
                printLine(box.row(accent("Consulta: ") + highlight("\"" + query + "\"")));
                if (notice != null && !notice.isBlank()) {
                    printLine(box.row(muted("· " + notice)));
                }
                for (int i = 0; i < results.size(); i++) {
                    AudioTrack track = results.get(i);
                    String left = "[" + (i + 1) + "] " + track.getInfo().title
                            + " · " + track.getInfo().author;
                    String right = formatTime(track.getDuration());
                    printLine(i == selected
                            ? box.selectedRow(left, right)
                            : box.splitRow(left, right));
                }
                printLine(box.sectionDivider(sectionLabel("CONTROLES")));
                printLine(box.row(AnsiStyle.keyHint(theme, "[↑/↓]") + muted(" mover   ")
                        + AnsiStyle.keyHint(theme, "[Enter]") + muted(" reproducir   ")
                        + AnsiStyle.keyHint(theme, "[0]/[ESC]") + muted(" cancelar")));
                if (typed.length() > 0) {
                    printLine(box.row(muted("Selección rápida: ") + highlight(typed.toString())));
                }
                printLine(box.bottomBorder());
                endFrame();

                int key = readEvent(reader, KEY_POLL_MS);
                if (key == KEY_TIMEOUT) {
                    terminalResized = false;
                    continue;
                }
                if (key == KEY_EOF) {
                    requestShutdown();
                    return -1;
                }
                if (key == KEY_UP) {
                    selected = (selected - 1 + results.size()) % results.size();
                    typed.setLength(0);
                    continue;
                }
                if (key == KEY_DOWN) {
                    selected = (selected + 1) % results.size();
                    typed.setLength(0);
                    continue;
                }
                if (key == '\r' || key == '\n') {
                    if (typed.length() > 0) {
                        int chosen = parseChoice(typed.toString(), results.size());
                        if (chosen == 0) {
                            return -1;
                        }
                        if (chosen > 0) {
                            return chosen - 1;
                        }
                        typed.setLength(0);
                        continue;
                    }
                    return selected;
                }
                if (key == ESC || key == 'q' || key == 'Q') {
                    return -1;
                }
                if (key == CTRL_C || key == CTRL_D) {
                    requestShutdown();
                    return -1;
                }
                if (key == '0' && typed.length() == 0) {
                    return -1;
                }
                if (key >= '0' && key <= '9') {
                    if (typed.length() < MAX_QUICK_SELECT_DIGITS) {
                        typed.append((char) key);
                    }
                }
            }
        } catch (IOException e) {
            log.error("Error de lectura en los resultados de búsqueda", e);
        } finally {
            endRawInput(previous);
        }
        return -1;
    }

    // ---------------------------------------------------------------------
    // Biblioteca local paginada
    // ---------------------------------------------------------------------

    private void performLocalSearchAndPlay(String initialQuery) {
        String query = initialQuery == null || initialQuery.isBlank() ? "*" : initialQuery.trim();
        int page = 0;

        while (running) {
            beginFrame(true);
            printHeader();
            BoxRenderer searchingBox = currentBox();
            printLine(searchingBox.topBorder("BUSCANDO · " + sourceLabel(SearchSource.LOCAL)));
            printLine(searchingBox.row(accent("Consulta: ")
                    + highlight("\"" + ("*".equals(query) ? "toda la biblioteca" : query) + "\"")));
            printLine(searchingBox.row(muted("Explorando la carpeta configurada...")));
            printLine(searchingBox.bottomBorder());
            printLine("");
            endFrame();

            List<LocalAudioEntry> entries;
            try {
                entries = playerManager.searchLocalEntries(query);
            } catch (RuntimeException e) {
                log.error("Error al buscar en la música local", e);
                entries = List.of();
            }

            if (!running) {
                return;
            }

            if (entries.isEmpty()) {
                String searchError = playerManager.getLastSearchError();
                beginFrame(true);
                printHeader();
                BoxRenderer emptyBox = currentBox();
                printLine(emptyBox.topBorder("RESULTADOS · " + sourceLabel(SearchSource.LOCAL)));
                printLine(emptyBox.row(accent("Consulta: ")
                        + highlight("\"" + ("*".equals(query) ? "toda la biblioteca" : query) + "\"")));
                printLine(emptyBox.row(warning("×") + " " + (searchError != null && !searchError.isBlank()
                        ? searchError
                        : "No se encontraron archivos locales.")));
                printLine(emptyBox.bottomBorder());
                printLine("");
                endFrame();
                String retry = readPrompt(accent("▸ Nuevo filtro local (Enter para volver al menú): "));
                if (!running || retry == null || retry.isBlank()) {
                    return;
                }
                query = retry.trim();
                page = 0;
                continue;
            }

            int initialPageSize = localPageSize();
            int totalPages = (entries.size() + initialPageSize - 1) / initialPageSize;
            if (page >= totalPages) {
                page = totalPages - 1;
            }
            if (page < 0) {
                page = 0;
            }

            LocalSelection selection = runLocalSelector(entries, query, page);
            if (!running) {
                return;
            }
            page = selection.page();

            if (selection.action() == LocalAction.CANCEL) {
                printLine(arrow("Búsqueda local cancelada."));
                pause(700);
                return;
            }
            if (selection.action() == LocalAction.FILTER) {
                String filter = readPrompt(
                        "▸ Nuevo filtro local (Enter para listar todo, '-' para cancelar): ");
                if (!running) {
                    return;
                }
                if (filter == null || "-".equals(filter.trim())) {
                    continue;
                }
                query = filter.isBlank() ? "*" : filter.trim();
                page = 0;
                continue;
            }

            LocalAudioEntry entry = entries.get(selection.index());
            AudioTrack track = playerManager.loadLocalTrack(entry);
            if (track == null) {
                String loadError = playerManager.getLastSearchError();
                printLine(warning("×") + " " + (loadError != null && !loadError.isBlank()
                        ? loadError
                        : "No se pudo abrir el archivo local."));
                pause(2500);
                continue;
            }

            printLine(arrow("Cargando: " + track.getInfo().title + "..."));
            playerManager.playTrack(track);
            startPlayerUI();
            return;
        }
    }

    private LocalSelection runLocalSelector(List<LocalAudioEntry> entries, String query,
                                            int initialPage) {
        Attributes previous = beginRawInput();
        NonBlockingReader reader = terminal.reader();
        int pageSize = localPageSize();
        int page = Math.max(0, initialPage);
        int selected = Math.min(page * pageSize, Math.max(0, entries.size() - 1));
        StringBuilder typed = new StringBuilder();

        try {
            while (running) {
                pageSize = localPageSize();
                int totalPages = Math.max(1, (entries.size() + pageSize - 1) / pageSize);
                if (selected < 0) {
                    selected = 0;
                }
                if (selected >= entries.size()) {
                    selected = entries.size() - 1;
                }
                page = Math.min(selected / pageSize, totalPages - 1);
                int from = page * pageSize;
                int to = Math.min(from + pageSize, entries.size());

                beginFrame(true);
                printHeader();
                BoxRenderer box = currentBox();
                printLine(box.topBorder("RESULTADOS · " + sourceLabel(SearchSource.LOCAL)));
                printLine(box.row(accent("Consulta: ")
                        + highlight("\"" + ("*".equals(query) ? "toda la biblioteca" : query) + "\"")));
                printLocalPage(box, entries, page, totalPages, pageSize, selected, typed);
                printLine("");
                endFrame();

                int key = readEvent(reader, KEY_POLL_MS);
                if (key == KEY_TIMEOUT) {
                    terminalResized = false;
                    continue;
                }
                if (key == KEY_EOF) {
                    requestShutdown();
                    return new LocalSelection(LocalAction.CANCEL, -1, page);
                }
                switch (key) {
                    case KEY_UP -> {
                        if (selected > 0) {
                            selected--;
                        } else {
                            selected = entries.size() - 1;
                        }
                        typed.setLength(0);
                    }
                    case KEY_DOWN -> {
                        if (selected < entries.size() - 1) {
                            selected++;
                        } else {
                            selected = 0;
                        }
                        typed.setLength(0);
                    }
                    case KEY_LEFT, 'p', 'P', '-' -> {
                        if (page > 0) {
                            page--;
                            selected = Math.min((page + 1) * pageSize - 1, entries.size() - 1);
                        }
                        typed.setLength(0);
                    }
                    case KEY_RIGHT, 'n', 'N', '+', '>' -> {
                        if (page < totalPages - 1) {
                            page++;
                            selected = page * pageSize;
                        }
                        typed.setLength(0);
                    }
                    case 'f', 'F', '/', 'b', 'B' -> {
                        return new LocalSelection(LocalAction.FILTER, -1, page);
                    }
                    case '\r', '\n' -> {
                        if (typed.length() > 0) {
                            int chosen = parseChoice(typed.toString(), entries.size());
                            if (chosen == 0) {
                                return new LocalSelection(LocalAction.CANCEL, -1, page);
                            }
                            if (chosen > 0) {
                                return new LocalSelection(LocalAction.PLAY, chosen - 1, page);
                            }
                            typed.setLength(0);
                            continue;
                        }
                        return new LocalSelection(LocalAction.PLAY, selected, page);
                    }
                    case ESC, 'q', 'Q' -> {
                        return new LocalSelection(LocalAction.CANCEL, -1, page);
                    }
                    case CTRL_C, CTRL_D -> {
                        requestShutdown();
                        return new LocalSelection(LocalAction.CANCEL, -1, page);
                    }
                    case '0' -> {
                        if (typed.length() == 0) {
                            return new LocalSelection(LocalAction.CANCEL, -1, page);
                        }
                        if (typed.length() < MAX_QUICK_SELECT_DIGITS) {
                            typed.append('0');
                        }
                    }
                    default -> {
                        if (key >= '1' && key <= '9') {
                            if (typed.length() < MAX_QUICK_SELECT_DIGITS) {
                                typed.append((char) key);
                            }
                        }
                    }
                }
            }
        } catch (IOException e) {
            log.error("Error de lectura en la biblioteca local", e);
        } finally {
            endRawInput(previous);
        }
        return new LocalSelection(LocalAction.CANCEL, -1, page);
    }

    private void printLocalPage(BoxRenderer box, List<LocalAudioEntry> entries, int page,
                                int totalPages, int pageSize, int selected, StringBuilder typed) {
        int from = page * pageSize;
        int to = Math.min(from + pageSize, entries.size());
        int colWidth = Math.max(24, box.contentWidth() / 2);

        printLine(box.row(muted((from + 1) + "–" + to + " de " + entries.size()
                + " · Página " + (page + 1) + "/" + totalPages)));
        for (int i = from; i < to; i++) {
            LocalAudioEntry entry = entries.get(i);
            String artist = entry.displayArtist().isBlank() ? "Desconocido" : entry.displayArtist();
            String left = "[" + (i + 1) + "] " + entry.displayTitle() + " · " + artist;
            printLine(i == selected
                    ? box.selectedRow(left, "archivo local")
                    : box.splitRow(left, "archivo local"));
        }
        printLine(box.sectionDivider(sectionLabel("CONTROLES")));
        printLine(box.twoColumnRow(
                AnsiStyle.keyHint(theme, "[↑/↓]") + muted(" mover · ")
                        + AnsiStyle.keyHint(theme, "[Enter]") + muted(" reproducir"),
                AnsiStyle.keyHint(theme, "[←/→]") + muted(" cambiar página"),
                colWidth));
        printLine(box.twoColumnRow(
                AnsiStyle.keyHint(theme, "[F]/[/]") + muted(" filtrar"),
                AnsiStyle.keyHint(theme, "[0]/[ESC]") + muted(" cancelar"),
                colWidth));
        if (typed != null && typed.length() > 0) {
            printLine(box.row(muted("Selección rápida: ") + highlight(typed.toString())));
        }
        printLine(box.bottomBorder());
    }

    // ---------------------------------------------------------------------
    // Reproductor
    // ---------------------------------------------------------------------

    private void startPlayerUI() {
        if (!running) {
            return;
        }
        Attributes previous = beginRawInput();
        NonBlockingReader reader = terminal.reader();

        boolean inPlayback = true;
        boolean userStoppedPlayback = false;
        boolean controlsVisible = true;
        boolean controlsManual = false;
        long controlsUntil = System.currentTimeMillis() + PLAYER_CONTROLS_VISIBLE_MS;
        long hintUntil = 0L;

        try {
            terminal.writer().print(HIDE_CURSOR);
            terminal.writer().flush();

            while (inPlayback && playerManager.isPlaying()) {
                if (playerManager.getLastPlaybackError() != null) {
                    break;
                }

                long now = System.currentTimeMillis();
                if (controlsVisible && !controlsManual && now >= controlsUntil) {
                    controlsVisible = false;
                    hintUntil = now + PLAYER_CONTROLS_VISIBLE_MS;
                }
                boolean hintVisible = !controlsVisible && now < hintUntil;
                if (terminalResized) {
                    terminalResized = false;
                }

                refreshPlaybackTheme();
                beginFrame(false);
                renderPlayerFrame(controlsVisible, hintVisible);
                endFrame();

                int key = readEvent(reader, KEY_POLL_MS);

                if (key == KEY_TIMEOUT) {
                    continue;
                }
                if (key == KEY_EOF) {
                    inPlayback = false;
                    userStoppedPlayback = true;
                    requestShutdown();
                    break;
                }
                if (key == KEY_IGNORED) {
                    continue;
                }

                switch (key) {
                    case KEY_LEFT:
                        playerManager.seekBackward(10);
                        break;
                    case KEY_RIGHT:
                        playerManager.seekForward(10);
                        break;
                    case ' ':
                    case 'p':
                    case 'P':
                        playerManager.togglePause();
                        break;
                    case '>':
                    case '.':
                    case 'n':
                    case 'N':
                        // nextTrack() solo detiene la pista: es una acción del usuario.
                        userStoppedPlayback = true;
                        playerManager.nextTrack();
                        break;
                    case '<':
                    case ',':
                    case 'r':
                    case 'R':
                        playerManager.restartTrack();
                        break;
                    case '-':
                    case '[':
                        playerManager.adjustLyricOffset(-500);
                        break;
                    case '+':
                    case '=':
                    case ']':
                        playerManager.adjustLyricOffset(500);
                        break;
                    case '0':
                        playerManager.resetLyricOffset();
                        break;
                    case '?':
                    case 'h':
                    case 'H':
                        controlsVisible = !controlsVisible;
                        controlsManual = true;
                        break;
                    case ESC:
                    case 'q':
                    case 'Q':
                        inPlayback = false;
                        userStoppedPlayback = true;
                        playerManager.stop();
                        break;
                    case CTRL_C:
                    case CTRL_D:
                        inPlayback = false;
                        userStoppedPlayback = true;
                        requestShutdown();
                        break;
                    default:
                        break;
                }

                // Cualquier tecla reinicia la inactividad y despierta la pista.
                long activity = System.currentTimeMillis();
                controlsUntil = activity + PLAYER_CONTROLS_VISIBLE_MS;
                hintUntil = activity + PLAYER_CONTROLS_VISIBLE_MS;
            }
        } catch (IOException e) {
            log.error("Error de lectura en consola", e);
        } finally {
            endRawInput(previous);
            // El tema dinámico es temporal: se restaura siempre el elegido en Ajustes.
            reloadTheme();
            // Reset antes de mostrar el cursor: ningún color puede sangrar al prompt.
            terminal.writer().print(AnsiStyle.RESET + SHOW_CURSOR);
            terminal.writer().flush();
        }

        String playbackError = playerManager.getLastPlaybackError();
        if (!userStoppedPlayback && playbackError == null) {
            // El evento onTrackException puede llegar justo después de detenerse la pista.
            for (int attempt = 0; attempt < 5 && playbackError == null; attempt++) {
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                playbackError = playerManager.getLastPlaybackError();
            }
        }

        if (playbackError != null && !playbackError.isBlank()) {
            beginFrame(true);
            printLine(warning("×") + " " + playbackError);
            printLine("");
            endFrame();
            pause(3000);
        }
    }

    /**
     * Prepara las líneas de la portada pixel-art. La imagen se oculta si el
     * ajuste está desactivado, si aún no llegó, si el marco es estrecho o si
     * no hay alto suficiente para no romper el marco del reproductor.
     */
    private List<String> buildArtworkLines(BoxRenderer box) {
        if (!artworkEnabled()) {
            return null;
        }
        ArtworkSnapshot artwork = playerManager.getCurrentArtwork();
        if (artwork == null || artwork.image() == null) {
            return null;
        }
        int maxColumns = box.artworkColumns();
        if (maxColumns <= 0) {
            return null;
        }
        int height = terminalHeight();
        int chosenColumns = 0;
        int[] candidates = {
                maxColumns,
                BoxRenderer.ARTWORK_MEDIUM_COLUMNS,
                14,
                BoxRenderer.ARTWORK_COMPACT_COLUMNS,
                BoxRenderer.ARTWORK_MIN_COLUMNS
        };
        for (int candidate : candidates) {
            if (candidate > maxColumns || candidate < BoxRenderer.ARTWORK_MIN_COLUMNS) {
                continue;
            }
            int candidateRows = candidate / 2;
            if (height >= playerFrameRows(candidateRows)) {
                chosenColumns = candidate;
                break;
            }
        }
        if (chosenColumns == 0 && height >= 18) {
            chosenColumns = BoxRenderer.ARTWORK_MIN_COLUMNS;
        }
        if (chosenColumns <= 0) {
            return null;
        }
        int rows = chosenColumns / 2;
        List<String> lines = pixelArtRenderer.renderCached(
                artwork.url(), artwork.image(), chosenColumns, rows, theme);
        return lines.isEmpty() ? null : lines;
    }

    /** Filas totales del marco de reproducción con controles visibles. */
    private static int playerFrameRows(int artworkRows) {
        int nowPlayingRows = Math.max(5, artworkRows + 1);
        return 1 + 1 + nowPlayingRows + 1 // borde superior + pad + Now Playing + pad inferior
                + 1 + 1 + 7               // divisor + pad superior + rejilla de letras
                + 5;                      // divisor, 3 filas de controles y borde inferior
    }

    private boolean artworkEnabled() {
        return playerManager != null && playerManager.isArtworkEnabled();
    }

    private boolean dynamicThemeEnabled() {
        return playerManager != null && playerManager.isDynamicThemeEnabled();
    }

    private boolean ambientBlurEnabled() {
        return playerManager != null && playerManager.isAmbientBlurEnabled();
    }

    private int chooseArtworkColumns(BoxRenderer box) {
        int maxColumns = box.artworkColumns();
        if (maxColumns <= 0) {
            return 0;
        }
        int height = terminalHeight();
        int[] candidates = {
                maxColumns,
                BoxRenderer.ARTWORK_MEDIUM_COLUMNS,
                14,
                BoxRenderer.ARTWORK_COMPACT_COLUMNS,
                BoxRenderer.ARTWORK_MIN_COLUMNS
        };
        for (int candidate : candidates) {
            if (candidate > maxColumns || candidate < BoxRenderer.ARTWORK_MIN_COLUMNS) {
                continue;
            }
            int candidateRows = candidate / 2;
            if (height >= playerFrameRows(candidateRows)) {
                return candidate;
            }
        }
        return height >= 18 ? BoxRenderer.ARTWORK_MIN_COLUMNS : 0;
    }

    private List<String> blankArtworkSlot(int columns, int rows) {
        String blank = " ".repeat(columns);
        List<String> lines = new ArrayList<>(rows);
        for (int i = 0; i < rows; i++) {
            lines.add(blank);
        }
        return lines;
    }

    /**
     * Aplica el tema dinámico de la portada una sola vez por imagen y restaura
     * el tema manual cuando la pista no tiene portada o el ajuste está
     * desactivado. También tiñe el fondo real de la terminal con OSC 11.
     */
    private void refreshPlaybackTheme() {
        if (!dynamicThemeEnabled()) {
            if (dynamicThemeKey != null) {
                reloadTheme();
            }
            return;
        }
        ThemePalette manual = resolveTheme();
        if (!manual.trueColor()) {
            // Clásico Terminal no usa RGB: se respeta el tema del usuario.
            if (dynamicThemeKey != null) {
                reloadTheme();
            }
            return;
        }
        ArtworkSnapshot artwork = playerManager.getCurrentArtwork();
        if (artwork == null || artwork.image() == null) {
            if (dynamicThemeKey != null) {
                reloadTheme();
            }
            return;
        }
        String key = artwork.url() != null ? artwork.url() : "portada";
        if (key.equals(dynamicThemeKey)) {
            return;
        }
        dynamicThemeKey = key;
        this.theme = coverPaletteExtractor.extract(artwork.image(), key);
        applyTerminalBackground();
    }

    private void renderPlayerFrame(boolean controlsVisible, boolean controlsHintVisible) {
        BoxRenderer box = playerBox();
        String title = playerManager.getCurrentTitle();
        String artist = playerManager.getCurrentArtist();
        String album = playerManager.getCurrentAlbum();
        boolean paused = playerManager.isPaused();

        long positionMs = playerManager.getCurrentPosition();
        long durationMs = playerManager.getTotalDuration();
        long lyricOffsetMs = playerManager.getLyricOffsetMs();

        ArtworkSnapshot artwork = playerManager.getCurrentArtwork();
        boolean hasArtworkImage = artwork != null && artwork.image() != null;

        int artCols = artworkEnabled() && hasArtworkImage ? chooseArtworkColumns(box) : 0;
        int artRows = artCols / 2;
        int nowPlayingHeight = artCols > 0 ? artRows + 1 : 5;
        int baseWithControls = 1 + 1 + nowPlayingHeight + 1 + 1 + 1 + 7 + 5;
        boolean compactControls = controlsVisible && terminalHeight() < baseWithControls;
        int estimatedRows = 1 + 1 + nowPlayingHeight + 1 + 1 + (compactControls ? 5 : 8)
                + (controlsVisible ? (compactControls ? 3 : 5) : 2);
        if (ambientBlurEnabled() && theme.trueColor() && hasArtworkImage) {
            activeAmbientGradient = coverPaletteExtractor.extractAmbientGradient(
                    artwork.image(), Math.max(estimatedRows, terminalHeight()));
        } else {
            activeAmbientGradient = null;
        }

        List<String> artworkLines = null;
        pendingSixelOverlay = null;
        if (artCols > 0 && hasArtworkImage) {
            if (isInteractiveTerminal() && theme.trueColor()) {
                String sixel = sixelRenderer.renderCached(
                        artwork.url(), artwork.image(), artCols, artRows);
                if (!sixel.isEmpty()) {
                    artworkLines = blankArtworkSlot(artCols, artRows);
                    int sixelCol = box.leftMargin() + 3; // borde + espacio interior (base 1)
                    pendingSixelOverlay = "\033[3;" + sixelCol + "H" + sixel + AnsiStyle.RESET;
                }
            }
            if (artworkLines == null) {
                artworkLines = buildArtworkLines(box);
            }
        }

        boolean brandVisible = controlsVisible || controlsHintVisible;
        String subtitleColor = theme.trueColor() ? theme.border() : theme.textMuted();
        String leftHeader = brandVisible
                ? AnsiStyle.brand(theme, "ZINN")
                        + AnsiStyle.styled(theme, subtitleColor, "  Terminal Player")
                : "";
        String rightHeader = lyricOffsetMs != 0L ? muted(formatLyricOffset(lyricOffsetMs)) : "";
        printLine(rightHeader.isEmpty()
                ? box.topBorder(leftHeader)
                : box.topBorder(leftHeader, rightHeader));
        printLine(box.row(""));
        for (String row : box.nowPlayingRows(
                title, artist, album, positionMs, durationMs, paused, artworkLines)) {
            printLine(row);
        }
        printLine(box.row(""));
        printLine(box.sectionDivider(sectionLabel("LETRAS")));
        if (!compactControls) {
            printLine(box.row(""));
        }
        renderLyricPanel(box, compactControls);

        if (controlsVisible) {
            int colWidth = Math.max(24, box.contentWidth() / 2);
            if (!compactControls) {
                printLine(box.sectionDivider(sectionLabel("CONTROLES")));
                printLine(box.twoColumnRow(
                        AnsiStyle.keyHint(theme, "[Espacio/P]") + muted(" Play/Pausa"),
                        AnsiStyle.keyHint(theme, "[←/→]") + muted(" -10s / +10s"),
                        colWidth));
                printLine(box.twoColumnRow(
                        AnsiStyle.keyHint(theme, "[R]") + muted(" Reiniciar"),
                        AnsiStyle.keyHint(theme, "[-/+/0]") + muted(" Sincronía letra"),
                        colWidth));
                printLine(box.twoColumnRow(
                        AnsiStyle.keyHint(theme, "[N]") + muted(" Siguiente"),
                        AnsiStyle.keyHint(theme, "[Q/ESC]") + muted(" Volver al menú"),
                        colWidth));
            } else {
                printLine(box.twoColumnRow(
                        AnsiStyle.keyHint(theme, "[Espacio]") + muted(" Pausa · ")
                                + AnsiStyle.keyHint(theme, "[←/→]") + muted(" ±10s"),
                        AnsiStyle.keyHint(theme, "[R]") + muted(" Reiniciar · ")
                                + AnsiStyle.keyHint(theme, "[-/+/0]") + muted(" Letra"),
                        colWidth));
                printLine(box.twoColumnRow(
                        AnsiStyle.keyHint(theme, "[N]") + muted(" Siguiente"),
                        AnsiStyle.keyHint(theme, "[Q/ESC]") + muted(" Menú"),
                        colWidth));
            }
            printLine(box.bottomBorder("[?] Ocultar controles"));
        } else if (controlsHintVisible) {
            printLine(box.row(""));
            printLine(box.bottomBorder("[?] Controles"));
        } else {
            printLine(box.row(""));
            printLine(box.bottomBorder());
        }
    }

    /**
     * Rejilla fija de 7 filas (o 5 en modo compacto con controles abiertos en
     * ventanas bajas) para no desplazar {@code ZINN} ni la portada hacia arriba.
     */
    private void renderLyricPanel(BoxRenderer box, boolean compact) {
        LyricStatus status = playerManager.getLyricStatus();
        String[] rows = new String[7];
        String center;
        boolean instrumental = false;
        boolean message = false;

        if (status == LyricStatus.LOADING) {
            center = "Buscando letras sincronizadas en LRCLIB...";
            message = true;
        } else if (status == LyricStatus.UNSYNCED) {
            center = "Letras encontradas, pero sin sincronizar.";
            message = true;
        } else if (status == LyricStatus.NOT_FOUND) {
            center = "Letras no encontradas en la base de datos.";
            message = true;
        } else {
            LyricWindow window = playerManager.getCurrentLyricWindow(2);
            center = window.currentLine();
            if (window.hasCurrentLine()) {
                List<String> previous = window.previousLines();
                if (previous.size() >= 2) {
                    rows[0] = previous.get(previous.size() - 2);
                }
                if (!previous.isEmpty()) {
                    rows[1] = previous.get(previous.size() - 1);
                }
                instrumental = isInstrumental(center);
            } else {
                // Antes del primer verso: las dos filas superiores quedan vacías
                // y los próximos versos aparecen debajo de la fila central.
                instrumental = true;
            }
            List<String> next = window.nextLines();
            if (!next.isEmpty()) {
                rows[5] = next.get(0);
            }
            if (next.size() >= 2) {
                rows[6] = next.get(1);
            }
            if (window.isEmpty()) {
                center = "Letras no disponibles.";
                message = true;
                instrumental = false;
            }
        }

        if (!compact) {
            printLyricRow(box, rows[0], true);
        }
        printLyricRow(box, rows[1], true);
        printLine(box.centeredRow(""));
        if (message) {
            printLine(box.centeredRow(muted(center)));
        } else if (instrumental) {
            printLine(box.centeredRow(AnsiStyle.styled(theme, theme.accent(),
                    "♫ ♫ ♫", AnsiStyle.Style.BOLD)));
        } else {
            printLine(box.centeredRow(accent("›  ")
                    + AnsiStyle.lyricCurrent(theme, center.trim())
                    + accent("  ‹")));
        }
        printLine(box.centeredRow(""));
        printLyricRow(box, rows[5], false);
        if (!compact) {
            printLyricRow(box, rows[6], false);
        }
    }

    private void printLyricRow(BoxRenderer box, String text, boolean past) {
        if (text == null || text.isBlank() || "~~~".equals(text.trim())) {
            printLine(box.centeredRow(""));
            return;
        }
        String visible = text.trim();
        printLine(box.centeredRow(past
                ? AnsiStyle.lyricPast(theme, visible)
                : AnsiStyle.lyricUpcoming(theme, visible)));
    }

    private static boolean isInstrumental(String line) {
        return line == null || line.isBlank() || "~~~".equals(line.trim());
    }

    // ---------------------------------------------------------------------
    // Diálogos de fallo
    // ---------------------------------------------------------------------

    private void handleSearchFailure(String query, SearchSource source) {
        if ((source == SearchSource.YOUTUBE || source == SearchSource.YOUTUBE_MUSIC)
                && playerManager.isLastErrorLoginBlock()) {
            showYouTubeBlockedHelp();
            offerSoundCloudSearch(query);
            return;
        }
        if (source == SearchSource.YOUTUBE_YTDLP) {
            printLine("  Revisa que yt-dlp esté instalado (o define ZINN_YTDLP_PATH),");
            printLine("  elige YouTube (Lavaplayer) en Ajustes o usa música local.");
            pause(2500);
            return;
        }
        if (source == SearchSource.LOCAL) {
            printLine("  Revisa la carpeta configurada en Ajustes.");
            pause(2000);
            return;
        }
        pause(1500);
    }

    private void handlePlaybackFailure(AudioTrack selectedTrack, SearchSource source) {
        if (!playerManager.isLastErrorLoginBlock()) {
            pause(400);
            return;
        }

        if (source == SearchSource.YOUTUBE_YTDLP) {
            printLine(arrow("yt-dlp no pudo reproducir esta canción. Prueba con otro resultado o usa música local."));
            pause(2500);
            return;
        }

        if (source == SearchSource.LOCAL) {
            printLine(arrow("No se pudo reproducir el archivo local. Comprueba que el formato sea compatible."));
            pause(2500);
            return;
        }

        if (playerManager.isYtDlpAvailable()) {
            printLine("");
            printLine(arrow("YouTube bloqueó el cliente integrado; reintentando con yt-dlp..."));
            AudioTrack directTrack = playerManager.resolveYtDlpFallback(selectedTrack);
            if (directTrack != null) {
                printLine(success("✓") + " Reproduciendo con la URL directa obtenida por yt-dlp.");
                playerManager.playTrack(directTrack);
                startPlayerUI();
                if (playerManager.getLastPlaybackError() == null) {
                    pause(400);
                    return;
                }
                printLine(warning("×") + " yt-dlp tampoco pudo reproducir esta canción.");
            } else {
                printLine(warning("×") + " yt-dlp no pudo obtener una URL directa para esta canción.");
            }
            pause(1500);
            offerSoundCloudSearch(buildTrackQuery(selectedTrack));
            return;
        }

        showYouTubeBlockedHelp();
        offerSoundCloudSearch(buildTrackQuery(selectedTrack));
    }

    private void showYouTubeBlockedHelp() {
        printLine("");
        printLine("YouTube ha bloqueado el cliente integrado (inicio de sesión / verificación antibot).");
        printLine("Tienes estas salidas:");
        printLine("  1) Instalar yt-dlp (o definir ZINN_YTDLP_PATH) y reiniciar Zinn.");
        printLine("  2) Configurar " + MusicPlayerManager.OAUTH_REFRESH_TOKEN_ENV
                + " con una cuenta secundaria.");
        printLine("  3) Reproducir música local: configura la carpeta en Ajustes y elige «"
                + sourceLabel(SearchSource.LOCAL) + "».");
    }

    private void offerSoundCloudSearch(String suggestion) {
        if (!offerSoundCloudFallback()) {
            return;
        }

        String fallbackQuery = promptSoundCloudQuery(suggestion);
        if (!fallbackQuery.isEmpty()) {
            printLine(arrow("Se buscará en SoundCloud como alternativa (experimental)."));
            performSearchAndPlay(fallbackQuery, SearchSource.SOUNDCLOUD);
        }
    }

    private boolean offerSoundCloudFallback() {
        printLine("");
        printLine(arrow("YouTube ha bloqueado el acceso (inicio de sesión / verificación antibot)."));
        String answer = readPrompt("¿Buscar en SoundCloud como alternativa? (s/n): ");
        if (answer == null) {
            return false;
        }
        return answer.equalsIgnoreCase("s") || answer.equalsIgnoreCase("si")
                || answer.equalsIgnoreCase("sí") || answer.equalsIgnoreCase("y");
    }

    private String buildTrackQuery(AudioTrack track) {
        if (track == null || track.getInfo() == null) {
            return "";
        }
        String suggestion = track.getInfo().title;
        String author = track.getInfo().author;
        if (author != null && !author.isBlank()) {
            suggestion = suggestion + " " + author;
        }
        return suggestion;
    }

    private String promptSoundCloudQuery(String suggestion) {
        String prompt = suggestion == null || suggestion.isBlank()
                ? "▸ Buscar en SoundCloud: "
                : "▸ Buscar en SoundCloud (Enter para usar «" + suggestion + "»): ";
        String input = readPrompt(prompt);
        if (input == null) {
            return "";
        }
        return input.isEmpty() ? (suggestion == null ? "" : suggestion) : input;
    }

    // ---------------------------------------------------------------------
    // Selector genérico de menús (Ajustes, fuentes, temas)
    // ---------------------------------------------------------------------

    private int runMenuSelector(String title, String headerLine, List<MenuOption> options,
                                String footerHint) {
        Attributes previous = beginRawInput();
        NonBlockingReader reader = terminal.reader();
        int selected = 0;
        StringBuilder typed = new StringBuilder();

        try {
            while (running) {
                beginFrame(true);
                printHeader();
                BoxRenderer box = currentBox();
                printLine(box.topBorder(title));
                if (headerLine != null && !headerLine.isBlank()) {
                    printLine(box.row(headerLine));
                }
                for (int i = 0; i < options.size(); i++) {
                    MenuOption option = options.get(i);
                    String left = "[" + (i + 1) + "] " + option.label();
                    String right = option.detail() == null ? "" : option.detail();
                    printLine(i == selected
                            ? box.selectedRow(left, right)
                            : box.splitRow(left, right));
                }
                if (typed.length() > 0) {
                    printLine(box.row(muted("Selección rápida: ") + highlight(typed.toString())));
                }
                printLine(box.bottomBorder(footerHint));
                printLine("");
                endFrame();

                int key = readEvent(reader, KEY_POLL_MS);
                if (key == KEY_TIMEOUT) {
                    terminalResized = false;
                    continue;
                }
                if (key == KEY_EOF) {
                    requestShutdown();
                    return -1;
                }
                if (key == KEY_UP) {
                    selected = (selected - 1 + options.size()) % options.size();
                    typed.setLength(0);
                    continue;
                }
                if (key == KEY_DOWN) {
                    selected = (selected + 1) % options.size();
                    typed.setLength(0);
                    continue;
                }
                if (key == '\r' || key == '\n') {
                    if (typed.length() > 0) {
                        int chosen = parseChoice(typed.toString(), options.size());
                        if (chosen == 0) {
                            return -1;
                        }
                        if (chosen > 0) {
                            return chosen - 1;
                        }
                        typed.setLength(0);
                        continue;
                    }
                    return selected;
                }
                if (key == ESC || key == 'q' || key == 'Q') {
                    return -1;
                }
                if (key == CTRL_C || key == CTRL_D) {
                    requestShutdown();
                    return -1;
                }
                if (key == '0' && typed.length() == 0) {
                    return -1;
                }
                if (key >= '0' && key <= '9') {
                    if (typed.length() < MAX_QUICK_SELECT_DIGITS) {
                        typed.append((char) key);
                    }
                }
            }
        } catch (IOException e) {
            log.error("Error de lectura en el selector de menú", e);
        } finally {
            endRawInput(previous);
        }
        return -1;
    }

    // ---------------------------------------------------------------------
    // Entrada de teclado
    // ---------------------------------------------------------------------

    private String readPrompt(String promptText) {
        boolean wasRaw = rawModeSnapshot != null;
        endFrame();
        if (wasRaw) {
            suspendRawInput();
        }
        try {
            return lineReader.readLine(prompt(promptText)).trim();
        } catch (UserInterruptException e) {
            // Ctrl+C: no es una cancelación normal, debe terminar la aplicación.
            requestShutdown();
            return null;
        } catch (EndOfFileException e) {
            requestShutdown();
            return null;
        } finally {
            if (wasRaw && running) {
                resumeRawInput();
            }
        }
    }

    /**
     * Lee un evento completo. Devuelve {@link #KEY_UP}, {@link #KEY_DOWN},
     * {@link #KEY_LEFT}, {@link #KEY_RIGHT}, {@link #KEY_TIMEOUT},
     * {@link #KEY_EOF}, {@link #KEY_IGNORED} o el código de la tecla.
     */
    private int readEvent(NonBlockingReader reader, int timeoutMs) throws IOException {
        int key = reader.read(timeoutMs);
        if (key == -1) {
            return KEY_EOF;
        }
        if (key < 0) {
            return KEY_TIMEOUT;
        }
        if (key != ESC) {
            return key;
        }

        int next = reader.read(ESCAPE_SEQUENCE_TIMEOUT_MS);
        if (next < 0) {
            return ESC; // pulsación aislada de ESC
        }
        if (next == '[' || next == 'O' || next == 'o') {
            int finalByte = readFinalByte(reader);
            return switch (finalByte) {
                case 'A' -> KEY_UP;
                case 'B' -> KEY_DOWN;
                case 'C' -> KEY_RIGHT;
                case 'D' -> KEY_LEFT;
                default -> KEY_IGNORED;
            };
        }
        // ESC seguida de otra tecla (Alt+tecla): se consume y se ignora.
        return KEY_IGNORED;
    }

    private int readFinalByte(NonBlockingReader reader) throws IOException {
        int value;
        while ((value = reader.read(ESCAPE_SEQUENCE_TIMEOUT_MS)) >= 0) {
            if (value >= 0x40 && value <= 0x7E) {
                return value;
            }
        }
        return -1;
    }

    /** Interpreta una selección numérica escrita por el usuario. */
    private static int parseChoice(String typed, int max) {
        try {
            int value = Integer.parseInt(typed);
            if (value == 0) {
                return 0;
            }
            if (value >= 1 && value <= max) {
                return value;
            }
        } catch (NumberFormatException ignored) {
            // Se ignora: la vista muestra de nuevo el buffer vacío.
        }
        return -1;
    }

    private Attributes beginRawInput() {
        try {
            Attributes previous = terminal.enterRawMode();
            rawModeSnapshot = previous;
        } catch (RuntimeException e) {
            log.warn("No se pudo activar el modo raw", e);
        }
        return rawModeSnapshot;
    }

    private void endRawInput(Attributes previous) {
        if (previous != null) {
            try {
                terminal.setAttributes(previous);
            } catch (RuntimeException e) {
                log.warn("No se pudieron restaurar los atributos de la terminal", e);
            }
        }
        rawModeSnapshot = null;
    }

    private void suspendRawInput() {
        Attributes snapshot = rawModeSnapshot;
        if (snapshot != null) {
            try {
                terminal.setAttributes(snapshot);
            } catch (RuntimeException e) {
                log.warn("No se pudo suspender el modo raw", e);
            }
        }
    }

    private void resumeRawInput() {
        try {
            terminal.enterRawMode();
        } catch (RuntimeException e) {
            log.warn("No se pudo reactivar el modo raw", e);
        }
    }

    // ---------------------------------------------------------------------
    // Marco, estilo y utilidades
    // ---------------------------------------------------------------------

    /**
     * Inicia un frame en memoria. Todo lo que se escriba con {@link #printLine(String)}
     * hasta llamar a {@link #endFrame()} se enviará a la terminal en una sola escritura.
     * El frame siempre empieza en la primera fila; {@code clearScreen} además limpia
     * el contenido restante de la pantalla usando el fondo activo.
     */
    private void beginFrame(boolean clearScreen) {
        frameBuffer.setLength(0);
        frameActive = true;
        frameRowIndex = 0;
        activeAmbientGradient = null;
        pendingSixelOverlay = null;
        String background = AnsiStyle.lineBackground(theme);
        frameBuffer.append(HOME).append(background);
        if (clearScreen) {
            frameBuffer.append(CLEAR_SCREEN).append(background);
        }
    }

    /** Cierra el frame, borra la cola de la pantalla y lo envía en una única escritura. */
    private void endFrame() {
        if (!frameActive) {
            return;
        }
        frameActive = false;
        String tailBg = (activeAmbientGradient != null && !activeAmbientGradient.isEmpty())
                ? AnsiStyle.bg(activeAmbientGradient.get(activeAmbientGradient.size() - 1))
                : AnsiStyle.lineBackground(theme);
        // Cerrar el estilo antes de borrar la cola evita que el color se cuele
        // en la siguiente vista o en el prompt de JLine.
        frameBuffer.append(tailBg)
                .append(ERASE_TO_END)
                .append(AnsiStyle.RESET);
        if (pendingSixelOverlay != null && !pendingSixelOverlay.isEmpty()) {
            frameBuffer.append(pendingSixelOverlay);
        }
        activeAmbientGradient = null;
        pendingSixelOverlay = null;
        writeRaw(frameBuffer.toString());
        frameBuffer.setLength(0);
    }

    private void printLine(String text) {
        // Recortar al ancho evita saltos de línea que desalinean el redibujado in-place.
        String fitted = fitToWidth(text);
        // Fuera del buffer alternativo no se tiñe la pantalla normal.
        String baseBackground = inAlternateScreen ? AnsiStyle.lineBackground(theme) : "";
        String background = baseBackground;
        if (frameActive && inAlternateScreen && activeAmbientGradient != null && !activeAmbientGradient.isEmpty()) {
            int rowIdx = Math.min(frameRowIndex, activeAmbientGradient.size() - 1);
            background = AnsiStyle.bg(activeAmbientGradient.get(rowIdx));
            if (!baseBackground.isEmpty()) {
                fitted = fitted.replace(baseBackground, background);
            }
        }
        if (frameActive) {
            frameRowIndex++;
        }
        String line = background + fitted + background + ERASE_LINE + AnsiStyle.RESET + LINE_BREAK;
        if (frameActive) {
            frameBuffer.append(line);
            return;
        }
        if (terminal != null) {
            terminal.writer().print(line);
            terminal.writer().flush();
        } else {
            System.out.println(fitted);
        }
    }

    private void writeRaw(String text) {
        if (terminal != null) {
            terminal.writer().print(text);
            terminal.writer().flush();
        } else {
            System.out.print(text);
            System.out.flush();
        }
    }

    /**
     * Recorta {@code text} para que quepa en una sola línea de la terminal
     * actual. Delega en {@link AnsiStyle} para medir columnas ignorando ANSI y
     * respetar emojis/CJK.
     */
    String fitToWidth(String text) {
        return AnsiStyle.fitToWidth(text, Math.max(1, terminalWidth() - 1));
    }

    /** Prepara un prompt de JLine: recortado y con el estilo siempre cerrado. */
    private String prompt(String text) {
        return AnsiStyle.ensureClosed(fitToWidth(text));
    }

    private BoxRenderer currentBox() {
        return BoxRenderer.forTerminal(terminalWidth(), theme, bordersEnabled(),
                playerManager == null ? ZinnSettings.SCALE_MEDIUM : playerManager.getUiScale(), 0);
    }

    private BoxRenderer playerBox() {
        return currentBox();
    }

    private boolean bordersEnabled() {
        return playerManager == null || playerManager.isBordersEnabled();
    }

    private String styled(String color, String text) {
        return AnsiStyle.styled(theme, color, text);
    }

    private String accent(String text) {
        return styled(theme.accent(), text);
    }

    private String highlight(String text) {
        return styled(theme.highlight(), text);
    }

    private String muted(String text) {
        return styled(theme.textMuted(), text);
    }

    private String warning(String text) {
        return styled(theme.warning(), text);
    }

    private String success(String text) {
        return styled(theme.success(), text);
    }

    private String arrow(String text) {
        return accent("← ") + muted(text);
    }

    private int terminalWidth() {
        if (terminal == null) {
            return DEFAULT_TERMINAL_WIDTH;
        }
        try {
            int width = terminal.getWidth();
            return width > 0 ? width : DEFAULT_TERMINAL_WIDTH;
        } catch (RuntimeException e) {
            return DEFAULT_TERMINAL_WIDTH;
        }
    }

    private int terminalHeight() {
        if (terminal == null) {
            return DEFAULT_TERMINAL_HEIGHT;
        }
        try {
            int height = terminal.getHeight();
            return height > 0 ? height : DEFAULT_TERMINAL_HEIGHT;
        } catch (RuntimeException e) {
            return DEFAULT_TERMINAL_HEIGHT;
        }
    }

    /**
     * Tamaño de página de la biblioteca local adaptado al alto de la terminal
     * para que el marco completo (incluyendo el borde superior) no se recorte.
     */
    int localPageSize() {
        return Math.max(LOCAL_MIN_PAGE_SIZE,
                Math.min(LOCAL_PAGE_SIZE, terminalHeight() - LOCAL_CHROME_ROWS));
    }

    private void pause(long milliseconds) {
        long remaining = milliseconds;
        while (remaining > 0 && running) {
            long slice = Math.min(remaining, 50);
            try {
                Thread.sleep(slice);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            remaining -= slice;
        }
    }

    private String sourceLabel(SearchSource source) {
        if (source == null) {
            return "YouTube Music";
        }
        return switch (source) {
            case YOUTUBE_MUSIC -> "YouTube Music";
            case YOUTUBE -> "YouTube (videos)";
            case YOUTUBE_YTDLP -> "YouTube (yt-dlp)";
            case LOCAL -> "Música local";
            case SOUNDCLOUD -> "SoundCloud (experimental)";
        };
    }

    private void printHeader() {
        printLine(AnsiStyle.brand(theme, "ZINN") + muted("  Terminal Player · v1.0"));
        printLine("");
    }

    private String formatLyricOffset(long offsetMs) {
        String sign = offsetMs > 0 ? "+" : "-";
        double seconds = Math.abs(offsetMs) / 1000.0;
        String direction = offsetMs > 0 ? "letra adelantada" : "letra atrasada";
        return String.format(Locale.ROOT, "%s%.1fs (%s)", sign, seconds, direction);
    }

    private String formatTime(long milliseconds) {
        return BoxRenderer.formatTime(milliseconds);
    }

    boolean isInteractiveTerminal() {
        if (terminal == null) {
            return false;
        }
        String type = terminal.getType();
        return !Terminal.TYPE_DUMB.equals(type) && !Terminal.TYPE_DUMB_COLOR.equals(type);
    }

    private void enterAlternateScreen() {
        if (inAlternateScreen || !isInteractiveTerminal()) {
            return;
        }
        inAlternateScreen = true;
        writeRaw(ENTER_ALTERNATE_SCREEN);
        applyTerminalBackground();
    }

    /**
     * Aplica el color de fondo real de la ventana con OSC 11 (Windows Terminal,
     * xterm, iTerm2, Kitty, Alacritty). Para temas sin fondo propio restaura el
     * fondo nativo con OSC 111.
     */
    private void applyTerminalBackground() {
        if (!inAlternateScreen || !isInteractiveTerminal()) {
            return;
        }
        if (theme != null && theme.hasBackground()) {
            writeRaw("\033]11;" + theme.background() + "\007");
        } else {
            writeRaw(OSC_RESET_BACKGROUND);
        }
    }

    private void exitAlternateScreen() {
        if (!inAlternateScreen) {
            return;
        }
        inAlternateScreen = false;
        try {
            writeRaw(OSC_RESET_BACKGROUND + LEAVE_ALTERNATE_SCREEN);
        } catch (RuntimeException e) {
            log.warn("No se pudo restaurar el buffer alternativo de la terminal", e);
        }
    }

    /**
     * Marca la salida limpia: detiene la reproducción y permite que el bucle
     * principal termine y pase por el {@code finally} que restaura cursor,
     * atributos y buffer alternativo.
     */
    private void requestShutdown() {
        running = false;
        if (playerManager != null) {
            try {
                playerManager.stop();
            } catch (RuntimeException e) {
                log.warn("No se pudo detener el reproductor al solicitar la salida", e);
            }
        }
    }

    private Terminal.SignalHandler installInterruptHandler() {
        if (terminal == null) {
            return null;
        }
        try {
            return terminal.handle(Terminal.Signal.INT, signal -> requestShutdown());
        } catch (RuntimeException | LinkageError e) {
            // Si la plataforma no permite interceptar SIGINT se conserva el
            // comportamiento por defecto y el shutdown hook seguirá restaurando.
            log.warn("No se pudo registrar el manejador de Ctrl+C", e);
            return null;
        }
    }

    private void restoreInterruptHandler(Terminal.SignalHandler previousHandler) {
        if (terminal == null) {
            return;
        }
        Terminal.SignalHandler handler = previousHandler != null
                ? previousHandler
                : Terminal.SignalHandler.SIG_DFL;
        try {
            terminal.handle(Terminal.Signal.INT, handler);
        } catch (RuntimeException | LinkageError e) {
            log.warn("No se pudo restaurar el manejador anterior de Ctrl+C", e);
        }
    }

    /**
     * Registra el redibujado automático al redimensionar la terminal
     * ({@code WINCH}). El flag se consume en cada bucle de dibujo.
     */
    private Terminal.SignalHandler installResizeHandler() {
        if (terminal == null) {
            return null;
        }
        try {
            return terminal.handle(Terminal.Signal.WINCH, signal -> terminalResized = true);
        } catch (RuntimeException | LinkageError e) {
            log.warn("No se pudo registrar el manejador de redimensionado", e);
            return null;
        }
    }

    private void restoreResizeHandler(Terminal.SignalHandler previousHandler) {
        if (terminal == null) {
            return;
        }
        Terminal.SignalHandler handler = previousHandler != null
                ? previousHandler
                : Terminal.SignalHandler.SIG_DFL;
        try {
            terminal.handle(Terminal.Signal.WINCH, handler);
        } catch (RuntimeException | LinkageError e) {
            log.warn("No se pudo restaurar el manejador anterior de redimensionado", e);
        }
    }

    /**
     * Restauración de emergencia para el shutdown hook: devuelve los atributos
     * si la terminal quedó en modo raw y abandona el buffer alternativo.
     */
    private void restoreTerminalState() {
        Attributes snapshot = rawModeSnapshot;
        if (snapshot != null && terminal != null) {
            try {
                terminal.setAttributes(snapshot);
            } catch (RuntimeException e) {
                log.warn("No se pudieron restaurar los atributos de la terminal", e);
            }
        }
        exitAlternateScreen();
    }

    private void closeTerminalSafely() {
        if (terminal == null) {
            return;
        }
        try {
            terminal.close();
        } catch (IOException | RuntimeException e) {
            log.warn("No se pudo cerrar la terminal correctamente", e);
        }
    }

    // ---------------------------------------------------------------------
    // Tipos auxiliares
    // ---------------------------------------------------------------------

    private enum MenuKind {
        SEARCH,
        LOCAL,
        SETTINGS,
        EXIT
    }

    private record MenuAction(MenuKind kind, String initialText) {
    }

    private record MenuOption(String label, String detail) {
    }

    private enum LocalAction {
        PLAY,
        CANCEL,
        FILTER
    }

    private record LocalSelection(LocalAction action, int index, int page) {
    }
}
