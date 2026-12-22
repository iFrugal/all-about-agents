package com.lazydevs.agents.tools.readeasy;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterUtils;
import org.springframework.jdbc.core.namedparam.ParsedSql;

import freemarker.core.TemplateClassResolver;
import freemarker.core.TemplateConfiguration;
import freemarker.template.Configuration;
import freemarker.template.Template;
import freemarker.template.TemplateException;
import freemarker.template.TemplateExceptionHandler;
import lazydevs.persistence.jdbc.general.JdbcOperation;
import lazydevs.persistence.jdbc.general.JdbcParam;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A Read-Easy {@code raw} template, rendered so that a value can never become SQL. Read-Easy renders values into JSON
 * text without escaping and then parses it, so a value with a double quote can replace {@code nativeSQL}. A model
 * supplies the values here, so this class does its own rendering:
 *
 * <ol>
 *   <li>every value is escaped, so it cannot leave the JSON string it is in;</li>
 *   <li>duplicate keys and unknown fields in the result are refused;</li>
 *   <li>text from a value may appear in the SQL only if the tool lists it as an allowed value. Anything else has to
 *       be a bound parameter.</li>
 * </ol>
 */
final class QueryTemplate {

    /** Names the template sees besides the arguments. */
    static final Set<String> RESERVED = Set.of("params", "request", "global", "sort");

    private static final JsonMapper STRICT = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();
    /** Ways a template could switch escaping off or run something else. The query author is trusted; this catches mistakes. */
    private static final Pattern FORBIDDEN = Pattern.compile(
            "\\?\\s*(no_esc|markup_string|eval|eval_json|interpret|new|api)\\b|[<\\[]#\\s*(noautoesc|noescape|escape|outputformat|ftl|include|import|setting)\\b");
    private static final Pattern VALUE = Pattern.compile(TrackedJsonFormat.OPEN + "([^" + TrackedJsonFormat.CLOSE + "]*)" + TrackedJsonFormat.CLOSE);
    private static final Configuration FREEMARKER = configuration();
    private static final TemplateConfiguration ESCAPED = escaped();

    private final String id;
    private final Template template;
    private final Map<String, ArgType> types;
    private final Set<String> allowedInSql;

    /**
     * @param types        declared type per argument
     * @param allowedInSql the literal values that may be written into the SQL text
     */
    QueryTemplate(String id, String raw, Map<String, ArgType> types, Set<String> allowedInSql) {
        this.id = id;
        this.types = Map.copyOf(types);
        this.allowedInSql = Set.copyOf(allowedInSql);
        Matcher m = FORBIDDEN.matcher(raw);
        if (m.find()) throw new IllegalArgumentException("query " + id + ": " + m.group() + " is not allowed in agent tools");
        try {
            // Values are escaped already; ?json_string on top would escape them twice.
            String source = raw.replaceAll("\\?\\s*json_string\\b", "?esc");
            this.template = new Template(id, null, new StringReader(source), FREEMARKER, ESCAPED, null);
        } catch (IOException e) {
            throw new IllegalArgumentException("query " + id + " is not a valid template: " + e.getMessage(), e);
        }
    }

    JdbcOperation render(Map<String, Object> args, String tenant) {
        Map<String, Object> data = new HashMap<>(args);
        data.put("params", args);
        data.put("request", Map.of("tenantId", tenant));
        StringWriter out = new StringWriter();
        try {
            template.process(data, out);
        } catch (TemplateException | IOException e) {
            throw new IllegalStateException("query " + id + " failed to render", e);
        }
        JsonNode op;
        try {
            op = STRICT.readTree(out.toString());
        } catch (RuntimeException e) {
            throw new IllegalStateException("query " + id + " did not render to valid JSON. Put text and signed numbers inside double quotes", e);
        }
        onlyFields(op, Set.of("nativeSQL", "params"));
        return bind(sql(op.path("nativeSQL").asString("")), op.path("params"));
    }

    private String sql(String marked) {
        Matcher m = VALUE.matcher(marked);
        StringBuilder sql = new StringBuilder();
        while (m.find()) {
            if (!m.group(1).isEmpty() && !allowedInSql.contains(m.group(1))) {
                throw new IllegalStateException("query " + id + " writes a value into the SQL text. Bind it through params, "
                        + "or list the allowed values under the tool's args.<name>.values");
            }
            m.appendReplacement(sql, Matcher.quoteReplacement(m.group(1)));
        }
        String s = m.appendTail(sql).toString().strip();
        while (s.endsWith(";")) s = s.substring(0, s.length() - 1).strip();
        if (s.isEmpty()) throw new IllegalStateException("query " + id + " has no nativeSQL");
        return s;
    }

    /** Binds ":name" placeholders, which the Read-Easy docs use, and plain "?" ones, which its reader needs. */
    private JdbcOperation bind(String sql, JsonNode params) {
        List<JdbcParam> inOrder = new ArrayList<>();
        MapSqlParameterSource byName = new MapSqlParameterSource();
        for (JsonNode p : params) {
            onlyFields(p, Set.of("name", "type", "value"));
            JdbcParam bound = param(p);
            inOrder.add(bound);
            if (bound.getName() != null) byName.addValue(bound.getName(), bound);
        }
        ParsedSql parsed = NamedParameterUtils.parseSqlStatement(sql);
        String positional = NamedParameterUtils.substituteNamedParameters(parsed, byName);
        Object[] named = NamedParameterUtils.buildValueArray(parsed, byName, null);
        // SQL with only "?" gives an array of nulls here; its parameters go in as written.
        if (Arrays.stream(named).allMatch(Objects::isNull)) return new JdbcOperation(positional, inOrder.toArray(JdbcParam[]::new));
        JdbcParam[] bound = Arrays.stream(named).map(v -> (JdbcParam) (v instanceof SqlParameterValue p ? p.getValue() : v)).toArray(JdbcParam[]::new);
        return new JdbcOperation(positional, bound);
    }

    private JdbcParam param(JsonNode p) {
        String name = plain(p.path("name").asString(null));
        String declared = p.path("type").asString(null);
        JsonNode value = p.path("value");
        ArgType type = declared != null ? ArgType.of(declared)
                : name != null && types.containsKey(name) ? types.get(name)
                : value.isIntegralNumber() ? ArgType.INTEGER
                : value.isNumber() ? ArgType.NUMBER
                : value.isBoolean() ? ArgType.BOOLEAN
                : ArgType.STRING;
        if (value.isContainer()) throw new IllegalStateException("query " + id + ": a parameter value must be a single value");
        Object bound = value.isNull() || value.isMissingNode() ? null : type.bind(plain(value.asString()));
        return new JdbcParam(name, type.jdbc, bound);
    }

    private void onlyFields(JsonNode node, Set<String> allowed) {
        if (!node.isObject()) throw new IllegalStateException("query " + id + " must render to a JSON object");
        for (var e : node.properties()) {
            if (!allowed.contains(e.getKey())) throw new IllegalStateException("query " + id + ": field " + e.getKey() + " is not supported in agent tools");
        }
    }

    private static String plain(String marked) {
        return marked == null ? null : VALUE.matcher(marked).replaceAll(r -> Matcher.quoteReplacement(r.group(1)));
    }

    private static Configuration configuration() {
        Configuration c = new Configuration(Configuration.VERSION_2_3_34);
        c.setLocale(Locale.ROOT);
        c.setNumberFormat("computer");
        c.setBooleanFormat("c");
        c.setTemplateExceptionHandler(TemplateExceptionHandler.RETHROW_HANDLER);
        c.setLogTemplateExceptions(false);
        c.setWrapUncheckedExceptions(false);
        c.setNewBuiltinClassResolver(TemplateClassResolver.ALLOWS_NOTHING_RESOLVER);
        c.setAPIBuiltinEnabled(false);
        c.setTemplateLoader(null);
        return c;
    }

    private static TemplateConfiguration escaped() {
        TemplateConfiguration c = new TemplateConfiguration();
        c.setOutputFormat(TrackedJsonFormat.INSTANCE);
        c.setAutoEscapingPolicy(Configuration.FORCE_AUTO_ESCAPING_POLICY);
        c.setParentConfiguration(FREEMARKER);
        return c;
    }
}
