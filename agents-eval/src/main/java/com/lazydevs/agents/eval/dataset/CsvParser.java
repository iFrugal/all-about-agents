package com.lazydevs.agents.eval.dataset;

import java.util.ArrayList;
import java.util.List;

/** Minimal RFC 4180 parser: quoted fields, escaped quotes, newlines inside quotes, line numbers. */
final class CsvParser {

    record Row(int line, List<String> cells) {}

    private CsvParser() {}

    static List<Row> parse(String text) {
        List<Row> rows = new ArrayList<>();
        List<String> cells = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        int line = 1;
        int rowStart = 1;
        int i = 0;
        if (text.startsWith("\uFEFF")) {
            i = 1;
        }
        for (; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (quoted) {
                if (ch == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        cell.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    if (ch == '\n') {
                        line++;
                    }
                    cell.append(ch);
                }
                continue;
            }
            switch (ch) {
                case '"' -> quoted = true;
                case ',' -> {
                    cells.add(cell.toString());
                    cell.setLength(0);
                }
                case '\r' -> { }
                case '\n' -> {
                    cells.add(cell.toString());
                    cell.setLength(0);
                    rows.add(new Row(rowStart, cells));
                    cells = new ArrayList<>();
                    line++;
                    rowStart = line;
                }
                default -> cell.append(ch);
            }
        }
        if (cell.length() > 0 || !cells.isEmpty()) {
            cells.add(cell.toString());
            rows.add(new Row(rowStart, cells));
        }
        return rows;
    }
}
