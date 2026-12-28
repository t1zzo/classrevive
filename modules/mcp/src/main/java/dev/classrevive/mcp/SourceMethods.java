package dev.classrevive.mcp;

import java.util.*;
import java.util.regex.Pattern;

/** Finds a method's lines in decompiled source by its name and braces; enough to show it, never used to change it. */
final class SourceMethods {
    record Range(int from, int to) {}
    private SourceMethods() {}

    /** Declarations of {@code name} with a body, as 1-based line ranges. */
    static List<Range> find(String source, String name) {
        String code = blank(source); var ranges = new ArrayList<Range>();
        var matcher = Pattern.compile("(?<![\\w$.])" + Pattern.quote(name) + "\\s*\\(").matcher(code);
        for (int from = 0; matcher.find(from); ) {
            from = matcher.end();
            int close = match(code, matcher.end() - 1, '(', ')');
            if (close < 0) continue;
            var body = Pattern.compile("\\G\\s*(?:\\[\\s*]\\s*)*(?:throws\\s+[\\w$.,\\s@]+?)?\\{").matcher(code);
            if (!body.find(close + 1)) continue;
            // `new Name(...) {` and `if (x) name(...) {` are no declarations: before one there is a type or a modifier, or nothing.
            int start = matcher.start() - 1; while (start >= 0 && Character.isWhitespace(code.charAt(start))) start--;
            if (start >= 3 && code.startsWith("new", start - 2) && !Character.isJavaIdentifierPart(code.charAt(start - 3))) continue;
            if (start >= 0 && "=(,&|!?:+-*/%<".indexOf(code.charAt(start)) >= 0) continue;
            int end = match(code, body.end() - 1, '{', '}');
            if (end < 0) end = code.length() - 1;
            ranges.add(new Range(line(source, matcher.start()), line(source, end))); from = end;
        }
        return ranges;
    }
    private static int match(String code, int at, char open, char close) {
        int depth = 0;
        for (int i = at; i < code.length(); i++) { char c = code.charAt(i); if (c == open) depth++; else if (c == close && --depth == 0) return i; }
        return -1;
    }
    private static int line(String text, int at) { int line = 1; for (int i = 0; i < at; i++) if (text.charAt(i) == '\n') line++; return line; }
    /** The source with comments and literals blanked, position for position. */
    static String blank(String source) {
        var out = new StringBuilder(source); int i = 0, n = source.length();
        while (i < n) {
            char c = source.charAt(i);
            if (source.startsWith("//", i)) while (i < n && source.charAt(i) != '\n') out.setCharAt(i++, ' ');
            else if (source.startsWith("/*", i)) { int end = source.indexOf("*/", i + 2); end = end < 0 ? n : end + 2; for (; i < end; i++) if (source.charAt(i) != '\n') out.setCharAt(i, ' '); }
            else if (source.startsWith("\"\"\"", i)) { int end = source.indexOf("\"\"\"", i + 3); end = end < 0 ? n : end + 3; for (; i < end; i++) if (source.charAt(i) != '\n') out.setCharAt(i, ' '); }
            else if (c == '"' || c == '\'') {
                out.setCharAt(i++, ' ');
                while (i < n && source.charAt(i) != c && source.charAt(i) != '\n') { if (source.charAt(i) == '\\' && i + 1 < n) out.setCharAt(i++, ' '); out.setCharAt(i++, ' '); }
                if (i < n && source.charAt(i) == c) out.setCharAt(i++, ' ');
            } else i++;
        }
        return out.toString();
    }
}
