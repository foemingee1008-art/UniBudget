package my.unibudget.ai;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Strict reader for model output (Supplement 09 §10, gate 2): exact keys, exact JSON types, bounded strings and
 * arrays, integers only (no fractions, no strings that look like numbers). Anything else is {@link Malformed}:
 * the caller rejects the whole answer rather than guessing.
 */
final class StrictJson {

    /** The model answer did not match the expected structure. The message names the problem, never the content. */
    static final class Malformed extends RuntimeException {
        Malformed(String problem) {
            super(problem);
        }
    }

    private StrictJson() {
    }

    /** Parses one JSON object, tolerating only a surrounding Markdown code fence. */
    static JsonNode object(JsonMapper json, String raw) {
        String s = raw == null ? "" : raw.strip();
        if (s.startsWith("```")) {
            s = s.replaceFirst("^```(?:json|JSON)?\\s*", "").replaceFirst("\\s*```$", "");
        }
        JsonNode node;
        try {
            node = json.readTree(s);
        } catch (JacksonException e) {
            throw new Malformed("not JSON");
        }
        if (node == null || !node.isObject()) {
            throw new Malformed("not a JSON object");
        }
        return node;
    }

    /** The JSON type that arrived instead (never the value), so a rejected answer can be diagnosed from logs. */
    static String got(JsonNode v) {
        if (v == null || v.isMissingNode()) {
            return " (got nothing)";
        }
        if (v.isNumber() && !v.isIntegralNumber()) {
            return " (got decimal)";
        }
        return " (got " + v.getNodeType().name().toLowerCase(java.util.Locale.ROOT) + ")";
    }

    /** The object must have exactly these keys: none missing, none extra. */
    static void exactKeys(JsonNode node, Set<String> keys, String where) {
        if (!node.isObject()) {
            throw new Malformed(where + " is not an object" + got(node));
        }
        Set<String> seen = new HashSet<>();
        for (Map.Entry<String, JsonNode> e : node.properties()) {
            seen.add(e.getKey());
        }
        if (!seen.equals(keys)) {
            // Names only the schema's own missing keys; unexpected keys come from the model, so only count them.
            List<String> missing = keys.stream().filter(k -> !seen.contains(k)).sorted().toList();
            long unexpected = seen.stream().filter(k -> !keys.contains(k)).count();
            throw new Malformed(where + " keys differ from the schema (missing: "
                    + (missing.isEmpty() ? "none" : String.join(", ", missing)) + "; unexpected: " + unexpected + ")");
        }
    }

    /** A string of at most {@code max} characters, or null. Blank strings become null. */
    static String text(JsonNode node, String key, int max) {
        JsonNode v = node.get(key);
        if (v == null || v.isNull()) {
            return null;
        }
        if (!v.isString()) {
            throw new Malformed(key + " is not a string" + got(v));
        }
        String s = v.asString().replaceAll("\\p{Cntrl}", " ").strip();
        if (s.length() > max) {
            throw new Malformed(key + " is too long");
        }
        return s.isEmpty() ? null : s;
    }

    /** A non-negative integer amount in sen, or null. Fractions, strings and huge values are rejected. */
    static Long sen(JsonNode node, String key) {
        JsonNode v = node.get(key);
        if (v == null || v.isNull()) {
            return null;
        }
        if (!v.isIntegralNumber() || !v.canConvertToLong()) {
            throw new Malformed(key + " is not an integer" + got(v));
        }
        long n = v.longValue();
        if (n < 0 || n > 9_999_999_999L) {
            throw new Malformed(key + " is out of range");
        }
        return n;
    }

    static boolean bool(JsonNode node, String key) {
        JsonNode v = node.get(key);
        if (v == null || !v.isBoolean()) {
            throw new Malformed(key + " is not a boolean" + got(v));
        }
        return v.booleanValue();
    }

    /** A boolean, or null. */
    static Boolean boolOrNull(JsonNode node, String key) {
        JsonNode v = node.get(key);
        return v == null || v.isNull() ? null : bool(node, key);
    }

    /** A number in [0, 1], or null. */
    static Double unit(JsonNode node, String key) {
        JsonNode v = node.get(key);
        if (v == null || v.isNull()) {
            return null;
        }
        if (!v.isNumber()) {
            throw new Malformed(key + " is not a number" + got(v));
        }
        double d = v.doubleValue();
        if (!Double.isFinite(d) || d < 0 || d > 1) {
            throw new Malformed(key + " is out of range");
        }
        return d;
    }

    static List<JsonNode> array(JsonNode node, String key, int maxItems) {
        JsonNode v = node.get(key);
        if (v == null || !v.isArray()) {
            throw new Malformed(key + " is not an array" + got(v));
        }
        if (v.size() > maxItems) {
            throw new Malformed(key + " has too many items");
        }
        List<JsonNode> out = new ArrayList<>(v.size());
        v.forEach(out::add);
        return out;
    }

    /** An array of short strings (null entries are rejected). */
    static List<String> texts(JsonNode node, String key, int maxItems, int maxLength) {
        List<String> out = new ArrayList<>();
        for (JsonNode item : array(node, key, maxItems)) {
            if (!item.isString() || item.asString().length() > maxLength) {
                throw new Malformed(key + " has an invalid item");
            }
            String s = item.asString().strip();
            if (!s.isEmpty() && !out.contains(s)) {
                out.add(s);
            }
        }
        return out;
    }
}
