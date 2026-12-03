# Zinn Terminal Player — Agent Guidelines

## Overview
Terminal-based music player (TUI) built in Java with Maven, Lavaplayer (including the Lavalink YouTube source), JLine 3, and LRCLIB for synchronized lyrics.

## Architecture & Conventions
- Keep audio playback, search, seek controls, and lyrics synchronization in `org.zinn.core` (e.g., `MusicPlayerManager`, `AudioOutput`, `LyricSynchronizer`) and terminal rendering/input handling in `org.zinn.ui` (e.g., `ZinnTerminalUI`).
- Keep external service clients (LRCLIB, YouTube) in `org.zinn.api` (e.g., `LrcLibClient`) and shared data models / LRC parsing in `org.zinn.model` (e.g., `LyricParser`, `TrackMetadata`).
- Write all internal code identifiers (classes, methods, variables, packages, and technical symbols) in **English**.
- Keep all user-facing TUI strings, prompts, and `README.md` documentation in **Spanish**.
- Do not rewrite the project in another language or switch away from Maven unless explicitly requested.

## Terminal & Input Rules
- The app targets a real external terminal (PowerShell, Windows Terminal, bash/zsh), not IDE embedded consoles.
- When using JLine 3 raw mode and ANSI escape sequences, prefer `terminal.writer()` over `System.out` to avoid newline, cursor, and buffer issues.
- Parse multi-byte arrow-key escape sequences (`ESC` + `[` or `O` + `C`/`D`) cleanly and distinguish them from a standalone `ESC` press so leftover characters (`oc`/`od`) do not leak into subsequent prompts.
- Force UTF-8 in JLine with `TerminalBuilder.encoding(StandardCharsets.UTF_8)`. On Windows PowerShell, run `chcp 65001` and `[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new()` before launching so accents, emoji, and box-drawing render correctly.
- Never write SLF4J or `System.err` logs to the console while raw mode is active. Route them to `zinn.log` (gitignored) and keep the TUI clean.
- Playback failures must be captured with a Lavaplayer `AudioEventAdapter` (`onTrackException` / `onTrackStuck`) and shown as a short Spanish message in the TUI; the full exception belongs only in `zinn.log`.
- Expose an `Ajustes` entry in the Spanish TUI to choose the default search source (`YouTube` or `SoundCloud`). Persist the choice in a local gitignored `zinn-settings.properties`. When YouTube reports a login/bot block, offer a SoundCloud search fallback with a clear Spanish notice.

## Confirmation & Safety Rules
- Ask for explicit confirmation before running destructive or external actions, including `git push`, force pushes, hard resets, deleting files, or making broad architectural changes.
- Do not add new dependencies or alter `pom.xml` unless needed for the active task and approved or clearly scoped.
- Present a concise summary of changes and ask before marking a milestone complete or moving to the next one.

## Git & GitHub Hygiene
- Never stage or commit build outputs (`target/`), compiled `.jar` artifacts, temporary files, secrets/credentials, or local IDE artifacts unless explicitly requested.
- Ensure `.gitignore` properly excludes Maven build artifacts and local environment files before preparing commits for GitHub.
- Keep changes scoped to a single logical task or milestone.

## Build & Execution
- Run the app in a real terminal with `mvn compile exec:exec`. The POM launches a separate JVM with `inheritIo`, UTF-8 flags, and the project runtime classpath; `exec:java` is not the supported path for the TUI.
- `mvn clean package` builds the runnable fat JAR at `target/ZinnMusicPlayer-1.0-SNAPSHOT.jar`; run it with `java -Dfile.encoding=UTF-8 -jar target/ZinnMusicPlayer-1.0-SNAPSHOT.jar`.
- Runtime logs go to `zinn.log`, not the console. Keep the console reserved for the TUI.
- YouTube playback uses a commit-pinned `dev.lavalink.youtube:common` snapshot from `maven.lavalink.dev/snapshots` because release 1.18.2 fails with every client. Client order is `Ios` (the only one that currently yields formats), `AndroidVr`, `TvHtml5Simply`, `WebEmbedded`, and `Tv` (OAuth-capable). Never print the full `AllClientsFailedException` to the console.
- Optional direct playback fallback: `YtDlpAudioResolver` runs the external `yt-dlp` executable (override path with `ZINN_YTDLP_PATH`) and plays the resolved URL through `HttpAudioSourceManager`. yt-dlp is never bundled; if it is missing, the TUI shows a clear Spanish warning.
- Optional YouTube OAuth: set `ZINN_YT_REFRESH_TOKEN` (legacy alias `ZINN_YOUTUBE_OAUTH_REFRESH_TOKEN`) in the environment, never in the repo or `pom.xml`. A token is applied automatically with `useOauth2(token, true)` at startup; an invalid or expired token logs a warning and falls back to the non-OAuth path instead of aborting.
- The `Ajustes` screen offers `Iniciar sesión en YouTube (OAuth2)`: with no token it calls `useOauth2(null, false)`, and the TUI explains in Spanish that the device URL/code and the resulting refresh token appear in `zinn.log`. Missing/unavailable/failing `useOauth2` is reported in Spanish without crashing. Never print or store real tokens in source control.
- SoundCloud is registered explicitly with Lavaplayer's `SoundCloudAudioSourceManager` (preview tracks filtered out); `zinn-settings.properties` only stores the chosen source, never credentials. With lavaplayer 2.2.7 its search still fails because SoundCloud now returns HLS `audio/mp4` (fMP4/AAC) or `audio/mpegurl` transcodings unsupported by `DefaultSoundCloudFormatHandler`; the MP3 HLS lookup returns 404. Do not add a custom fMP4/AAC decoder without an explicit request.
- Do not lower `dev.lavalink.youtube` logging to `debug`: the library can print tokens at that level.
- Verify compilation with Maven after edits and clearly note any steps that require manual testing in an external terminal.