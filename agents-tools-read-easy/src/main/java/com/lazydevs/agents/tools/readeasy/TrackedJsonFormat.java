package com.lazydevs.agents.tools.readeasy;

import java.io.IOException;
import java.io.Writer;

import freemarker.core.CommonMarkupOutputFormat;
import freemarker.core.CommonTemplateMarkupOutputModel;
import freemarker.template.TemplateModelException;

/**
 * Escapes every interpolated value as JSON string content, and brackets it with two private-use characters. After the
 * rendered JSON is parsed, the brackets show which text came from a value, so a value found in the SQL text can be
 * refused. Unsigned digits are left plain: they cannot carry SQL, and numbers and IN lists need them unquoted.
 */
final class TrackedJsonFormat extends CommonMarkupOutputFormat<TrackedJsonFormat.Marked> {

    static final char OPEN = '\uE000';
    static final char CLOSE = '\uE001';
    static final TrackedJsonFormat INSTANCE = new TrackedJsonFormat();

    private TrackedJsonFormat() {}

    static final class Marked extends CommonTemplateMarkupOutputModel<Marked> {
        private Marked(String plain, String markup) {
            super(plain, markup);
        }

        @Override
        public TrackedJsonFormat getOutputFormat() {
            return INSTANCE;
        }
    }

    @Override
    public String getName() {
        return "TrackedJSON";
    }

    @Override
    public String getMimeType() {
        return "application/json";
    }

    @Override
    public void output(String text, Writer out) throws IOException, TemplateModelException {
        out.write(escapePlainText(text));
    }

    @Override
    public String escapePlainText(String text) {
        if (!text.isEmpty() && text.chars().allMatch(c -> c >= '0' && c <= '9')) return text;
        StringBuilder b = new StringBuilder(text.length() + 8).append(OPEN);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == OPEN || c == CLOSE) throw new ArgType.InvalidArgument("a value contains a character that is not allowed");
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
        }
        return b.append(CLOSE).toString();
    }

    @Override
    public boolean isLegacyBuiltInBypassed(String builtInName) {
        return false;
    }

    @Override
    protected Marked newTemplateMarkupOutputModel(String plain, String markup) {
        return new Marked(plain, markup);
    }
}
