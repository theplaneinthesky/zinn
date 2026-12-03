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
    private static final int ESCAPE_SEQUENCE_TIMEOUT_MS = 100;
    private static final int LOCAL_PAGE_SIZE = 15;

    private Terminal terminal;
    private LineReader lineReader;
    private boolean running = true;
    private final MusicPlayerManager playerManager;

    public ZinnTerminalUI(MusicPlayerManager playerManager) {
        this.playerManager = playerManager;
        try {
            this.terminal = TerminalBuilder.builder()
                    .system(true)
                    .encoding(StandardCharsets.UTF_8)
                    .build();
            DefaultParser parser = new DefaultParser();
            // En Windows las rutas usan '\'; desactivar escapes evita que JLine los elimine.
            parser.setEscapeChars(new char[0]);
            parser.setQuoteChars(new char[0]);
            this.lineReader = LineReaderBuilder.builder()
                    .terminal(terminal)
                    .parser(parser)
                    .build();
        } catch (IOException e) {
            System.err.println("Error al inicializar JLine: " + e.getMessage());
        }
    }

    public void start() {
        if (lineReader == null) {
            System.err.println("❌ No se pudo inicializar la terminal interactiva.");
            return;
        }

        while (running) {
            clearScreen();
            printHeader();
            printLine("  Fuente actual: " + sourceLabel(playerManager.getDefaultSearchSource()));
            if (playerManager.getDefaultSearchSource() != SearchSource.LOCAL) {
                printLine("  Tip: escribe 'local <canción>' para buscar en tu carpeta local (o 'local' para listar).");
            }
            printLine("");

            String promptText = playerManager.getDefaultSearchSource() == SearchSource.LOCAL
                    ? "🎵 Buscar en música local (Enter='*' / 'ajustes' / 'exit'): "
                    : "🎵 Buscar canción ('local' / 'ajustes' / 'exit'): ";
            String query;
            try {
                query = lineReader.readLine(promptText).trim();
            } catch (EndOfFileException | UserInterruptException e) {
                running = false;
                playerManager.stop();
                break;
            }

            if (query.equalsIgnoreCase("exit")) {
                running = false;
                playerManager.stop();
                printLine("¡Gracias por usar Zinn Terminal Player!");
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
    }

    private void showSettings() {
        clearScreen();
        printHeader();
        printLine("======================= AJUSTES =======================");
        printLine("  1) Fuente predeterminada: " + sourceLabel(playerManager.getDefaultSearchSource()));
        printLine("  2) Iniciar sesión en YouTube (OAuth2): " + oauthStatusLabel());
        printLine("  3) Carpeta local de música: " + localDirLabel());
        printLine("  4) Volver al menú principal");
        printLine("-------------------------------------------------------");
        printLine("  yt-dlp: " + ytDlpStatusLabel());
        printLine("=======================================================");

        String option = readPrompt("👉 Elige una opción: ");
        if (option == null || option.isEmpty() || "0".equals(option) || "4".equals(option)) {
            return;
        }

        switch (option) {
            case "1" -> changeSearchSource();
            case "2" -> showOauthLogin();
            case "3" -> changeLocalMusicDir();
            default -> {
                printLine("⚠️ Opción inválida.");
                pause(1000);
            }
        }
    }

    private void changeSearchSource() {
        printLine("");
        printLine("  [1] YouTube Music (recomendado)");
        printLine("  [2] YouTube (videos)");
        printLine("  [3] YouTube (yt-dlp)" + (playerManager.isYtDlpAvailable() ? "" : "  ⚠️ no disponible"));
        printLine("  [4] Música local" + (playerManager.isLocalMusicConfigured() ? "" : "  ⚠️ sin carpeta configurada"));
        printLine("  [5] SoundCloud (experimental)");
        printLine("  [0] Cancelar");

        String choice = readPrompt("👉 Selecciona la fuente: ");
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
        printLine("");
        printLine("Carpeta local actual: " + localDirLabel());
        String input = readPrompt("👉 Ruta de la carpeta de música (Enter para cancelar, '-' para quitarla): ");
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

        printLine("");
        printLine("🔎 Buscando en " + sourceLabel(source) + ": \"" + query + "\"...");

        List<AudioTrack> results;
        try {
            results = playerManager.searchTracks(query, source);
        } catch (RuntimeException e) {
            log.error("Error al buscar en {}", sourceLabel(source), e);
            results = List.of();
        }

        String notice = playerManager.getLastSearchNotice();
        if (notice != null && !notice.isBlank()) {
            printLine("ℹ️ " + notice);
        }

        if (results.isEmpty()) {
            String searchError = playerManager.getLastSearchError();
            printLine("❌ " + (searchError != null && !searchError.isBlank()
                    ? searchError
                    : "No se encontraron resultados o hubo un error al cargar."));
            handleSearchFailure(query, source);
            return;
        }

        printSearchResults(results);
        int selectedIndex = promptTrackSelection(results);
        if (selectedIndex < 0) {
            printLine("↩️ Búsqueda cancelada.");
            pause(800);
            return;
        }

        AudioTrack selectedTrack = results.get(selectedIndex);
        printLine("▶️ Cargando: " + selectedTrack.getInfo().title + "...");
        playerManager.playTrack(selectedTrack);
        startPlayerUI();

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
            printLine("");
            printLine("🔎 Buscando en " + sourceLabel(SearchSource.LOCAL) + ": \""
                    + ("*".equals(query) ? "toda la biblioteca" : query) + "\"...");

            List<LocalAudioEntry> entries;
            try {
                entries = playerManager.searchLocalEntries(query);
            } catch (RuntimeException e) {
                log.error("Error al buscar en la música local", e);
                entries = List.of();
            }

            if (entries.isEmpty()) {
                String searchError = playerManager.getLastSearchError();
                printLine("❌ " + (searchError != null && !searchError.isBlank()
                        ? searchError
                        : "No se encontraron archivos locales."));
                String retry = readPrompt("👉 Nuevo filtro local (Enter para volver al menú): ");
                if (retry == null || retry.isBlank()) {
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
            printLocalPage(entries, page, totalPages);

            String selection = readPrompt("👉 Elige el número (1-" + entries.size()
                    + ") o una opción [N/P/B/0]: ");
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

    private void printLocalPage(List<LocalAudioEntry> entries, int page, int totalPages) {
        int from = page * LOCAL_PAGE_SIZE;
        int to = Math.min(from + LOCAL_PAGE_SIZE, entries.size());

        printLine("");
        printLine("========== RESULTADOS LOCALES (" + (from + 1) + "–" + to + " de " + entries.size()
                + " · Página " + (page + 1) + "/" + totalPages + ") ==========");
        for (int i = from; i < to; i++) {
            LocalAudioEntry entry = entries.get(i);
            String artist = entry.displayArtist().isBlank() ? "Desconocido" : entry.displayArtist();
            printLine(String.format(Locale.ROOT, "  [%d] %s - %s", i + 1, entry.displayTitle(), artist));
        }
        printLine("--------------------------------------------------------");
        printLine("  [N]/[+] Página siguiente      [P]/[-] Página anterior");
        printLine("  [B] Nueva búsqueda / filtrar  [0]/[Q] Cancelar");
        printLine("========================================================");
        printLine("");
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

    private String readPrompt(String prompt) {
        try {
            return lineReader.readLine(prompt).trim();
        } catch (EndOfFileException | UserInterruptException e) {
            return null;
        }
    }

    private void pause(long milliseconds) {
        try {
            Thread.sleep(milliseconds);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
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

    private void printSearchResults(List<AudioTrack> results) {
        printLine("");
        printLine("================ RESULTADOS DE BÚSQUEDA ================");
        for (int i = 0; i < results.size(); i++) {
            AudioTrack track = results.get(i);
            printLine(String.format(Locale.ROOT, "  [%d] %s - %s (%s)",
                    i + 1,
                    track.getInfo().title,
                    track.getInfo().author,
                    formatTime(track.getDuration())));
        }
        printLine("  [0] ❌ Cancelar y volver a buscar");
        printLine("========================================================");
        printLine("");
    }

    private int promptTrackSelection(List<AudioTrack> results) {
        while (true) {
            String selection;
            try {
                selection = lineReader.readLine(
                        "👉 Elige el número de la canción (0-" + results.size() + "): ").trim();
            } catch (EndOfFileException | UserInterruptException e) {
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
        Attributes previousAttributes = terminal.enterRawMode();
        NonBlockingReader reader = terminal.reader();

        boolean inPlayback = true;
        boolean userStoppedPlayback = false;

        try {
            clearScreen();
            terminal.writer().print("\033[?25l"); // Ocultar el cursor durante la reproducción
            terminal.writer().flush();

            while (inPlayback && playerManager.isPlaying()) {
                if (playerManager.getLastPlaybackError() != null) {
                    break;
                }

                homeCursor();
                printHeader();

                String title = playerManager.getCurrentTitle();
                String artist = playerManager.getCurrentArtist();
                boolean paused = playerManager.isPaused();
                String progress = formatTime(playerManager.getCurrentPosition()) + " / " + formatTime(playerManager.getTotalDuration());

                printLine("============================================================");
                printLine("  🎵 REPRODUCIENDO: " + (title != null ? title : "Cargando..."));
                printLine("  👤 ARTISTA:       " + (artist != null ? artist : "Desconocido"));
                printLine("  ⏱️  PROGRESO:      [" + progress + "]");
                printLine("  ESTADO:         " + (paused ? "⏸️ [ PAUSADO ]" : "▶️ [ REPRODUCIENDO ]"));
                long lyricOffsetMs = playerManager.getLyricOffsetMs();
                if (lyricOffsetMs != 0L) {
                    printLine("  🎚️ SINCRONÍA:     " + formatLyricOffset(lyricOffsetMs));
                }
                printLine("============================================================");
                printLine("");

                String currentLyric = playerManager.getCurrentLyric();
                LyricStatus lyricStatus = playerManager.getLyricStatus();
                if (lyricStatus == LyricStatus.LOADING) {
                    printLine("      [ Buscando letras sincronizadas en LRCLIB... ]");
                } else if (currentLyric == null || currentLyric.isEmpty()) {
                    if (lyricStatus == LyricStatus.UNSYNCED) {
                        printLine("      [ Letras encontradas, pero sin sincronizar ]");
                    } else {
                        printLine("      [ AVISO: Letras no encontradas en la base de datos ]");
                    }
                } else {
                    printLine("      " + currentLyric.toUpperCase());
                }

                printLine("");
                printLine("============================================================");
                printLine("  [Espacio/P] Play/Pausa | [Flechas] -10s/+10s | [N/>] Siguiente");
                printLine("  [R/<] Reiniciar        | [-/+] Letra ±0.5s ([0] Reset) | [Q/ESC] Menú");
                clearBelowCursor();

                int key = reader.read(300);

                if (key == -1) { // Fin de la entrada (EOF)
                    inPlayback = false;
                    userStoppedPlayback = true;
                    playerManager.stop();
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
            terminal.writer().print("\033[?25h"); // Mostrar el cursor de nuevo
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
            clearScreen();
            printLine("❌ " + playbackError);
            printLine("");
            try { Thread.sleep(3000); } catch (InterruptedException ignored) {}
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

    private void printLine(String text) {
        if (terminal != null) {
            // \033[K limpia restos de líneas anteriores y CRLF devuelve el carro en modo raw.
            terminal.writer().print(text);
            terminal.writer().print("\033[K\r\n");
            terminal.writer().flush();
        } else {
            System.out.println(text);
        }
    }

    private void clearScreen() {
        if (terminal != null) {
            // \033[H lleva el cursor al inicio y \033[2J limpia toda la pantalla
            terminal.writer().print("\033[H\033[2J");
            terminal.writer().flush();
        } else {
            System.out.print("\033[H\033[2J");
            System.out.flush();
        }
    }

    private void homeCursor() {
        if (terminal != null) {
            terminal.writer().print("\033[H");
            terminal.writer().flush();
        }
    }

    private void clearBelowCursor() {
        if (terminal != null) {
            // Limpia desde la posición actual hasta el final de la pantalla
            terminal.writer().print("\033[J");
            terminal.writer().flush();
        }
    }

    private void printHeader() {
        printLine("███████╗██╗███╗   ██╗███╗   ██╗");
        printLine("╚══███╔╝██║████╗  ██║████╗  ██║");
        printLine("  ███╔╝ ██║██╔██╗ ██║██╔██╗ ██║");
        printLine(" ███╔╝  ██║██║╚██╗██║██║╚██╗██║");
        printLine("███████╗██║██║ ╚████║██║ ╚████║");
        printLine("╚══════╝╚═╝╚═╝  ╚═══╝╚═╝  ╚═══╝ v1.0");
        printLine("");
    }

    private String formatLyricOffset(long offsetMs) {
        String sign = offsetMs > 0 ? "+" : "-";
        double seconds = Math.abs(offsetMs) / 1000.0;
        String direction = offsetMs > 0 ? "letra adelantada" : "letra atrasada";
        return String.format(Locale.ROOT, "%s%.1fs (%s)", sign, seconds, direction);
    }

    private String formatTime(long milliseconds) {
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
}
