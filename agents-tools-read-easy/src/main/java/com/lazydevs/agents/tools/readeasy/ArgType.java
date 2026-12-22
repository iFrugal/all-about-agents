package com.lazydevs.agents.tools.readeasy;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Locale;

import lazydevs.mapper.db.jdbc.JDBCParam;

/** Argument types a query can declare, and how each is bound. */
enum ArgType {
    STRING("string", JDBCParam.Type.STRING),
    INTEGER("integer", JDBCParam.Type.LONG),
    NUMBER("number", JDBCParam.Type.DOUBLE),
    BOOLEAN("boolean", JDBCParam.Type.BOOLEAN),
    DATE("string", JDBCParam.Type.TIMESTAMP),
    ARRAY("array", JDBCParam.Type.STRING);

    final String json;
    final JDBCParam.Type jdbc;

    ArgType(String json, JDBCParam.Type jdbc) {
        this.json = json;
        this.jdbc = jdbc;
    }

    /** Reads Read-Easy's {@code typeFqcn} (java.lang.Integer), the short names its README uses, and JDBC parameter types. */
    static ArgType of(String declared) {
        String simple = declared.substring(declared.lastIndexOf('.') + 1).toUpperCase(Locale.ROOT);
        return switch (simple) {
            case "STRING" -> STRING;
            case "INTEGER", "INT", "LONG", "SHORT", "BIGINTEGER" -> INTEGER;
            case "DOUBLE", "FLOAT", "NUMBER", "BIGDECIMAL" -> NUMBER;
            case "BOOLEAN" -> BOOLEAN;
            case "DATE", "TIMESTAMP" -> DATE;
            case "ARRAY", "LIST", "ARRAYLIST", "COLLECTION", "STRING[]" -> ARRAY;
            default -> throw new IllegalArgumentException("unsupported type '" + declared + "'");
        };
    }

    /** The value to bind, with a message fit for the model when it does not parse. */
    Object bind(String text) {
        try {
            return switch (this) {
                case STRING, ARRAY -> text;
                case INTEGER -> new BigDecimal(text.strip()).longValueExact();
                case NUMBER -> new BigDecimal(text.strip()).doubleValue();
                case BOOLEAN -> switch (text.strip().toLowerCase(Locale.ROOT)) {
                    case "true" -> true;
                    case "false" -> false;
                    default -> throw new IllegalArgumentException();
                };
                case DATE -> timestamp(text.strip());
            };
        } catch (IllegalArgumentException | ArithmeticException | DateTimeParseException e) {
            throw new InvalidArgument("a value is not a valid " + name().toLowerCase(Locale.ROOT)
                    + (this == DATE ? "; use 2026-01-31 or 2026-01-31T10:00:00Z" : ""));
        }
    }

    private static Timestamp timestamp(String s) {
        if (s.length() == 10) return Timestamp.valueOf(LocalDate.parse(s).atStartOfDay());
        if (s.endsWith("Z")) return Timestamp.from(Instant.parse(s));
        if (s.matches(".*[+-]\\d{2}:\\d{2}$")) return Timestamp.from(OffsetDateTime.parse(s).toInstant());
        return Timestamp.valueOf(LocalDateTime.parse(s));
    }

    /** The arguments are wrong in a way the model can correct, so the message is shown to it. */
    static final class InvalidArgument extends IllegalArgumentException {
        InvalidArgument(String message) {
            super(message);
        }
    }
}
