package com.lazydevs.agents.tools.readeasy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.security.Tool;
import com.lazydevs.agents.eval.security.ToolPolicy;
import lazydevs.persistence.connection.multitenant.TenantContext;
import lazydevs.persistence.jdbc.general.JdbcGeneralReader;
import lazydevs.persistence.jdbc.general.JdbcOperation;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** One Read-Easy query as a read-only tool for one tenant. */
final class ReadEasyTool implements Tool {

    private static final Logger log = LoggerFactory.getLogger(ReadEasyTool.class);
    /** Characters of row data in one result, so one call cannot fill the model's context. */
    private static final int MAX_RESULT_CHARS = 100_000;

    private final ToolPolicy policy;
    private final ReadEasyQuery query;
    private final QueryTemplate template;
    private final Supplier<JdbcGeneralReader> reader;
    private final int maxRows;
    private final String tenant;

    ReadEasyTool(ToolPolicy policy, ReadEasyQuery query, QueryTemplate template, Supplier<JdbcGeneralReader> reader, int maxRows, String tenant) {
        this.policy = policy;
        this.query = query;
        this.template = template;
        this.reader = reader;
        this.maxRows = maxRows;
        this.tenant = tenant;
    }

    @Override
    public ToolPolicy policy() {
        return policy;
    }

    @Override
    public JsonNode call(JsonNode args) {
        String before = TenantContext.getTenantId();
        try {
            JdbcOperation op = template.render(values(args), tenant);
            // As a subquery, anything that is not a single SELECT is a syntax error on every database.
            op.setNativeSQL("select * from (\n" + op.getNativeSQL() + "\n) read_easy_tool");
            TenantContext.setTenantId(tenant);
            return result(reader.get().findAll(op, Map.of()));
        } catch (ArgType.InvalidArgument e) {
            throw e;
        } catch (RuntimeException e) {
            // Driver messages can quote SQL and values, so only the log gets them.
            log.warn("Tool {} (query {}) failed for tenant {}", policy.name(), query.id(), tenant, e);
            throw new IllegalStateException("the lookup failed. Its details are in the server log");
        } finally {
            if (before == null) TenantContext.reset();
            else TenantContext.setTenantId(before);
        }
    }

    private Map<String, Object> values(JsonNode args) {
        Map<String, Object> out = new LinkedHashMap<>();
        query.params().forEach((name, p) -> {
            JsonNode v = args.hasNonNull(name) ? args.get(name) : p.defaultValue();
            if (v == null) return;
            // The schema's pattern already ran; this one has to match the whole value, line breaks included.
            if (p.pattern() != null && !(v.isString() && Pattern.matches(p.pattern(), v.stringValue()))) {
                throw new ArgType.InvalidArgument("argument " + name + " does not have the expected format");
            }
            out.put(name, value(v));
        });
        return out;
    }

    private static Object value(JsonNode v) {
        if (v.isArray()) return v.valueStream().map(ReadEasyTool::value).toList();
        if (v.isNumber()) return v.decimalValue().stripTrailingZeros();
        if (v.isBoolean()) return v.booleanValue();
        return v.asString();
    }

    private ObjectNode result(List<Map<String, Object>> rows) {
        ObjectNode out = Json.object();
        var array = out.putArray("rows");
        int chars = 0;
        boolean truncated = rows.size() > maxRows;
        for (Map<String, Object> row : rows.subList(0, Math.min(rows.size(), maxRows))) {
            ObjectNode node = Rows.toJson(row);
            chars += Json.write(node).length();
            if (chars > MAX_RESULT_CHARS) {
                truncated = true;
                break;
            }
            array.add(node);
        }
        out.put("rowCount", array.size());
        out.put("truncated", truncated);
        return out;
    }
}
