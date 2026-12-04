package org.zinn.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Descarga asíncrona y con caché ligera de carátulas remotas.
 *
 * <p>Usa {@link HttpClient} y {@link ImageIO}, ambos incluidos en Java 17. La
 * caché es una LRU pequeña en memoria para no volver a descargar la misma
 * portada al repetir una canción. Cualquier error (URL inválida, timeout,
 * formato no soportado) se registra solo en {@code zinn.log} y devuelve
 * {@code null}: la reproducción nunca se ve afectada.</p>
 */
public final class ArtworkClient {

    private static final Logger log = LoggerFactory.getLogger(ArtworkClient.class);

    /** Tamaño máximo aceptado para una carátula (5 MB). */
    public static final int MAX_BYTES = 5 * 1024 * 1024;
    /** Número de portadas que permanecen en memoria. */
    public static final int CACHE_ENTRIES = 16;

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(4);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);
    private static final String USER_AGENT = "ZinnTerminalPlayer/1.0";

    private final HttpClient httpClient;
    private final Map<String, BufferedImage> cache;

    public ArtworkClient() {
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        this.cache = new LinkedHashMap<>(CACHE_ENTRIES * 2, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, BufferedImage> eldest) {
                return size() > CACHE_ENTRIES;
            }
        };
    }

    /**
     * Descarga (o recupera de caché) la imagen indicada.
     *
     * @return la imagen en {@code TYPE_INT_RGB}, o {@code null} si la URL no es
     *         válida, la descarga falla o el formato no está soportado.
     */
    public BufferedImage fetch(String url) {
        return fetchInternal(url, false);
    }

    /**
     * Igual que {@link #fetch(String)} pero recorta al cuadrado central. Útil
     * para las miniaturas 16:9 de YouTube, que traen barras negras laterales.
     */
    public BufferedImage fetchSquare(String url) {
        return fetchInternal(url, true);
    }

    /** Verdadero si la URL usa un esquema HTTP o HTTPS válido. */
    public static boolean isValidUrl(String url) {
        String normalized = normalizeUrl(url);
        if (normalized == null) {
            return false;
        }
        try {
            URI uri = URI.create(normalized);
            return uri.getHost() != null;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** Vacía la caché en memoria (principalmente para pruebas). */
    public void clearCache() {
        synchronized (cache) {
            cache.clear();
        }
    }

    private BufferedImage fetchInternal(String url, boolean square) {
        String normalized = normalizeUrl(url);
        if (normalized == null) {
            return null;
        }
        String key = square ? normalized + "#square" : normalized;
        synchronized (cache) {
            BufferedImage cached = cache.get(key);
            if (cached != null) {
                return cached;
            }
        }

        BufferedImage downloaded = download(normalized);
        if (downloaded == null) {
            return null;
        }
        BufferedImage result = square ? cropCenteredSquare(downloaded) : downloaded;
        synchronized (cache) {
            cache.put(key, result);
        }
        return result;
    }

    private BufferedImage download(String url) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(REQUEST_TIMEOUT)
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "image/jpeg,image/png,image/gif,image/*;q=0.8")
                    .GET()
                    .build();

            HttpResponse<InputStream> response =
                    httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream body = response.body()) {
                int status = response.statusCode();
                if (status < 200 || status >= 300) {
                    log.warn("La portada {} respondió con estado HTTP {}.", url, status);
                    return null;
                }
                long declaredLength = response.headers()
                        .firstValueAsLong("content-length")
                        .orElse(-1L);
                if (declaredLength > MAX_BYTES) {
                    log.warn("La portada {} supera el límite de {} bytes.", url, MAX_BYTES);
                    return null;
                }
                byte[] data = body.readNBytes(MAX_BYTES + 1);
                if (data.length > MAX_BYTES) {
                    log.warn("La portada {} supera el límite de {} bytes.", url, MAX_BYTES);
                    return null;
                }
                if (data.length == 0) {
                    log.warn("La portada {} llegó vacía.", url);
                    return null;
                }
                BufferedImage image = ImageIO.read(new ByteArrayInputStream(data));
                if (image == null) {
                    log.warn("Formato de portada no soportado en {}.", url);
                    return null;
                }
                return toRgb(image);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (IOException | IllegalArgumentException e) {
            log.warn("No se pudo descargar la portada {}: {}", url, e.getMessage());
            return null;
        }
    }

    /**
     * Normaliza la URL: acepta {@code http(s)} y URLs protocol-relative
     * ({@code //host/...}) como las de algunos metadatos de YouTube.
     */
    private static String normalizeUrl(String url) {
        if (url == null) {
            return null;
        }
        String trimmed = url.trim();
        if (trimmed.startsWith("//")) {
            trimmed = "https:" + trimmed;
        }
        if (!(trimmed.regionMatches(true, 0, "http://", 0, 7)
                || trimmed.regionMatches(true, 0, "https://", 0, 8))) {
            return null;
        }
        return trimmed;
    }

    private static BufferedImage toRgb(BufferedImage image) {        if (image.getType() == BufferedImage.TYPE_INT_RGB) {
            return image;
        }
        BufferedImage rgb = new BufferedImage(
                Math.max(1, image.getWidth()), Math.max(1, image.getHeight()),
                BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = rgb.createGraphics();
        try {
            graphics.drawImage(image, 0, 0, null);
        } finally {
            graphics.dispose();
        }
        return rgb;
    }

    private static BufferedImage cropCenteredSquare(BufferedImage image) {
        BufferedImage trimmed = trimBlackBars(image);
        int width = trimmed.getWidth();
        int height = trimmed.getHeight();
        int size = Math.min(width, height);
        if (size <= 0) {
            return trimmed;
        }
        int left = (width - size) / 2;
        int top = (height - size) / 2;
        BufferedImage square = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = square.createGraphics();
        try {
            graphics.drawImage(trimmed, 0, 0, size, size, left, top, left + size, top + size, null);
        } finally {
            graphics.dispose();
        }
        return square;
    }

    /**
     * Recorta franjas exteriores casi negras (típicas de las miniaturas 4:3 de
     * YouTube {@code hqdefault.jpg}) limitando el recorte al 25% por borde para
     * no alterar portadas oscuras legítimas.
     */
    private static BufferedImage trimBlackBars(BufferedImage image) {
        int width = image.getWidth();
        int height = image.getHeight();
        if (width < 16 || height < 16) {
            return image;
        }
        int maxTrimY = height / 4;
        int maxTrimX = width / 4;

        int top = 0;
        while (top < maxTrimY && isDarkRow(image, top, width)) {
            top++;
        }
        int bottom = height - 1;
        while (bottom > height - 1 - maxTrimY && isDarkRow(image, bottom, width)) {
            bottom--;
        }
        int left = 0;
        while (left < maxTrimX && isDarkColumn(image, left, top, bottom)) {
            left++;
        }
        int right = width - 1;
        while (right > width - 1 - maxTrimX && isDarkColumn(image, right, top, bottom)) {
            right--;
        }

        int newWidth = right - left + 1;
        int newHeight = bottom - top + 1;
        if (newWidth < 8 || newHeight < 8 || (newWidth == width && newHeight == height)) {
            return image;
        }
        return image.getSubimage(left, top, newWidth, newHeight);
    }

    private static boolean isDarkRow(BufferedImage image, int y, int width) {
        int step = Math.max(1, width / 24);
        for (int x = 0; x < width; x += step) {
            if (!isNearBlack(image.getRGB(x, y))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isDarkColumn(BufferedImage image, int x, int top, int bottom) {
        int span = Math.max(1, bottom - top + 1);
        int step = Math.max(1, span / 24);
        for (int y = top; y <= bottom; y += step) {
            if (!isNearBlack(image.getRGB(x, y))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isNearBlack(int rgb) {
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;
        return r < 18 && g < 18 && b < 18;
    }
}
