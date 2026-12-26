package satcol.util;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Comma-separated lines with double-quoted fields. */
public final class Csv {
    private Csv() {}

    /** The columns of a table, found by name whatever their case. */
    public static final class Header {
        private final String line;
        private final Map<String, Integer> indexByName = new HashMap<>();
        private final int size;

        public Header(String line) {
            this.line = line.startsWith("\uFEFF") ? line.substring(1) : line;
            List<String> names = split(this.line);
            size = names.size();
            for (int i = 0; i < size; i++) indexByName.put(names.get(i).trim().toUpperCase(), i);
        }

        public boolean has(String column) {
            return indexByName.containsKey(column);
        }

        public int size() {
            return size;
        }

        public Row row(String line) {
            return new Row(this, split(line));
        }

        @Override
        public String toString() {
            return line;
        }
    }

    public record Row(Header header, List<String> fields) {
        /** The trimmed text; empty if the row or the table doesn't have the column. */
        public String text(String column) {
            Integer i = header.indexByName.get(column);
            return i == null || i >= fields.size() ? "" : fields.get(i).trim();
        }

        public int integer(String column) {
            return Integer.parseInt(text(column));
        }

        public double number(String column) {
            return Double.parseDouble(text(column));
        }

        public double number(String column, double ifEmpty) {
            String text = text(column);
            return text.isEmpty() ? ifEmpty : Double.parseDouble(text);
        }
    }

    public static List<String> split(String line) {
        List<String> fields = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') {
                boolean escaped = quoted && i + 1 < line.length() && line.charAt(i + 1) == '"';
                if (escaped) {
                    field.append('"');
                    i++;
                } else quoted = !quoted;
            } else if (c == ',' && !quoted) {
                fields.add(field.toString());
                field.setLength(0);
            } else field.append(c);
        }
        fields.add(field.toString());
        return fields;
    }

    public static String quote(String value) {
        return "\"" + (value == null ? "" : value.replace("\"", "\"\"")) + "\"";
    }
}
