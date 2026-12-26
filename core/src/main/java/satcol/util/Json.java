package satcol.util;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A small JSON reader: objects become maps, arrays lists, and numbers doubles. */
public final class Json {
    private static final int MAX_DEPTH = 64;

    private final String text;
    private int at;

    private Json(String text) {
        this.text = text;
    }

    public static Object parse(String text) {
        if (text == null) throw new IllegalArgumentException("empty JSON");
        Json json = new Json(text);
        Object value = json.value(0);
        if (json.at != text.length())
            throw new IllegalArgumentException("trailing data in JSON at " + json.at);
        return value;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> object(Object value, String what) {
        if (value instanceof Map<?, ?> map) return (Map<String, Object>) map;
        throw new IllegalArgumentException(what + " is not a JSON object");
    }

    /** Null if the field is missing and not required. */
    public static String string(Map<String, Object> object, String key, boolean required) {
        Object value = object.get(key);
        if (value instanceof String s) return s;
        if (value == null && !required) return null;
        throw new IllegalArgumentException("JSON field " + key + " is missing or not a string");
    }

    private Object value(int depth) {
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("JSON nested too deeply");
        skipSpace();
        if (at >= text.length()) throw new IllegalArgumentException("unexpected end of JSON");
        Object value =
                switch (text.charAt(at)) {
                    case '{' -> object(depth);
                    case '[' -> array(depth);
                    case '"' -> string();
                    case 't' -> literal("true", Boolean.TRUE);
                    case 'f' -> literal("false", Boolean.FALSE);
                    case 'n' -> literal("null", null);
                    default -> number();
                };
        skipSpace();
        return value;
    }

    private Map<String, Object> object(int depth) {
        Map<String, Object> members = new LinkedHashMap<>();
        expect('{');
        skipSpace();
        if (accept('}')) return members;
        do {
            skipSpace();
            String key = string();
            skipSpace();
            expect(':');
            members.put(key, value(depth + 1));
        } while (accept(','));
        expect('}');
        return members;
    }

    private List<Object> array(int depth) {
        List<Object> items = new ArrayList<>();
        expect('[');
        skipSpace();
        if (accept(']')) return items;
        do items.add(value(depth + 1));
        while (accept(','));
        expect(']');
        return items;
    }

    private String string() {
        expect('"');
        StringBuilder out = new StringBuilder();
        while (true) {
            char c = next();
            if (c == '"') return out.toString();
            if (c < 0x20) throw new IllegalArgumentException("control character in JSON string");
            out.append(c == '\\' ? escaped() : c);
        }
    }

    private char escaped() {
        char c = next();
        return switch (c) {
            case '"', '\\', '/' -> c;
            case 'b' -> '\b';
            case 'f' -> '\f';
            case 'n' -> '\n';
            case 'r' -> '\r';
            case 't' -> '\t';
            case 'u' -> {
                if (at + 4 > text.length())
                    throw new IllegalArgumentException("bad JSON unicode escape");
                at += 4;
                yield (char) Integer.parseInt(text.substring(at - 4, at), 16);
            }
            default -> throw new IllegalArgumentException("bad JSON escape \\" + c);
        };
    }

    private char next() {
        if (at >= text.length()) throw new IllegalArgumentException("unterminated JSON string");
        return text.charAt(at++);
    }

    private Double number() {
        int start = at;
        while (at < text.length() && "0123456789.eE+-".indexOf(text.charAt(at)) >= 0) at++;
        if (start == at) throw new IllegalArgumentException("unexpected JSON character at " + at);
        return Double.valueOf(text.substring(start, at));
    }

    private Object literal(String word, Object value) {
        if (!text.startsWith(word, at))
            throw new IllegalArgumentException("bad JSON literal at " + at);
        at += word.length();
        return value;
    }

    private boolean accept(char c) {
        boolean found = at < text.length() && text.charAt(at) == c;
        if (found) at++;
        return found;
    }

    private void expect(char c) {
        if (!accept(c)) throw new IllegalArgumentException("expected '" + c + "' in JSON at " + at);
    }

    private void skipSpace() {
        while (at < text.length() && Character.isWhitespace(text.charAt(at))) at++;
    }
}
