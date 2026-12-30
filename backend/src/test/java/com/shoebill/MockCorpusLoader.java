package com.shoebill;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Loads an optional external mock-answer corpus (e.g., extracted & redacted local Codex replies
 * produced by scripts/extract_codex_corpus.py) for large-scale API-key simulation tests.
 *
 * Configured via:
 *   -Dshoebill.sim.corpus=/path/to/codex_replies.jsonl   (or env SHOEBILL_SIM_CORPUS)
 *   -Dshoebill.sim.keyCount=50                           (optional user API key count)
 *   -Dshoebill.sim.providerKeyCount=12                   (optional upstream provider key count)
 */
public final class MockCorpusLoader {

    public static final String CORPUS_PROP = "shoebill.sim.corpus";
    public static final String CORPUS_ENV = "SHOEBILL_SIM_CORPUS";
    public static final String KEY_COUNT_PROP = "shoebill.sim.keyCount";
    public static final String PROVIDER_KEY_COUNT_PROP = "shoebill.sim.providerKeyCount";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private MockCorpusLoader() {
    }

    public static int resolveIntProp(String propName, int defaultValue, int minValue, int maxValue) {
        String raw = System.getProperty(propName);
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        int parsed = Integer.parseInt(raw.trim());
        if (parsed < minValue || parsed > maxValue) {
            throw new IllegalArgumentException(
                    propName + " must be between " + minValue + " and " + maxValue + ", got " + parsed
            );
        }
        return parsed;
    }

    public static Optional<List<String>> loadConfiguredCorpus() throws IOException {
        String configured = System.getProperty(CORPUS_PROP);
        if (configured == null || configured.isBlank()) {
            configured = System.getenv(CORPUS_ENV);
        }
        if (configured == null || configured.isBlank()) {
            return Optional.empty();
        }
        Path path = Path.of(configured.trim()).toAbsolutePath().normalize();
        if (!Files.isRegularFile(path)) {
            throw new IllegalArgumentException("Configured corpus file does not exist: " + path);
        }
        List<String> replies = loadFromPath(path);
        if (replies.isEmpty()) {
            throw new IllegalArgumentException("Configured corpus file contains 0 usable replies: " + path);
        }
        return Optional.of(replies);
    }

    public static List<String> loadFromPath(Path path) throws IOException {
        String raw = Files.readString(path, StandardCharsets.UTF_8).trim();
        if (raw.isEmpty()) {
            return List.of();
        }
        List<String> replies = new ArrayList<>();
        if (raw.startsWith("[")) {
            JsonNode arr = MAPPER.readTree(raw);
            if (arr.isArray()) {
                for (JsonNode item : arr) {
                    String text = extractText(item);
                    if (text != null && !text.isBlank()) {
                        replies.add(text);
                    }
                }
            }
            return List.copyOf(replies);
        }

        for (String line : raw.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (trimmed.startsWith("{")) {
                try {
                    JsonNode node = MAPPER.readTree(trimmed);
                    String text = extractText(node);
                    if (text != null && !text.isBlank()) {
                        replies.add(text);
                    }
                    continue;
                } catch (Exception ignored) {
                    // Fall through to plain line text if not valid JSON
                }
            }
            replies.add(trimmed);
        }
        return List.copyOf(replies);
    }

    /**
     * Splits text into UTF-16 surrogate-safe SSE chunks (preserving emojis & multi-byte Unicode).
     */
    public static List<String> splitSurrogateSafeChunks(String text, int targetChunks) {
        if (text == null || text.isEmpty()) {
            return List.of("");
        }
        int chunks = Math.max(1, targetChunks);
        int len = text.length();
        int step = Math.max(1, (len + chunks - 1) / chunks);
        List<String> result = new ArrayList<>();
        int start = 0;
        while (start < len) {
            int end = Math.min(len, start + step);
            if (end < len && Character.isHighSurrogate(text.charAt(end - 1))) {
                end++;
            }
            result.add(text.substring(start, end));
            start = end;
        }
        return result;
    }

    private static String extractText(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isTextual()) {
            return node.asText().trim();
        }
        if (node.isObject()) {
            for (String field : List.of("reply", "answer", "text", "content", "message")) {
                JsonNode f = node.get(field);
                if (f != null && f.isTextual() && !f.asText().isBlank()) {
                    return f.asText().trim();
                }
            }
        }
        return null;
    }
}
