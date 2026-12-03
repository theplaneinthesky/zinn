# Zinn

```text
███████╗██╗███╗   ██╗███╗   ██╗
╚══███╔╝██║████╗  ██║████╗  ██║
  ███╔╝ ██║██╔██╗ ██║██╔██╗ ██║
 ███╔╝  ██║██║╚██╗██║██║╚██╗██║
███████╗██║██║ ╚████║██║ ╚████║
╚══════╝╚═╝╚═╝  ╚═══╝╚═╝  ╚═══╝
```

Reproductor de música interactivo para terminal escrito en **Java 17** con **Maven**, **Lavaplayer** y **JLine 3**, con letras sincronizadas en tiempo real desde **LRCLIB**.

---

## Características

- **Fuentes de audio flexibles**:
  - **YouTube Music** (`ytmsearch:`, predeterminada): pistas oficiales de estudio sin requerir cuenta ni suscripción, con metadatos limpios.
  - **YouTube (videos)** (`ytsearch:`): respaldo automático y opción seleccionable desde `Ajustes`.
  - **Música local**: escaneo de tu carpeta de música (por defecto `Downloads` / `Descargas`), paginación, filtrado y reproducción directa pegando rutas de archivos (`.mp3`, `.flac`, `.wav`, `.ogg`, `.m4a`, `.opus`, `.aac`).
  - **Respaldo opcional con `yt-dlp`**: si tienes `yt-dlp` instalado, actúa como motor alternativo o respaldo automático ante bloqueos de YouTube.
- **Letras sincronizadas con LRCLIB**:
  - Limpieza automática de ruido en títulos y canales (español e inglés) + búsqueda flexible con puntuación de candidatos (`/api/get` y `/api/search`).
  - **Ajuste rápido de sincronización en vivo** (`±0.5s`) con persistencia local por canción en `zinn-offsets.properties`.
- **Interfaz de terminal limpia**:
  - TUI interactiva en español con JLine 3 en modo *raw*.
  - Todos los logs técnicos se escriben en `zinn.log` para mantener la terminal limpia.

---

## Requisitos

- **Java 17** o superior
- **Maven 3.8+**
- Terminal externa interactiva (Windows Terminal, PowerShell, etc.)
- *(Opcional)* [`yt-dlp`](https://github.com/yt-dlp/yt-dlp) en el `PATH` o mediante `ZINN_YTDLP_PATH`

---

## Cómo ejecutar

### En Windows (PowerShell / Windows Terminal)

Activa UTF-8 en la consola antes de arrancar para ver correctamente los bordes Unicode y acentos:

```powershell
chcp 65001
[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new()
mvn clean compile exec:exec
```

### En Linux / macOS

```bash
mvn clean compile exec:exec
```

### Ejecutar como JAR empaquetado (Fat JAR)

```powershell
mvn clean package
java -Dfile.encoding=UTF-8 -jar target/ZinnMusicPlayer-1.0-SNAPSHOT.jar
```

---

## Controles

### Menú principal
- Escribe el nombre de una canción para buscar en la fuente activa (`YouTube Music` por defecto).
- `local` — lista tu carpeta local de música (con paginación `[N]`/`[P]` y filtro `[B]`).
- `local <texto>` — busca directamente en tu carpeta local.
- `ajustes` — cambia la fuente predeterminada, configura la carpeta local o inicia el flujo OAuth2 opcional de YouTube.
- `exit` — sale de la aplicación.

### Durante la reproducción
| Tecla | Acción |
| --- | --- |
| `Espacio` / `P` | Play / Pausa |
| `←` / `→` | Retroceder / Adelantar 10 s |
| `R` / `<` | Reiniciar canción |
| `-` / `[` | Atrasar letra 0.5 s |
| `+` / `=` / `]` | Adelantar letra 0.5 s |
| `0` | Restablecer sincronización de letra (`0.0s`) |
| `N` / `>` | Detener pista actual |
| `Q` / `ESC` | Volver al menú principal |

---

## Configuración opcional (Variables de entorno)

| Variable | Uso |
| --- | --- |
| `ZINN_YTDLP_PATH` | Ruta personalizada al ejecutable `yt-dlp` |
| `ZINN_YTDLP_COOKIES_FROM_BROWSER` | Navegador del que `yt-dlp` lee cookies (ej. `chrome`, `firefox`, `edge`) |
| `ZINN_YT_REFRESH_TOKEN` | Refresh token OAuth2 opcional para pistas restringidas de YouTube *(usar cuenta secundaria y nunca subir el token al repo)* |

Los ajustes locales y logs se guardan fuera de Git en `zinn-settings.properties`, `zinn-offsets.properties` y `zinn.log`.

---

## Estructura del proyecto

```text
src/main/java/org/zinn/
├── Main.java               # Punto de entrada
├── api/                    # Cliente LRCLIB (HTTP + scoring)
├── core/                   # Motor Lavaplayer, audio PCM, yt-dlp, biblioteca local y sincronizador
├── model/                  # Limpieza de metadatos y parser LRC
└── ui/                     # Interfaz interactiva de terminal (JLine 3)
```
