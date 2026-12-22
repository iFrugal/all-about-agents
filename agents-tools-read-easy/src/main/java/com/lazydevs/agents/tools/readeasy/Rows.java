package com.lazydevs.agents.tools.readeasy;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Array;
import java.sql.Clob;
import java.sql.SQLException;
import java.util.Map;

import com.lazydevs.agents.eval.json.Json;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/** Database rows as JSON for the model. Long text is cut and binary data is only described. */
final class Rows {

    private static final int MAX_CELL_CHARS = 4_000;

    private Rows() {}

    static ObjectNode toJson(Map<String, Object> row) {
        ObjectNode out = Json.object();
        row.forEach((column, value) -> out.set(column, cell(value)));
        return out;
    }

    private static JsonNode cell(Object v) {
        JsonNodeFactory f = JsonNodeFactory.instance;
        return switch (v) {
            case null -> f.nullNode();
            case Boolean b -> f.booleanNode(b);
            case BigDecimal n -> f.numberNode(n);
            case BigInteger n -> f.numberNode(n);
            case Double n -> f.numberNode(n);
            case Float n -> f.numberNode(n);
            case Number n -> f.numberNode(n.longValue());
            case byte[] b -> f.stringNode("<" + b.length + " bytes>");
            // Large objects are read after the connection has closed, so their content is not available.
            case Clob ignored -> f.stringNode("<large text, cast the column to varchar to read it>");
            case java.sql.Blob ignored -> f.stringNode("<binary data>");
            case Array a -> f.stringNode(text(a));
            default -> f.stringNode(cut(v.toString()));
        };
    }

    private static String text(Array a) {
        try {
            return cut(a.getArray() instanceof Object[] items ? java.util.Arrays.deepToString(items) : a.toString());
        } catch (SQLException e) {
            return cut(a.toString());
        }
    }

    private static String cut(String s) {
        return s.length() <= MAX_CELL_CHARS ? s : s.substring(0, MAX_CELL_CHARS) + "... (cut)";
    }
}
