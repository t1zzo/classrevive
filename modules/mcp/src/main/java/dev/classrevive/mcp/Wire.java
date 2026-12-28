package dev.classrevive.mcp;

import java.util.*;

/**
 * JSON for the protocol. Unlike the pipeline's evidence reader it takes whatever a client may send (fractions, exponents,
 * any key order), keeps numbers as {@link Long} or {@link Double}, and writes maps in their own order on a single line.
 */
final class Wire {
    static final int MAX_DEPTH = 64;
    private final String text; private int at;
    private Wire(String text) { this.text = text; }

    static Object read(String text) {
        var reader = new Wire(text);
        Object value = reader.value(0);
        reader.space();
        if (reader.at != text.length()) throw reader.bad("trailing data");
        return value;
    }

    static String write(Object value) { var out = new StringBuilder(); write(value, out); return out.toString(); }

    private static void write(Object value, StringBuilder out) {
        switch (value) {
            case null -> out.append("null");
            case String string -> quote(string, out);
            case Boolean bool -> out.append(bool);
            case Double number -> { if (number.isNaN() || number.isInfinite()) out.append("null"); else out.append(number); }
            case Number number -> out.append(number);
            case Map<?,?> map -> {
                out.append('{'); boolean first = true;
                for (var entry : map.entrySet()) { if (!first) out.append(','); first = false; quote((String) entry.getKey(), out); out.append(':'); write(entry.getValue(), out); }
                out.append('}');
            }
            case List<?> list -> {
                out.append('['); boolean first = true;
                for (Object item : list) { if (!first) out.append(','); first = false; write(item, out); }
                out.append(']');
            }
            default -> throw new IllegalArgumentException("Not a JSON value: " + value.getClass().getName());
        }
    }
    private static void quote(String string, StringBuilder out) {
        out.append('"');
        for (int i = 0; i < string.length(); i++) {
            char c = string.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\""); case '\\' -> out.append("\\\\"); case '\n' -> out.append("\\n"); case '\r' -> out.append("\\r"); case '\t' -> out.append("\\t");
                default -> {
                    // Lone surrogates, which obfuscated names and strings hold, have no UTF-8 form.
                    boolean paired = Character.isHighSurrogate(c) && i + 1 < string.length() && Character.isLowSurrogate(string.charAt(i + 1))
                        || Character.isLowSurrogate(c) && i > 0 && Character.isHighSurrogate(string.charAt(i - 1));
                    if (c < ' ' || c == 0x7F || c == 0x2028 || c == 0x2029 || Character.isSurrogate(c) && !paired) out.append(String.format("\\u%04x", (int) c)); else out.append(c);
                }
            }
        }
        out.append('"');
    }

    private IllegalArgumentException bad(String why) { return new IllegalArgumentException("Invalid JSON at " + at + ": " + why); }
    private void space() { while (at < text.length() && " \t\r\n".indexOf(text.charAt(at)) >= 0) at++; }
    private boolean take(char c) { space(); if (at < text.length() && text.charAt(at) == c) { at++; return true; } return false; }
    private void expect(char c) { if (!take(c)) throw bad("expected '" + c + "'"); }

    private Object value(int depth) {
        if (depth > MAX_DEPTH) throw bad("nesting too deep");
        space();
        if (at >= text.length()) throw bad("unexpected end");
        char c = text.charAt(at);
        if (c == '{') {
            at++; var map = new LinkedHashMap<String,Object>();
            if (take('}')) return map;
            do { space(); String key = string(); expect(':'); map.put(key, value(depth + 1)); } while (take(','));
            expect('}'); return map;
        }
        if (c == '[') {
            at++; var list = new ArrayList<Object>();
            if (take(']')) return list;
            do list.add(value(depth + 1)); while (take(','));
            expect(']'); return list;
        }
        if (c == '"') return string();
        for (var word : new String[] {"true", "false", "null"}) if (text.startsWith(word, at)) { at += word.length(); return word.equals("null") ? null : (Object) word.equals("true"); }
        int start = at;
        while (at < text.length() && "+-.eE0123456789".indexOf(text.charAt(at)) >= 0) at++;
        String number = text.substring(start, at);
        try { return number.matches("-?\\d{1,18}") ? (Object) Long.valueOf(number) : Double.valueOf(number); }
        catch (NumberFormatException invalid) { throw bad("unexpected character"); }
    }
    private String string() {
        if (at >= text.length() || text.charAt(at) != '"') throw bad("expected a string");
        at++; var out = new StringBuilder();
        while (true) {
            if (at >= text.length()) throw bad("unterminated string");
            char c = text.charAt(at++);
            if (c == '"') return out.toString();
            if (c != '\\') { out.append(c); continue; }
            if (at >= text.length()) throw bad("unterminated string");
            char escape = text.charAt(at++);
            switch (escape) {
                case 'n' -> out.append('\n'); case 'r' -> out.append('\r'); case 't' -> out.append('\t'); case 'b' -> out.append('\b'); case 'f' -> out.append('\f');
                case '"', '\\', '/' -> out.append(escape);
                case 'u' -> {
                    if (at + 4 > text.length()) throw bad("unicode escape");
                    try { out.append((char) Integer.parseInt(text.substring(at, at + 4), 16)); } catch (NumberFormatException invalid) { throw bad("unicode escape"); }
                    at += 4;
                }
                default -> throw bad("escape");
            }
        }
    }
}
