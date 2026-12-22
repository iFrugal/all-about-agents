package com.lazydevs.agents.eval.json;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/** Shared JSON helpers. One mapper, one canonical form, one hash function. */
public final class Json {

    public static final JsonMapper MAPPER = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    public static final YAMLMapper YAML = YAMLMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    private static final JsonMapper CANONICAL = JsonMapper.builder()
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .build();

    private Json() {}

    public static ObjectNode object() {
        return JsonNodeFactory.instance.objectNode();
    }

    public static ArrayNode array() {
        return JsonNodeFactory.instance.arrayNode();
    }

    public static JsonNode text(String s) {
        return JsonNodeFactory.instance.stringNode(s);
    }

    public static JsonNode tree(Object value) {
        if (value == null) {
            return JsonNodeFactory.instance.nullNode();
        }
        if (value instanceof JsonNode n) {
            return n;
        }
        return MAPPER.valueToTree(value);
    }

    public static JsonNode parse(String s) {
        return MAPPER.readTree(s);
    }

    /** Null for a JSON null. A record read from {"schema": null} holds a null node, not null. */
    public static JsonNode orNull(JsonNode node) {
        return node == null || node.isNull() || node.isMissingNode() ? null : node;
    }

    /** Parses text as JSON when it looks like JSON, otherwise returns it as a string node. */
    public static JsonNode parseLenient(String s) {
        if (s == null) {
            return JsonNodeFactory.instance.nullNode();
        }
        String t = s.strip();
        if (t.startsWith("{") || t.startsWith("[")) {
            try {
                return MAPPER.readTree(t);
            } catch (RuntimeException e) {
                return text(s);
            }
        }
        return text(s);
    }

    public static String write(Object value) {
        return MAPPER.writeValueAsString(value);
    }

    public static String pretty(Object value) {
        return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(value);
    }

    /** Canonical JSON: object keys sorted at every level, so equal content gives equal bytes. */
    public static String canonical(Object value) {
        return CANONICAL.writeValueAsString(sortKeys(tree(value)));
    }

    private static JsonNode sortKeys(JsonNode node) {
        if (node.isObject()) {
            Map<String, JsonNode> sorted = new TreeMap<>();
            for (Map.Entry<String, JsonNode> e : node.properties()) {
                sorted.put(e.getKey(), sortKeys(e.getValue()));
            }
            ObjectNode out = object();
            sorted.forEach(out::set);
            return out;
        }
        if (node.isArray()) {
            ArrayNode out = array();
            node.forEach(n -> out.add(sortKeys(n)));
            return out;
        }
        return node;
    }

    public static String sha256(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Short content hash used as an immutable version id. */
    public static String contentHash(Object value) {
        return sha256(canonical(value)).substring(0, 16);
    }

    /** Text form of a node: strings unquoted, everything else as compact JSON. */
    public static String asText(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return "";
        }
        return node.isString() ? node.stringValue() : write(node);
    }

    /** Resolves a JSON pointer ("/a/b/0"). An empty or null pointer returns the node itself. */
    public static JsonNode at(JsonNode node, String pointer) {
        if (node == null) {
            return JsonNodeFactory.instance.missingNode();
        }
        if (pointer == null || pointer.isEmpty() || pointer.equals("/")) {
            return node;
        }
        return node.at(pointer);
    }

    /**
     * Checks that every field in {@code expected} is present in {@code actual} with an equal value.
     * Objects match as subsets, arrays match element by element, numbers compare by value.
     * Returns the list of differences, empty when it matches. Each starts with the pointer to the value, such as
     * "/order/id: ", unless it is about {@code actual} itself.
     */
    public static List<String> subsetDiff(JsonNode expected, JsonNode actual) {
        List<String> diffs = new ArrayList<>();
        subsetDiff("", expected, actual, diffs);
        return diffs;
    }

    private static void subsetDiff(String path, JsonNode expected, JsonNode actual, List<String> diffs) {
        String where = path.isEmpty() ? "" : path + ": ";
        if (actual == null || actual.isMissingNode()) {
            diffs.add(where + "missing (expected " + abbreviate(write(expected)) + ")");
            return;
        }
        if (expected.isObject()) {
            if (!actual.isObject()) {
                diffs.add(where + "expected an object, got " + abbreviate(write(actual)));
                return;
            }
            for (Map.Entry<String, JsonNode> e : expected.properties()) {
                subsetDiff(path + "/" + escape(e.getKey()), e.getValue(), actual.get(e.getKey()), diffs);
            }
            return;
        }
        if (expected.isArray()) {
            if (!actual.isArray() || actual.size() != expected.size()) {
                diffs.add(where + "expected " + abbreviate(write(expected)) + ", got " + abbreviate(write(actual)));
                return;
            }
            for (int i = 0; i < expected.size(); i++) {
                subsetDiff(path + "/" + i, expected.get(i), actual.get(i), diffs);
            }
            return;
        }
        if (expected.isNumber() && actual.isNumber()) {
            if (expected.decimalValue().compareTo(actual.decimalValue()) != 0) {
                diffs.add(where + "expected " + expected + ", got " + actual);
            }
            return;
        }
        if (!expected.equals(actual)) {
            diffs.add(where + "expected " + abbreviate(write(expected)) + ", got " + abbreviate(write(actual)));
        }
    }

    private static String escape(String key) {
        return key.replace("~", "~0").replace("/", "~1");
    }

    public static String abbreviate(String s) {
        return s.length() <= 120 ? s : s.substring(0, 117) + "...";
    }
}
