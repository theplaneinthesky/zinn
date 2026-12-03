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
import org.zinn.model.LyricWindow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

public class ZinnTerminalUI {

    private static final Logger log = LoggerFactory.getLogger(ZinnTerminalUI.class);
    private static final int ESC = 27;
    private static final int CTRL_C = 3;
    private static final int CTRL_D = 4;
    private static final int ESCAPE_SEQUENCE_TIMEOUT_MS = 100;
    private static final int LOCAL_PAGE_SIZE = 15;
    private static final int DEFAULT_TERMINAL_WIDTH = 80;
    private static final String ENTER_ALTERNATE_SCREEN = "\033[?1049h\033[H\033[2J";
    private static final String LEAVE_ALTERNATE_SCREEN = "\033[H\033[?25h\033[?1049l";
    private static final String HOME_AND_CLEAR = "\033[H\033[2J";
    private static final String HOME = "\033[H";
    private static final String ERASE_TO_END = "\033[J";
    private static final String ERASE_LINE = "\033[K";
    private static final String LINE_BREAK = "\r\n";
    private static final String HIDE_CURSOR = "\033[?25l";
    private static final String SHOW_CURSOR = "\033[?25h";

    private Terminal terminal;
    private LineReader lineReader;
    private volatile boolean running = true;
    private final MusicPlayerManager playerManager;
    private final StringBuilder frameBuffer = new StringBuilder();
    private boolean frameActive;
    private volatile boolean inAlternateScreen;
    private volatile Attributes rawModeSnapshot;
    private ThemePalette theme;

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
        this.theme = resolveTheme();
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
            System.err.println("❌ No se pudo inicializar la terminal interactiva.");
            return;
        }

        Thread shutdownHook = new Thread(this::restoreTerminalState, "zinn-terminal-restore");
        Runtime.getRuntime().addShutdownHook(shutdownHook);
        Terminal.SignalHandler previousIntHandler = installInterruptHandler();
        boolean farewell = false;

        try {
            enterAlternateScreen();

            while (running) {
                beginFrame(true);
                printMenuBanner();
                printMenuCard();
                printLine("");
                endFrame();

                String promptText = playerManager.getDefaultSearchSource() == SearchSource.LOCAL
                        ? "🎵 Buscar en música local (Enter='*' / 'ajustes' / 'exit'): "
                        : "🎵 Buscar canción ('local' / 'ajustes' / 'exit'): ";
                String query;
                try {
                    query = lineReader.readLine(prompt(promptText)).trim();
                } catch (EndOfFileException | UserInterruptException e) {
                    requestShutdown();
                    break;
                }

                if (query.equalsIgnoreCase("exit")) {
                    requestShutdown();
                    farewell = true;
                    break;
                }

                if (query.equalsIgnoreCase("ajustes")) {
                    showSettings();
                    continue;
                }

                if (query.equalsIgnoreCase("local")) {
                    performSearchAndPlay("*", SearchSource.LOCAL);
                    continue;
                }
                if (query.toLowerCase(Locale.ROOT).startsWith("local:")
                        || query.toLowerCase(Locale.ROOT).startsWith("local ")) {
                    String localQuery = query.substring(6).trim();
                    performSearchAndPlay(localQuery.isEmpty() ? "*" : localQuery, SearchSource.LOCAL);
                    continue;
                }

                if (query.isEmpty()) {
                    if (playerManager.getDefaultSearchSource() == SearchSource.LOCAL) {
                        performSearchAndPlay("*", SearchSource.LOCAL);
                    }
                    continue;
                }

                performSearchAndPlay(query, playerManager.getDefaultSearchSource());
            }
        } finally {
            restoreInterruptHandler(previousIntHandler);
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

    private void showSettings() {
        reloadTheme();
        beginFrame(true);
        printHeader();
        BoxRenderer box = currentBox();
        printLine(box.topBorder("⚙️ AJUSTES"));
        printLine(box.row(accent("1)") + " Fuente predeterminada: "
                + highlight(sourceLabel(playerManager.getDefaultSearchSource()))));
        printLine(box.row(accent("2)") + " Iniciar sesión en YouTube (OAuth2)"));
        printLine(box.row("   " + highlight(oauthStatusLabel())));
        printLine(box.row(accent("3)") + " Carpeta local de música"));
        printLine(box.row("   " + highlight(localDirLabel())));
        printLine(box.row(accent("4)") + " Tema visual: " + highlight(theme.displayName())));
        printLine(box.row(accent("5)") + " Volver al menú principal"));
        printLine(box.sectionDivider("DIAGNÓSTICO"));
        printLine(box.row(muted("yt-dlp: " + ytDlpStatusLabel())));
        printLine(box.row(muted("0) Volver")));
        printLine(box.bottomBorder());
        printLine("");
        endFrame();

        String option = readPrompt(accent("👉 Elige una opción: "));
        if (!running) {
            return;
        }
        if (option == null || option.isEmpty() || "0".equals(option) || "5".equals(option)) {
            return;
        }

        switch (option) {
            case "1" -> changeSearchSource();
            case "2" -> showOauthLogin();
            case "3" -> changeLocalMusicDir();
            case "4" -> changeTheme();
            default -> {
                printLine("⚠️ Opción inválida.");
                pause(1000);
            }
        }
    }

    private void changeTheme() {
        List<ThemePalette> themes = ThemePalette.availableThemes();
        beginFrame(true);
        printHeader();
        BoxRenderer box = currentBox();
        printLine(box.topBorder("🎨 TEMA VISUAL"));
        printLine(box.row(muted("Tema activo: ") + highlight(theme.displayName())));
        printLine(box.sectionDivider("DISPONIBLES"));
        for (int index = 0; index < themes.size(); index++) {
            ThemePalette candidate = themes.get(index);
            boolean selected = candidate.id().equals(theme.id());
            String marker = selected ? highlight("● ") : muted("○ ");
            printLine(box.row(accent("[" + (index + 1) + "]") + " " + marker
                    + highlight(candidate.displayName()) + " " + muted("(" + candidate.id() + ")")));
        }
        printLine(box.row(muted("[0] Cancelar")));
        printLine(box.bottomBorder());
        printLine("");
        endFrame();

        String choice = readPrompt(accent("👉 Selecciona el tema: "));
        if (!running || choice == null || choice.isEmpty() || "0".equals(choice)) {
            return;
        }

        int index;
        try {
            index = Integer.parseInt(choice.trim());
        } catch (NumberFormatException e) {
            index = -1;
        }
        if (index < 1 || index > themes.size()) {
            printLine("⚠️ Opción inválida. No se cambió el tema.");
            pause(1200);
            return;
        }

        ThemePalette selected = themes.get(index - 1);
        playerManager.setThemeId(selected.id());
        reloadTheme();
        printLine("✅ Tema visual: " + selected.displayName() + ".");
        printLine(muted("   El cambio ya se aplica y queda guardado en " + "zinn-settings.properties."));
        pause(1800);
    }

    private void changeSearchSource() {
        beginFrame(true);
        printHeader();
        BoxRenderer box = currentBox();
        printLine(box.topBorder("🔎 FUENTE DE BÚSQUEDA"));
        printLine(box.row(accent("[1]") + " " + highlight("YouTube Music") + muted(" (recomendado)")));
        printLine(box.row(accent("[2]") + " " + highlight("YouTube") + muted(" (videos)")));
        printLine(box.row(accent("[3]") + " " + highlight("YouTube (yt-dlp)")
                + (playerManager.isYtDlpAvailable() ? "" : warning("  ⚠️ no disponible"))));
        printLine(box.row(accent("[4]") + " " + highlight("Música local")
                + (playerManager.isLocalMusicConfigured() ? "" : warning("  ⚠️ sin carpeta configurada"))));
        printLine(box.row(accent("[5]") + " " + highlight("SoundCloud") + muted(" (experimental)")));
        printLine(box.row(muted("[0] Cancelar")));
        printLine(box.bottomBorder());
        printLine("");
        endFrame();

        String choice = readPrompt(accent("👉 Selecciona la fuente: "));
        if (!running) {
            return;
        }
        if (choice == null || choice.isEmpty() || "0".equals(choice)) {
            printLine("↩️ Sin cambios.");
            pause(800);
            return;
        }

        SearchSource selected;
        switch (choice) {
            case "1" -> selected = SearchSource.YOUTUBE_MUSIC;
            case "2" -> selected = SearchSource.YOUTUBE;
            case "3" -> selected = SearchSource.YOUTUBE_YTDLP;
            case "4" -> selected = SearchSource.LOCAL;
            case "5" -> selected = SearchSource.SOUNDCLOUD;
            default -> {
                printLine("⚠️ Opción inválida. No se cambió la fuente.");
                pause(1200);
                return;
            }
        }

        if (selected == SearchSource.YOUTUBE_YTDLP && !playerManager.isYtDlpAvailable()) {
            printLine("⚠️ yt-dlp no está disponible en este equipo.");
            printLine("   Instálalo o define ZINN_YTDLP_PATH. La fuente se guardará igualmente.");
        }
        if (selected == SearchSource.LOCAL && !playerManager.isLocalMusicConfigured()) {
            printLine("⚠️ Aún no hay una carpeta local válida. Configúrala en la opción 3 de Ajustes.");
        }
        if (selected == SearchSource.SOUNDCLOUD) {
            printLine("⚠️ SoundCloud es experimental con Lavaplayer 2.2.7:");
            printLine("   sus flujos HLS fMP4/AAC no están soportados y la búsqueda puede fallar.");
        }

        playerManager.setDefaultSearchSource(selected);
        printLine("✅ Fuente de búsqueda predeterminada: " + sourceLabel(selected));
        pause(2000);
    }

    private String ytDlpStatusLabel() {
        if (!playerManager.isYtDlpAvailable()) {
            return "no disponible (instala yt-dlp o define ZINN_YTDLP_PATH)";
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
        printLine(box.topBorder("📁 CARPETA LOCAL"));
        printLine(box.row(accent("Carpeta actual: ") + highlight(localDirLabel())));
        printLine(box.row(muted("Escribe una ruta, '-' para quitarla o Enter para cancelar.")));
        printLine(box.bottomBorder());
        printLine("");
        endFrame();

        String input = readPrompt(accent("👉 Ruta de la carpeta de música (Enter para cancelar, '-' para quitarla): "));
        if (!running) {
            return;
        }
        if (input == null || input.isEmpty()) {
            printLine("↩️ Sin cambios.");
            pause(800);
            return;
        }
        // Al arrastrar y soltar en la terminal la ruta puede llegar entre comillas.
        input = input.replaceAll("^\"|\"$", "").trim();
        if (input.isEmpty()) {
            printLine("↩️ Sin cambios.");
            pause(800);
            return;
        }

        if ("-".equals(input)) {
            playerManager.setLocalMusicDir(null);
            printLine("✅ Carpeta local eliminada de los ajustes.");
            pause(1500);
            return;
        }

        Path directory;
        try {
            directory = Path.of(input);
        } catch (InvalidPathException e) {
            printLine("⚠️ La ruta introducida no es válida.");
            pause(2000);
            return;
        }

        if (!playerManager.setLocalMusicDir(directory)) {
            printLine("⚠️ La ruta no existe o no es una carpeta.");
            pause(2500);
            return;
        }

        printLine("✅ Carpeta local configurada: " + playerManager.getLocalMusicDir());
        pause(1800);
    }

    private String oauthStatusLabel() {
        if (playerManager.isOauthConfigured()) {
            return "sesión configurada";
        }
        if (playerManager.isOauthTokenPresent()) {
            return "token presente, pero no válido (revisa zinn.log)";
        }
        return "sin configurar";
    }

    private void showOauthLogin() {
        beginFrame(true);
        printHeader();
        BoxRenderer box = currentBox();
        printLine(box.topBorder("🔐 INICIO DE SESIÓN · YOUTUBE (OAUTH2)"));
        printLine(box.row(accent("Estado actual: ") + highlight(oauthStatusLabel())));
        printLine(box.bottomBorder());
        printLine("");
        endFrame();

        if (playerManager.isOauthConfigured()) {
            printLine("✅ Ya hay una sesión de YouTube configurada mediante la variable de entorno.");
            pause(2000);
            return;
        }

        OauthFlowResult result = playerManager.startOauthDeviceFlow();
        if (result == OauthFlowResult.ALREADY_CONFIGURED) {
            printLine("✅ Ya hay una sesión de YouTube configurada.");
            pause(2000);
            return;
        }
        if (result == OauthFlowResult.UNAVAILABLE) {
            printLine("❌ La versión instalada de la librería de YouTube no admite inicio de sesión OAuth2.");
            pause(3000);
            return;
        }
        if (result == OauthFlowResult.FAILED) {
            printLine("❌ No se pudo iniciar el inicio de sesión con YouTube. Revisa zinn.log para más detalles.");
            pause(3000);
            return;
        }

        printLine("✅ Se ha iniciado el inicio de sesión por dispositivo de YouTube.");
        printLine("");
        printLine("Sigue estos pasos:");
        printLine("  1) Revisa zinn.log (o la consola) para ver la URL y el código de activación.");
        printLine("  2) Abre la URL en el navegador y introduce el código con una cuenta secundaria.");
        printLine("  3) Copia el refreshToken que aparece en zinn.log y guárdalo en la variable");
        printLine("     de entorno " + MusicPlayerManager.OAUTH_REFRESH_TOKEN_ENV + ".");
        printLine("     (También se admite " + MusicPlayerManager.LEGACY_OAUTH_REFRESH_TOKEN_ENV + ".)");
        printLine("  4) Reinicia Zinn para usar la sesión configurada.");
        printLine("");
        printLine("⚠️ No escribas el token en el código ni lo subas a GitHub.");
        pause(8000);
    }

    private void performSearchAndPlay(String query, SearchSource source) {
        if (source == SearchSource.LOCAL) {
            performLocalSearchAndPlay(query);
            return;
        }

        beginFrame(true);
        printHeader();
        BoxRenderer searchingBox = currentBox();
        printLine(searchingBox.topBorder("🔎 BUSCANDO"));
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

        String notice = playerManager.getLastSearchNotice();
        beginFrame(true);
        printHeader();
        BoxRenderer resultsBox = currentBox();
        printLine(resultsBox.topBorder("🔎 RESULTADOS · " + sourceLabel(source)));
        printLine(resultsBox.row(accent("Consulta: ") + highlight("\"" + query + "\"")));
        if (notice != null && !notice.isBlank()) {
            printLine(resultsBox.row(muted("ℹ️ " + notice)));
        }

        if (results.isEmpty()) {
            String searchError = playerManager.getLastSearchError();
            printLine(resultsBox.row(error("❌ " + (searchError != null && !searchError.isBlank()
                    ? searchError
                    : "No se encontraron resultados o hubo un error al cargar."))));
            printLine(resultsBox.bottomBorder());
            printLine("");
            endFrame();
            handleSearchFailure(query, source);
            return;
        }

        printSearchResults(resultsBox, results);
        printLine("");
        endFrame();
        int selectedIndex = promptTrackSelection(results);
        if (selectedIndex < 0) {
            if (!running) {
                return;
            }
            printLine("↩️ Búsqueda cancelada.");
            pause(800);
            return;
        }

        AudioTrack selectedTrack = results.get(selectedIndex);
        printLine("▶️ Cargando: " + selectedTrack.getInfo().title + "...");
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

    /**
     * Flujo paginado para la música local: no carga archivos hasta que el usuario
     * elige uno y permite navegar o re-filtrar sin volver al menú principal.
     */
    private void performLocalSearchAndPlay(String initialQuery) {
        String query = initialQuery == null || initialQuery.isBlank() ? "*" : initialQuery.trim();
        int page = 0;

        while (true) {
            beginFrame(true);
            printHeader();
            BoxRenderer searchingBox = currentBox();
            printLine(searchingBox.topBorder("🔎 BUSCANDO · " + sourceLabel(SearchSource.LOCAL)));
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

            beginFrame(true);
            printHeader();
            BoxRenderer localBox = currentBox();
            printLine(localBox.topBorder("🔎 RESULTADOS · " + sourceLabel(SearchSource.LOCAL)));
            printLine(localBox.row(accent("Consulta: ")
                    + highlight("\"" + ("*".equals(query) ? "toda la biblioteca" : query) + "\"")));

            if (entries.isEmpty()) {
                String searchError = playerManager.getLastSearchError();
                printLine(localBox.row(error("❌ " + (searchError != null && !searchError.isBlank()
                        ? searchError
                        : "No se encontraron archivos locales."))));
                printLine(localBox.bottomBorder());
                printLine("");
                endFrame();
                String retry = readPrompt(accent("👉 Nuevo filtro local (Enter para volver al menú): "));
                if (!running || retry == null || retry.isBlank()) {
                    return;
                }
                query = retry.trim();
                page = 0;
                continue;
            }

            int totalPages = (entries.size() + LOCAL_PAGE_SIZE - 1) / LOCAL_PAGE_SIZE;
            if (page >= totalPages) {
                page = totalPages - 1;
            }
            printLocalPage(localBox, entries, page, totalPages);
            printLine("");
            endFrame();

            String selection = readPrompt(accent("👉 Elige el número (1-" + entries.size()
                    + ") o una opción [N/P/B/0]: "));
            if (selection == null) {
                return;
            }
            String choice = selection.trim();
            if (choice.isEmpty()) {
                continue;
            }

            String normalized = choice.toLowerCase(Locale.ROOT);
            switch (normalized) {
                case "0", "q", "exit", "salir" -> {
                    printLine("↩️ Búsqueda local cancelada.");
                    pause(700);
                    return;
                }
                case "n", "+", ">" -> {
                    if (page < totalPages - 1) {
                        page++;
                    } else {
                        printLine("ℹ️ Ya estás en la última página.");
                        pause(700);
                    }
                    continue;
                }
                case "p", "-", "<" -> {
                    if (page > 0) {
                        page--;
                    } else {
                        printLine("ℹ️ Ya estás en la primera página.");
                        pause(700);
                    }
                    continue;
                }
                case "b" -> {
                    String filter = readPrompt(
                            "🔎 Nuevo filtro local (Enter para listar todo, '-' para cancelar): ");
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
                default -> {
                    int index;
                    try {
                        index = Integer.parseInt(normalized);
                    } catch (NumberFormatException e) {
                        printLine("⚠️ Entrada inválida. Escribe un número entre 1 y "
                                + entries.size() + ", o una opción [N/P/B/0].");
                        continue;
                    }
                    if (index < 1 || index > entries.size()) {
                        printLine("⚠️ Número fuera de rango. Elige entre 1 y " + entries.size() + ".");
                        continue;
                    }

                    LocalAudioEntry entry = entries.get(index - 1);
                    AudioTrack track = playerManager.loadLocalTrack(entry);
                    if (track == null) {
                        String loadError = playerManager.getLastSearchError();
                        printLine("❌ " + (loadError != null && !loadError.isBlank()
                                ? loadError
                                : "No se pudo abrir el archivo local."));
                        pause(2500);
                        continue;
                    }

                    printLine("▶️ Cargando: " + track.getInfo().title + "...");
                    playerManager.playTrack(track);
                    startPlayerUI();
                    return;
                }
            }
        }
    }

    private void printLocalPage(BoxRenderer box, List<LocalAudioEntry> entries, int page, int totalPages) {
        int from = page * LOCAL_PAGE_SIZE;
        int to = Math.min(from + LOCAL_PAGE_SIZE, entries.size());

        printLine(box.row(muted((from + 1) + "–" + to + " de " + entries.size()
                + " · Página " + (page + 1) + "/" + totalPages)));
        for (int i = from; i < to; i++) {
            LocalAudioEntry entry = entries.get(i);
            String artist = entry.displayArtist().isBlank() ? "Desconocido" : entry.displayArtist();
            String left = highlight("[" + (i + 1) + "]") + " "
                    + highlight(entry.displayTitle()) + " "
                    + accent("· " + artist);
            printLine(box.splitRow(left, muted("archivo local")));
        }
        printLine(box.sectionDivider("CONTROLES"));
        printLine(box.row(accent("[N]/[+]") + muted(" Página siguiente   ")
                + accent("[P]/[-]") + muted(" Página anterior")));
        printLine(box.row(accent("[B]") + muted(" Nueva búsqueda / filtrar   ")
                + accent("[0]/[Q]") + muted(" Cancelar")));
        printLine(box.bottomBorder());
    }

    private void handleSearchFailure(String query, SearchSource source) {
        if ((source == SearchSource.YOUTUBE || source == SearchSource.YOUTUBE_MUSIC)
                && playerManager.isLastErrorLoginBlock()) {
            showYouTubeBlockedHelp();
            offerSoundCloudSearch(query);
            return;
        }
        if (source == SearchSource.YOUTUBE_YTDLP) {
            printLine("   Revisa que yt-dlp esté instalado (o define ZINN_YTDLP_PATH),");
            printLine("   elige YouTube (Lavaplayer) en Ajustes o usa música local.");
            pause(2500);
            return;
        }
        if (source == SearchSource.LOCAL) {
            printLine("   Revisa la carpeta configurada en Ajustes (opción 3).");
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
            printLine("ℹ️ yt-dlp no pudo reproducir esta canción. Prueba con otro resultado o usa música local.");
            pause(2500);
            return;
        }

        if (source == SearchSource.LOCAL) {
            printLine("ℹ️ No se pudo reproducir el archivo local. Comprueba que el formato sea compatible.");
            pause(2500);
            return;
        }

        if (playerManager.isYtDlpAvailable()) {
            printLine("");
            printLine("ℹ️ YouTube bloqueó el cliente integrado; reintentando con yt-dlp...");
            AudioTrack directTrack = playerManager.resolveYtDlpFallback(selectedTrack);
            if (directTrack != null) {
                printLine("✅ Reproduciendo con la URL directa obtenida por yt-dlp.");
                playerManager.playTrack(directTrack);
                startPlayerUI();
                if (playerManager.getLastPlaybackError() == null) {
                    pause(400);
                    return;
                }
                printLine("❌ yt-dlp tampoco pudo reproducir esta canción.");
            } else {
                printLine("❌ yt-dlp no pudo obtener una URL directa para esta canción.");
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
            printLine("ℹ️ Se buscará en SoundCloud como alternativa (experimental).");
            performSearchAndPlay(fallbackQuery, SearchSource.SOUNDCLOUD);
        }
    }

    private boolean offerSoundCloudFallback() {
        printLine("");
        printLine("ℹ️ YouTube ha bloqueado el acceso (inicio de sesión / verificación antibot).");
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
                ? "🔎 Buscar en SoundCloud: "
                : "🔎 Buscar en SoundCloud (Enter para usar «" + suggestion + "»): ";
        String input = readPrompt(prompt);
        if (input == null) {
            return "";
        }
        return input.isEmpty() ? (suggestion == null ? "" : suggestion) : input;
    }

    private String readPrompt(String promptText) {
        endFrame();
        try {
            return lineReader.readLine(prompt(promptText)).trim();
        } catch (UserInterruptException e) {
            // Ctrl+C: no es una cancelación normal, debe terminar la aplicación.
            requestShutdown();
            return null;
        } catch (EndOfFileException e) {
            requestShutdown();
            return null;
        }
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

    private void printSearchResults(BoxRenderer box, List<AudioTrack> results) {
        for (int i = 0; i < results.size(); i++) {
            AudioTrack track = results.get(i);
            String left = highlight("[" + (i + 1) + "]") + " "
                    + highlight(track.getInfo().title) + " "
                    + accent("· " + track.getInfo().author);
            printLine(box.splitRow(left, accent(formatTime(track.getDuration()))));
        }
        printLine(box.sectionDivider("CONTROLES"));
        printLine(box.row(accent("[0]") + muted(" Cancelar y volver a buscar")));
        printLine(box.bottomBorder());
    }

    private int promptTrackSelection(List<AudioTrack> results) {
        while (true) {
            String selection;
            try {
                selection = lineReader.readLine(prompt(
                        "👉 Elige el número de la canción (0-" + results.size() + "): ")).trim();
            } catch (UserInterruptException e) {
                // Ctrl+C: salir de la aplicación, no solo cancelar la búsqueda.
                requestShutdown();
                return -1;
            } catch (EndOfFileException e) {
                requestShutdown();
                return -1;
            }

            if (selection.equalsIgnoreCase("0")
                    || selection.equalsIgnoreCase("q")
                    || selection.equalsIgnoreCase("exit")
                    || selection.equalsIgnoreCase("salir")) {
                return -1;
            }

            try {
                int option = Integer.parseInt(selection);
                if (option >= 1 && option <= results.size()) {
                    return option - 1;
                }
                printLine("⚠️ Opción fuera de rango. Elige entre 1 y " + results.size()
                        + ", o 0 para cancelar.");
            } catch (NumberFormatException e) {
                printLine("⚠️ Entrada inválida, debes introducir un número (o 0 para cancelar).");
            }
        }
    }

    private void startPlayerUI() {
        if (!running) {
            return;
        }
        Attributes previousAttributes = terminal.enterRawMode();
        rawModeSnapshot = previousAttributes;
        NonBlockingReader reader = terminal.reader();

        boolean inPlayback = true;
        boolean userStoppedPlayback = false;

        try {
            terminal.writer().print(HIDE_CURSOR); // Ocultar el cursor durante la reproducción
            terminal.writer().flush();

            while (inPlayback && playerManager.isPlaying()) {
                if (playerManager.getLastPlaybackError() != null) {
                    break;
                }

                beginFrame(false);
                renderPlayerFrame();
                endFrame();

                int key = reader.read(300);

                if (key == -1) { // Fin de la entrada (EOF)
                    inPlayback = false;
                    userStoppedPlayback = true;
                    requestShutdown();
                    break;
                }
                if (key < 0) continue; // Timeout de lectura

                if (key == ESC) {
                    if (handleEscapeSequence(reader)) {
                        // ESC sola: volver al menú
                        inPlayback = false;
                        userStoppedPlayback = true;
                        playerManager.stop();
                    }
                    continue;
                }

                switch (key) {
                    case ' ':
                    case 'p':
                    case 'P':
                        playerManager.togglePause();
                        break;
                    case '>':
                    case '.':
                    case 'n':
                    case 'N':
                        // nextTrack() solo detiene la pista: es una acción del usuario, no un error.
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
                    case CTRL_C:
                    case CTRL_D:
                        inPlayback = false;
                        userStoppedPlayback = true;
                        requestShutdown();
                        break;
                    case 'q':
                    case 'Q':
                        inPlayback = false;
                        userStoppedPlayback = true;
                        playerManager.stop();
                        break;
                }
            }
        } catch (IOException e) {
            log.error("Error de lectura en consola", e);
        } finally {
            terminal.setAttributes(previousAttributes);
            rawModeSnapshot = null;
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
            printLine("❌ " + playbackError);
            printLine("");
            endFrame();
            pause(3000);
        }
    }

    /**
     * Consume una secuencia de escape completa. Devuelve true solo si se trata
     * de una pulsación aislada de ESC.
     */
    private boolean handleEscapeSequence(NonBlockingReader reader) throws IOException {
        int next = reader.read(ESCAPE_SEQUENCE_TIMEOUT_MS);

        if (next < 0) {
            return true; // ESC sola (o fin de entrada)
        }

        if (next == '[' || next == 'O' || next == 'o') {
            consumeSequenceUntilFinalByte(reader);
        }
        // ESC seguida de otra tecla (Alt+tecla): se consume y se ignora.

        return false;
    }

    /**
     * Consume los bytes de una secuencia CSI/SS3 hasta su byte final (0x40-0x7E)
     * y traduce las flechas izquierda/derecha a seek.
     */
    private void consumeSequenceUntilFinalByte(NonBlockingReader reader) throws IOException {
        int value;
        while ((value = reader.read(ESCAPE_SEQUENCE_TIMEOUT_MS)) >= 0) {
            if (value >= 0x40 && value <= 0x7E) {
                handleArrowKey(value);
                return;
            }
        }
    }

    private void handleArrowKey(int key) {
        if (key == 'C' || key == 'c') {
            // Flecha derecha -> adelantar 10 segundos
            playerManager.seekForward(10);
        } else if (key == 'D' || key == 'd') {
            // Flecha izquierda -> retroceder 10 segundos
            playerManager.seekBackward(10);
        }
    }

    /**
     * Inicia un frame en memoria. Todo lo que se escriba con {@link #printLine(String)}
     * hasta llamar a {@link #endFrame()} se enviará a la terminal en una sola escritura.
     * El frame siempre empieza en la primera fila; {@code clearScreen} además limpia
     * el contenido restante de la pantalla.
     */
    private void beginFrame(boolean clearScreen) {
        frameBuffer.setLength(0);
        frameActive = true;
        frameBuffer.append(clearScreen ? HOME_AND_CLEAR : HOME);
    }

    /** Cierra el frame, borra la cola de la pantalla y lo envía en una única escritura. */
    private void endFrame() {
        if (!frameActive) {
            return;
        }
        frameActive = false;
        // Cerrar el estilo antes de borrar la cola evita que el color se cuele
        // en la siguiente vista o en el prompt de JLine.
        frameBuffer.append(AnsiStyle.RESET).append(ERASE_TO_END);
        writeRaw(frameBuffer.toString());
        frameBuffer.setLength(0);
    }

    private void printLine(String text) {
        // Recortar al ancho evita saltos de línea que desalinean el redibujado in-place.
        String fitted = fitToWidth(text);
        String line = fitted + ERASE_LINE + LINE_BREAK;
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

    private int displayWidth(String text) {
        return AnsiStyle.visibleWidth(text);
    }

    /** Prepara un prompt de JLine: recortado y con el estilo siempre cerrado. */
    private String prompt(String text) {
        return AnsiStyle.ensureClosed(fitToWidth(text));
    }

    private BoxRenderer currentBox() {
        return BoxRenderer.forTerminalWidth(terminalWidth(), theme);
    }

    private String styled(String color, String text) {
        return AnsiStyle.fg(theme, color) + AnsiStyle.ensureClosed(text) + AnsiStyle.RESET;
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

    private String error(String text) {
        return styled(theme.error(), text);
    }

    private String boldHighlight(String text) {
        return AnsiStyle.fg(theme, theme.highlight()) + AnsiStyle.BOLD
                + AnsiStyle.ensureClosed(text) + AnsiStyle.RESET;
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
    }

    private void exitAlternateScreen() {
        if (!inAlternateScreen) {
            return;
        }
        inAlternateScreen = false;
        try {
            writeRaw(LEAVE_ALTERNATE_SCREEN);
        } catch (RuntimeException e) {
            log.warn("No se pudo restaurar el buffer alternativo de la terminal", e);
        }
    }

    /**
     * Marca la salida limpia: detiene la reproducción y permite que el bucle
     * principal (o {@link #startPlayerUI()}) termine y pase por el {@code finally}
     * que restaura cursor, atributos y buffer alternativo.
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

    private void printHeader() {
        printLine(accent("◆ ZINN") + " " + muted("Terminal Player · v1.0"));
        printLine("");
    }

    /** Banner ZINN del menú principal, compacto en terminales estrechas. */
    private void printMenuBanner() {
        if (terminalWidth() < 52) {
            printHeader();
            return;
        }
        String art = AnsiStyle.fg(theme, theme.accent());
        printLine(art + " ███████╗██╗███╗   ██╗███╗   ██╗" + AnsiStyle.RESET);
        printLine(art + " ╚══███╔╝██║████╗  ██║████╗  ██║" + AnsiStyle.RESET);
        printLine(art + "   ███╔╝ ██║██╔██╗ ██║██╔██╗ ██║" + AnsiStyle.RESET);
        printLine(art + "  ███╔╝  ██║██║╚██╗██║██║╚██╗██║" + AnsiStyle.RESET);
        printLine(art + " ███████╗██║██║ ╚████║██║ ╚████║" + AnsiStyle.RESET);
        printLine(art + " ╚══════╝╚═╝╚═╝  ╚═══╝╚═╝  ╚═══╝ "
                + highlight("v1.0") + AnsiStyle.RESET);
        printLine("");
    }

    private void printMenuCard() {
        BoxRenderer box = currentBox();
        printLine(box.topBorder("🎵 ZINN · REPRODUCTOR"));
        printLine(box.splitRow(accent("Fuente actual:"),
                highlight(sourceLabel(playerManager.getDefaultSearchSource()))));
        printLine(box.splitRow(accent("Tema visual:"), highlight(theme.displayName())));
        printLine(box.row(""));
        if (playerManager.getDefaultSearchSource() == SearchSource.LOCAL) {
            printLine(box.row(muted("Intro vacío lista toda la biblioteca local.")));
        } else {
            printLine(box.row(muted("Escribe el nombre de una canción para buscar y reproducir.")));
            printLine(box.row(muted("Tip: 'local <canción>' busca en tu carpeta local.")));
        }
        printLine(box.sectionDivider("ATAJOS"));
        printLine(box.row(accent("[local]") + muted(" música local   ")
                + accent("[ajustes]") + muted(" preferencias")));
        printLine(box.row(accent("[exit]") + muted(" salir de Zinn")));
        printLine(box.bottomBorder());
    }

    private void renderPlayerFrame() {
        BoxRenderer box = currentBox();
        printHeader();
        printLine(box.topBorder("🎵 ZINN · REPRODUCTOR"));

        String title = playerManager.getCurrentTitle();
        String artist = playerManager.getCurrentArtist();
        boolean paused = playerManager.isPaused();
        String status = paused ? warning("⏸ PAUSADO") : boldHighlight("▶ REPRODUCIENDO");
        printLine(box.splitRow(boldHighlight(title != null ? title : "Cargando..."), status));

        long lyricOffsetMs = playerManager.getLyricOffsetMs();
        String offsetLabel = lyricOffsetMs == 0L
                ? ""
                : muted("🎚️ ") + accent(formatLyricOffset(lyricOffsetMs));
        printLine(box.splitRow(accent("👤 " + (artist != null ? artist : "Desconocido")), offsetLabel));
        printLine(box.row(""));

        long positionMs = playerManager.getCurrentPosition();
        long durationMs = playerManager.getTotalDuration();
        printLine(box.row(BoxRenderer.renderProgressBar(positionMs, durationMs,
                box.contentWidth(), theme)));

        printLine(box.sectionDivider("LETRAS"));
        renderLyricRows(box);

        printLine(box.sectionDivider("CONTROLES"));
        printLine(box.row(accent("[Espacio/P]") + muted(" Pausa  ")
                + accent("[←/→]") + muted(" ±10s  ")
                + accent("[R]") + muted(" Reiniciar")));
        printLine(box.row(accent("[-/+]") + muted(" Letra ±0.5s  ")
                + accent("[0]") + muted(" Reset  ")
                + accent("[N]") + muted(" Siguiente")));
        printLine(box.row(accent("[Q/ESC]") + muted(" Volver al menú")));
        printLine(box.bottomBorder());
        printLine("");
    }

    /** Cinco filas fijas: 2 anteriores, actual destacada y 2 siguientes. */
    private void renderLyricRows(BoxRenderer box) {
        LyricStatus status = playerManager.getLyricStatus();
        if (status == LyricStatus.LOADING) {
            printLyricMessage(box, "Buscando letras sincronizadas en LRCLIB...");
            return;
        }
        if (status == LyricStatus.UNSYNCED) {
            printLyricMessage(box, "Letras encontradas, pero sin sincronizar.");
            return;
        }
        if (status == LyricStatus.NOT_FOUND) {
            printLyricMessage(box, "Letras no encontradas en la base de datos.");
            return;
        }

        LyricWindow window = playerManager.getCurrentLyricWindow(2);
        String[] rows = new String[5];
        boolean[] active = new boolean[5];

        if (window.hasCurrentLine()) {
            List<String> previous = window.previousLines();
            if (previous.size() >= 2) {
                rows[0] = previous.get(previous.size() - 2);
            }
            if (!previous.isEmpty()) {
                rows[1] = previous.get(previous.size() - 1);
            }
            rows[2] = window.currentLine();
            active[2] = true;
            List<String> next = window.nextLines();
            if (!next.isEmpty()) {
                rows[3] = next.get(0);
            }
            if (next.size() >= 2) {
                rows[4] = next.get(1);
            }
        } else {
            // Antes de la primera línea se anticipan las que vienen.
            List<String> next = window.nextLines();
            for (int index = 0; index < rows.length && index < next.size(); index++) {
                rows[index] = next.get(index);
                active[index] = index == 0;
            }
        }

        if (window.isEmpty() && status != LyricStatus.SYNCHRONIZED) {
            printLyricMessage(box, "Letras no disponibles.");
            return;
        }

        for (int index = 0; index < rows.length; index++) {
            String line = rows[index];
            if (line == null || line.isBlank()) {
                printLine(box.centeredRow(""));
                continue;
            }
            String visible = "~~~".equals(line.trim()) ? "♪" : line.trim();
            if (active[index]) {
                printLine(box.centeredRow(accent("› ") + boldHighlight(visible) + accent(" ‹")));
            } else if (index < 2) {
                printLine(box.centeredRow(styled(theme.lyricPast(), visible)));
            } else if (index > 2) {
                printLine(box.centeredRow(styled(theme.lyricNeighbor(), visible)));
            } else {
                printLine(box.centeredRow(muted(visible)));
            }
        }
    }

    private void printLyricMessage(BoxRenderer box, String message) {
        printLine(box.centeredRow(""));
        printLine(box.centeredRow(""));
        printLine(box.centeredRow(muted(message)));
        printLine(box.centeredRow(""));
        printLine(box.centeredRow(""));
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
}
