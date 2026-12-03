package org.zinn.model;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Metadatos originales de una pista más una lista ordenada de consultas candidatas
 * para buscar letras. El modelo es inmutable: se construye una vez con
 * {@link #from(String, String, long)} y no cambia después.
 */
public final class TrackMetadata {

    private static final Pattern TRACK_NUMBER_PREFIX =
            Pattern.compile("^\\s*\\d{1,3}\\s*[-.)]\\s*");
    private static final Pattern BRACKET_BLOCK =
            Pattern.compile("[(\\[【{]([^)\\]】}]*)[)\\]】}]");
    private static final Pattern TAIL_SEPARATOR = Pattern.compile("\\s*(?:\\||｜|//).*$");
    private static final Pattern BPM_SUFFIX = Pattern.compile(
            "(?i)\\s*[-–—]?\\s*\\b\\d{1,3}(?:\\s+\\d{1,3})?\\s*(?:bpm|kbps)\\b.*$");
    private static final Pattern KEY_SUFFIX = Pattern.compile(
            "(?i)\\s*[-–—]\\s*[A-G](?:#|b)?\\s*(?:maj|min|major|minor)\\b\\.?\\s*$");
    private static final Pattern INLINE_COLLABORATOR = Pattern.compile(
            "(?i)\\s+(?:ft\\.?|feat\\.?|featuring)\\s+.+$");
    private static final Pattern TRAILING_CHANNEL_WORD = Pattern.compile(
            "(?i)\\s*[-\u2013\u2014]?\\s*(?:official|music|channel|records|tv|topic"
                    + "|oficial|discos|entertainment)\\s*$");
    private static final Pattern VEVO_SUFFIX = Pattern.compile("(?i)\\s*vevo\\s*$");
    // Comillas tipográficas, angulares o simples que a veces envuelven el título completo
    // o uno de los segmentos de «Artista - Título».
    private static final Pattern WRAPPING_QUOTES = Pattern.compile("^[\\s“”\"«»]+|[\\s“”\"«»]+$");

    private static final Set<String> NOISE_KEYWORDS = Set.of(
            "official", "video", "music video", "lyric", "lyrics", "letra", "audio",
            "visualizer", "visualiser", "hd", "4k", "hq", "remaster", "remastered",
            "live", "en vivo", "acoustic", "acustico", "version", "edit", "radio edit",
            "vocals", "vocals only", "acapella", "instrumental", "karaoke", "sped up",
            "slowed", "reverb", "nightcore", "bass boosted", "prod", "ft.", "feat.",
            "featuring", "with", "con letra", "sub espanol", "subtitulada", "free",
            "free for profit", "type beat", "sold",
            // Ruido habitual en YouTube en español.
            "videoclip", "video oficial", "oficial", "cover", "en directo", "directo",
            "acustica", "version acustica", "audio oficial", "tema oficial"
    );

    private static final Set<String> GENERIC_ARTISTS = Set.of(
            "desconocido", "unknown", "unknown artist", "artista desconocido",
            "various artists", "varios artistas", "lyrics", "vocals", "recordlayers",
            "record layers", "topic", "music", "musica", "audio"
    );

    private final String rawTitle;
    private final String rawArtist;
    private final long durationSeconds;
    private final List<SearchCandidate> candidates;

    private TrackMetadata(String rawTitle, String rawArtist, long durationSeconds, List<SearchCandidate> candidates) {
        this.rawTitle = rawTitle;
        this.rawArtist = rawArtist;
        this.durationSeconds = durationSeconds;
        this.candidates = List.copyOf(candidates);
    }

    public static TrackMetadata from(String rawTitle, String rawArtist, long durationSeconds) {
        String cleanedTitle = cleanTitle(rawTitle);
        String cleanedArtist = cleanArtist(rawArtist);
        List<SearchCandidate> candidates = buildCandidates(cleanedTitle, cleanedArtist);
        return new TrackMetadata(rawTitle == null ? "" : rawTitle, rawArtist == null ? "" : rawArtist,
                durationSeconds, candidates);
    }

    public static TrackMetadata from(String rawTitle, String rawArtist) {
        return from(rawTitle, rawArtist, 0);
    }

    public String rawTitle() {
        return rawTitle;
    }

    public String rawArtist() {
        return rawArtist;
    }

    public long durationSeconds() {
        return durationSeconds;
    }

    public List<SearchCandidate> candidates() {
        return candidates;
    }

    public SearchCandidate primaryCandidate() {
        return candidates.isEmpty() ? null : candidates.get(0);
    }

    private static List<SearchCandidate> buildCandidates(String cleanedTitle, String cleanedArtist) {
        List<SearchCandidate> candidates = new ArrayList<>();
        if (cleanedTitle.isBlank()) {
            return candidates;
        }

        int separatorIndex = artistTitleSeparatorIndex(cleanedTitle);
        String titleFromSplit = null;
        String artistFromSplit = null;
        if (separatorIndex > 0) {
            int separatorLength = artistTitleSeparatorLength(cleanedTitle, separatorIndex);
            artistFromSplit = stripWrappingQuotes(cleanedTitle.substring(0, separatorIndex));
            titleFromSplit = stripWrappingQuotes(cleanedTitle.substring(separatorIndex + separatorLength));
            if (!artistFromSplit.isEmpty() && !titleFromSplit.isEmpty()) {
                addIfNew(candidates, new SearchCandidate(titleFromSplit, artistFromSplit));
            }
        }

        addIfNew(candidates, new SearchCandidate(cleanedTitle, cleanedArtist));

        if (titleFromSplit != null) {
            // Algunos títulos usan «Título — Artista» en lugar de «Artista - Título».
            // Se conserva como candidato extra para no depender del orden del guion.
            addIfNew(candidates, new SearchCandidate(artistFromSplit, titleFromSplit));
            addIfNew(candidates, new SearchCandidate(
                    removeCollaborators(titleFromSplit), removeCollaborators(artistFromSplit)));
        }
        addIfNew(candidates, new SearchCandidate(
                removeCollaborators(cleanedTitle), removeCollaborators(cleanedArtist)));

        return candidates;
    }

    private static void addIfNew(List<SearchCandidate> candidates, SearchCandidate candidate) {
        if (candidate.isEmpty()) {
            return;
        }
        if (!candidates.contains(candidate)) {
            candidates.add(candidate);
        }
    }

    private static int artistTitleSeparatorIndex(String text) {
        int best = -1;
        for (String separator : new String[] { " - ", " \u2013 ", " \u2014 " }) {
            int index = text.indexOf(separator);
            if (index > 0 && (best < 0 || index < best)) {
                best = index;
            }
        }
        return best;
    }

    private static int artistTitleSeparatorLength(String text, int index) {
        for (String separator : new String[] { " - ", " \u2013 ", " \u2014 " }) {
            if (text.startsWith(separator, index)) {
                return separator.length();
            }
        }
        return 3;
    }

    static String cleanTitle(String rawTitle) {
        if (rawTitle == null) {
            return "";
        }
        String text = rawTitle;
        text = TRACK_NUMBER_PREFIX.matcher(text).replaceFirst("");
        text = removeNoiseBlocks(text);
        text = TAIL_SEPARATOR.matcher(text).replaceFirst("");
        text = BPM_SUFFIX.matcher(text).replaceFirst("");
        text = KEY_SUFFIX.matcher(text).replaceFirst("");
        text = text.replaceAll("^[\\s.\\-_|]+", "").replaceAll("[\\s.\\-_|]+$", "");
        return collapseSpaces(stripWrappingQuotes(text));
    }

    static String cleanArtist(String rawArtist) {
        if (rawArtist == null) {
            return "";
        }
        String text = removeAllBracketBlocks(rawArtist);
        text = VEVO_SUFFIX.matcher(text).replaceFirst("");
        for (int i = 0; i < 3; i++) {
            String previous = text;
            text = TRAILING_CHANNEL_WORD.matcher(text).replaceFirst("");
            if (previous.equals(text)) {
                break;
            }
        }
        text = text.replaceAll("^[\\s.\\-_|]+", "").replaceAll("[\\s.\\-_|]+$", "");
        text = collapseSpaces(stripWrappingQuotes(text));
        if (isGenericArtist(text)) {
            return "";
        }
        return text;
    }

    /** Quita comillas tipográficas o simples que envuelvan un título o un segmento. */
    private static String stripWrappingQuotes(String text) {
        if (text == null) {
            return "";
        }
        String stripped = WRAPPING_QUOTES.matcher(text).replaceAll("");
        return stripped.trim();
    }

    private static boolean isGenericArtist(String artist) {
        String normalized = normalizeForComparison(artist);
        return normalized.isBlank() || GENERIC_ARTISTS.contains(normalized);
    }

    private static String removeNoiseBlocks(String text) {
        Matcher matcher = BRACKET_BLOCK.matcher(text);
        StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            String replacement = containsNoise(matcher.group(1)) ? "" : matcher.group();
            matcher.appendReplacement(result, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(result);
        return result.toString();
    }

    private static String removeAllBracketBlocks(String text) {
        return BRACKET_BLOCK.matcher(text).replaceAll(" ");
    }

    private static boolean containsNoise(String block) {
        String normalized = normalizeForComparison(block);
        if (normalized.isBlank()) {
            return false;
        }
        for (String keyword : NOISE_KEYWORDS) {
            String normalizedKeyword = normalizeForComparison(keyword);
            if (normalizedKeyword.isBlank()) {
                continue;
            }
            if (Pattern.compile("(?<![a-z0-9])" + Pattern.quote(normalizedKeyword) + "(?![a-z0-9])")
                    .matcher(normalized).find()) {
                return true;
            }
        }
        return false;
    }

    private static String removeCollaborators(String text) {
        if (text == null) {
            return "";
        }
        return collapseSpaces(INLINE_COLLABORATOR.matcher(text).replaceFirst("")).trim();
    }

    private static String collapseSpaces(String text) {
        return text.replaceAll("\\s+", " ").trim();
    }

    static String normalizeForComparison(String text) {
        if (text == null) {
            return "";
        }
        String decomposed = Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFD);
        return decomposed.replaceAll("\\p{M}+", "")
                .replaceAll("[^a-z0-9]+", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }
}
