package org.zinn.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.zinn.model.SearchCandidate;
import org.zinn.model.TrackMetadata;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Cliente único de LRCLIB. Consulta primero la coincidencia exacta
 * ({@code /api/get}) y después {@code /api/search} con varios candidatos,
 * puntuando título, artista, duración y disponibilidad de letras sincronizadas.
 */
public class LrcLibClient {

    private static final Logger log = LoggerFactory.getLogger(LrcLibClient.class);

    static final String BASE_URL = "https://lrclib.net/api";
    static final String USER_AGENT = "ZinnTerminalPlayer/1.0 (https://github.com/zinn)";
    static final int MAX_REQUESTS = 4;
    static final double MIN_TITLE_SIMILARITY = 0.55;

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    public LrcLibClient() {
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        this.objectMapper = new ObjectMapper();
    }

    /**
     * Busca letras para una pista usando la cascada de candidatos del modelo.
     * Devuelve null si LRCLIB no tiene nada aprovechable.
     */
    public LrcLibResult fetchLyrics(TrackMetadata metadata) {
        if (metadata == null || metadata.candidates().isEmpty()) {
            return null;
        }

        List<SearchCandidate> candidates = metadata.candidates();
        SearchCandidate primary = candidates.get(0);
        long durationSeconds = metadata.durationSeconds();
        RequestBudget budget = new RequestBudget(MAX_REQUESTS);
        RankedResult bestPlain = null;

        // Nivel 1: coincidencia exacta con título, artista y duración.
        if (primary.hasArtist() && durationSeconds > 0 && budget.tryConsume()) {
            LrcLibResult exact = toResult(getJson(buildGetUri(primary, durationSeconds)));
            if (exact != null && exact.hasSyncedLyrics()) {
                log.info("LRCLIB /api/get encontró letras sincronizadas: '{}' de '{}'.",
                        exact.matchedTrack(), exact.matchedArtist());
                return exact;
            }
            if (exact != null && exact.hasPlainLyrics()) {
                bestPlain = new RankedResult(exact, Double.POSITIVE_INFINITY);
            }
        }

        // Nivel 2: búsqueda estructurada por título y artista de cada candidato.
        // Se incluye el candidato con el orden invertido para títulos «Título — Artista».
        int structuredCandidates = Math.min(candidates.size(), 3);
        for (int i = 0; i < structuredCandidates && budget.hasRemaining(); i++) {
            SearchCandidate candidate = candidates.get(i);
            if (!budget.tryConsume()) {
                break;
            }
            JsonNode array = getJson(buildSearchUri(candidate));
            if (array == null || !array.isArray()) {
                continue;
            }

            LrcLibResult best = chooseBest(array, candidate, durationSeconds);
            if (best != null) {
                log.info("LRCLIB /api/search eligió '{}' de '{}' ({} s) para «{} - {}».",
                        best.matchedTrack(), best.matchedArtist(), best.matchedDurationSeconds(),
                        candidate.trackName(), candidate.artistName());
                return best;
            }
            RankedResult plain = chooseBestPlainRanked(array, candidate, durationSeconds);
            if (plain != null && (bestPlain == null || plain.score() > bestPlain.score())) {
                bestPlain = plain;
            }
        }

        // Nivel 3: consultas amplias como último recurso.
        if (budget.tryConsume()) {
            String broadQuery = primary.hasArtist()
                    ? primary.artistName() + " " + primary.trackName()
                    : primary.trackName();
            LrcLibResult broad = searchBroad(broadQuery, primary, durationSeconds);
            if (broad != null) {
                return broad;
            }
        }
        if (primary.hasArtist() && budget.tryConsume()) {
            LrcLibResult broad = searchBroad(primary.trackName(),
                    new SearchCandidate(primary.trackName(), ""), durationSeconds);
            if (broad != null) {
                return broad;
            }
        }

        if (bestPlain != null) {
            log.info("LRCLIB no tiene letras sincronizadas para «{}»; se conservan las letras planas.",
                    metadata.rawTitle());
            return bestPlain.result();
        }
        log.info("LRCLIB no encontró letras para «{}» / «{}».", metadata.rawTitle(), metadata.rawArtist());
        return null;
    }

    /** Compatibilidad con llamadas que solo tienen título, artista y duración. */
    public LrcLibResult fetchLyrics(String track, String artist, long durationSeconds) {
        return fetchLyrics(TrackMetadata.from(track, artist, durationSeconds));
    }

    private LrcLibResult searchBroad(String query, SearchCandidate candidate, long durationSeconds) {
        JsonNode array = getJson(buildQueryUri(query));
        if (array == null || !array.isArray()) {
            return null;
        }
        return chooseBest(array, candidate, durationSeconds);
    }

    /**
     * Elige el mejor resultado con letras sincronizadas. Devuelve null si ninguno
     * alcanza el umbral mínimo de similitud de título.
     */
    LrcLibResult chooseBest(JsonNode array, SearchCandidate candidate, long durationSeconds) {
        LrcLibResult best = null;
        double bestScore = Double.NEGATIVE_INFINITY;
        for (JsonNode item : array) {
            if (text(item, "syncedLyrics").isBlank()) {
                continue;
            }
            double score = score(item, candidate, durationSeconds);
            if (score < 0 || score <= bestScore) {
                continue;
            }
            bestScore = score;
            best = toResult(item);
        }
        if (best != null) {
            log.debug("LRCLIB: mejor puntuación {} para «{}» de «{}».",
                    String.format(Locale.ROOT, "%.3f", bestScore), best.matchedTrack(), best.matchedArtist());
        }
        return best;
    }

    /** Elige el mejor resultado que solo tenga letras planas (respaldo sin sincronía). */
    LrcLibResult chooseBestPlain(JsonNode array, SearchCandidate candidate, long durationSeconds) {
        RankedResult ranked = chooseBestPlainRanked(array, candidate, durationSeconds);
        return ranked == null ? null : ranked.result();
    }

    private RankedResult chooseBestPlainRanked(JsonNode array, SearchCandidate candidate, long durationSeconds) {
        LrcLibResult best = null;
        double bestScore = Double.NEGATIVE_INFINITY;
        for (JsonNode item : array) {
            if (!text(item, "syncedLyrics").isBlank() || text(item, "plainLyrics").isBlank()) {
                continue;
            }
            double score = score(item, candidate, durationSeconds);
            if (score < 0 || score <= bestScore) {
                continue;
            }
            bestScore = score;
            best = toResult(item);
        }
        return best == null ? null : new RankedResult(best, bestScore);
    }

    /**
     * Puntuación combinada de un resultado. Devuelve un valor negativo si el
     * resultado debe descartarse (instrumental o título poco parecido).
     */
    double score(JsonNode item, SearchCandidate candidate, long durationSeconds) {
        if (item == null || candidate == null || candidate.isEmpty()) {
            return -1;
        }
        if (item.path("instrumental").asBoolean(false)) {
            return -1;
        }

        double titleSimilarity = similarity(text(item, "trackName"), candidate.trackName());
        if (titleSimilarity < MIN_TITLE_SIMILARITY) {
            return -1;
        }

        double artistSimilarity = candidate.hasArtist()
                ? similarity(text(item, "artistName"), candidate.artistName())
                : 0.5;

        double score = (0.65 * titleSimilarity) + (0.25 * artistSimilarity);

        long matchedDuration = item.path("duration").asLong(0);
        if (durationSeconds > 0 && matchedDuration > 0) {
            long difference = Math.abs(durationSeconds - matchedDuration);
            if (difference <= 3) {
                score += 0.2;
            } else if (difference <= 10) {
                score += 0.1;
            } else if (difference > 20) {
                score -= Math.min(0.3, (difference - 20) * 0.01);
            }
        }

        if (!text(item, "syncedLyrics").isBlank()) {
            score += 0.1;
        }
        return score;
    }

    LrcLibResult toResult(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        String synced = text(node, "syncedLyrics");
        String plain = text(node, "plainLyrics");
        if (synced.isBlank() && plain.isBlank()) {
            return null;
        }
        return new LrcLibResult(
                synced.isBlank() ? null : synced,
                plain.isBlank() ? null : plain,
                text(node, "trackName"),
                text(node, "artistName"),
                optionalText(node, "albumName"),
                node.path("duration").asLong(0)
        );
    }

    private URI buildGetUri(SearchCandidate candidate, long durationSeconds) {
        return URI.create(BASE_URL + "/get?track_name=" + encode(candidate.trackName())
                + "&artist_name=" + encode(candidate.artistName())
                + "&duration=" + durationSeconds);
    }

    private URI buildSearchUri(SearchCandidate candidate) {
        if (candidate.hasArtist()) {
            return URI.create(BASE_URL + "/search?track_name=" + encode(candidate.trackName())
                    + "&artist_name=" + encode(candidate.artistName()));
        }
        return buildQueryUri(candidate.trackName());
    }

    private URI buildQueryUri(String query) {
        return URI.create(BASE_URL + "/search?q=" + encode(query));
    }

    private JsonNode getJson(URI uri) {
        try {
            HttpRequest request = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(6))
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() == 200) {
                return objectMapper.readTree(response.body());
            }
            if (response.statusCode() == 404) {
                return null;
            }
            log.warn("LRCLIB respondió HTTP {} para {}", response.statusCode(), uri.getPath());
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (IOException | RuntimeException e) {
            log.warn("No se pudo consultar LRCLIB: {}", e.getMessage());
            return null;
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? "" : value.asText("");
    }

    /**
     * Lee un campo opcional de texto normalizando vacíos y la cadena
     * {@code "null"} (que LRCLIB devuelve en algunos álbumes) a {@code null}.
     */
    private static String optionalText(JsonNode node, String field) {
        String value = text(node, field).trim();
        if (value.isEmpty() || "null".equalsIgnoreCase(value)) {
            return null;
        }
        return value;
    }

    static double similarity(String left, String right) {
        String first = normalizeForComparison(left);
        String second = normalizeForComparison(right);
        if (first.isBlank() || second.isBlank()) {
            return 0;
        }
        if (first.equals(second)) {
            return 1.0;
        }
        if (first.contains(second) || second.contains(first)) {
            double ratio = Math.min(first.length(), second.length())
                    / (double) Math.max(first.length(), second.length());
            return 0.7 + (0.25 * ratio);
        }

        Set<String> firstTokens = tokens(first);
        Set<String> secondTokens = tokens(second);
        if (firstTokens.isEmpty() || secondTokens.isEmpty()) {
            return 0;
        }
        Set<String> intersection = new HashSet<>(firstTokens);
        intersection.retainAll(secondTokens);
        Set<String> union = new HashSet<>(firstTokens);
        union.addAll(secondTokens);
        return intersection.size() / (double) union.size();
    }

    private static Set<String> tokens(String normalizedText) {
        Set<String> result = new HashSet<>();
        for (String token : normalizedText.split("\\s+")) {
            if (!token.isBlank()) {
                result.add(token);
            }
        }
        return result;
    }

    private static String normalizeForComparison(String text) {
        if (text == null) {
            return "";
        }
        String decomposed = Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFD);
        return decomposed.replaceAll("\\p{M}+", "")
                .replaceAll("[^a-z0-9]+", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }

    /** Resultado con su puntuación interna para comparar candidatos planos. */
    private record RankedResult(LrcLibResult result, double score) {
    }

    /** Pequeño contador para no superar el presupuesto de peticiones por canción. */
    private static final class RequestBudget {

        private int remaining;

        private RequestBudget(int remaining) {
            this.remaining = remaining;
        }

        private boolean hasRemaining() {
            return remaining > 0;
        }

        private boolean tryConsume() {
            if (remaining <= 0) {
                return false;
            }
            remaining--;
            return true;
        }
    }
}
