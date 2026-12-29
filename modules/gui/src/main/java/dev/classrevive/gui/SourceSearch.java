package dev.classrevive.gui;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.regex.*;
import java.util.stream.IntStream;

/**
 * Text search through a folder of decompiled sources, bounded and cancellable. Files are read and searched on every
 * processor, a batch at a time, and the hits come out in path order whatever finishes first.
 */
public final class SourceSearch {
    /**
     * {@code className}: internal name of the file's top-level class; {@code line} is 1-based; {@code text} is the line,
     * cut around its first match when long, and the match is its characters {@code from} to {@code to}.
     */
    public record Hit(String className, Path file, int line, String text, int from, int to) {}

    /** What to look for. A regular expression that does not compile is refused when the query is built. */
    public record Query(String text, boolean matchCase, boolean wholeWord, boolean regex) {
        public Query { if (regex) compile(text, matchCase, wholeWord); }
        /** The pattern of a regular expression or whole-word query; null for plain text. */
        Pattern pattern() { return regex || wholeWord ? compile(regex ? text : Pattern.quote(text), matchCase, wholeWord) : null; }
        private static Pattern compile(String expression, boolean matchCase, boolean wholeWord) {
            return Pattern.compile(wholeWord ? "(?<![\\p{Alnum}_$])(?:" + expression + ")(?![\\p{Alnum}_$])" : expression,
                matchCase ? 0 : Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        }
    }

    static final long MAX_FILE_BYTES = 8L * 1024 * 1024;
    static final int MAX_LINE_CHARS = 240, BEFORE_MATCH = 60;
    private static final int BATCH = 256;

    private SourceSearch() {}

    /** Plain text; see {@link #search(Path, Query, int, BooleanSupplier)}. */
    public static List<Hit> search(Path root, String query, boolean matchCase, int limit, BooleanSupplier cancelled) throws IOException {
        return search(root, new Query(query, matchCase, false, false), limit, cancelled);
    }

    /** At most {@code limit} hits in {@code .java} files under {@code root}, in path order; stops early when {@code cancelled}. */
    public static List<Hit> search(Path root, Query query, int limit, BooleanSupplier cancelled) throws IOException {
        if (query.text().isEmpty() || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) return List.of();
        var files = new ArrayList<Path>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (attributes.isRegularFile() && file.getFileName().toString().endsWith(".java") && attributes.size() <= MAX_FILE_BYTES) files.add(file);
                return cancelled.getAsBoolean() ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
            }
        });
        files.sort(Comparator.naturalOrder());
        var pattern = query.pattern();
        var hits = new ArrayList<Hit>();
        for (int from = 0; from < files.size() && hits.size() < limit && !cancelled.getAsBoolean(); from += BATCH) {
            var batch = IntStream.range(from, Math.min(files.size(), from + BATCH)).parallel()
                .mapToObj(i -> search(root, files.get(i), query, pattern, limit, cancelled)).toList();
            for (var found : batch) {
                hits.addAll(found.size() <= limit - hits.size() ? found : found.subList(0, limit - hits.size()));
                if (hits.size() >= limit) break;
            }
        }
        return hits;
    }

    private static List<Hit> search(Path root, Path file, Query query, Pattern pattern, int limit, BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) return List.of();
        String text;
        try { text = Files.readString(file, StandardCharsets.UTF_8); }
        catch (IOException unreadable) { return List.of(); }
        // Most files have no match: they cost one scan and nothing else.
        if (pattern == null && indexOf(text, query.text(), 0, query.matchCase()) < 0) return List.of();
        String relative = root.relativize(file).toString().replace('\\', '/');
        String className = relative.substring(0, relative.length() - ".java".length());
        var hits = new ArrayList<Hit>();
        try {
            int number = 0;
            for (int start = 0; start <= text.length() && hits.size() < limit; ) {
                int end = text.indexOf('\n', start);
                if (end < 0) end = text.length();
                number++;
                String line = text.substring(start, end);
                start = end + 1;
                int at, to;
                if (pattern == null) { at = indexOf(line, query.text(), 0, query.matchCase()); to = at + query.text().length(); }
                else {
                    var matcher = pattern.matcher(new Interruptible(line, cancelled));
                    boolean found = matcher.find();
                    at = found ? matcher.start() : -1;
                    to = found ? matcher.end() : -1;
                }
                if (at >= 0) hits.add(hit(className, file, number, line, at, to));
            }
        } catch (CancellationException stopped) { return List.of(); }
        catch (StackOverflowError tooDeep) { return hits; }
        return hits;
    }

    private static Hit hit(String className, Path file, int number, String line, int at, int to) {
        int indent = Math.min(at, line.length() - line.stripLeading().length());
        int from = at - indent > BEFORE_MATCH && line.length() - indent > MAX_LINE_CHARS ? at - BEFORE_MATCH : indent;
        int end = Math.min(line.length(), from + MAX_LINE_CHARS);
        String start = from > indent ? "…" : "", shown = start + line.substring(from, end) + (end < line.length() ? "…" : "");
        int shift = start.length() - from;
        return new Hit(className, file, number, shown.stripTrailing(), at + shift, Math.min(to, end) + shift);
    }

    /** {@link String#indexOf(String, int)}, or the same ignoring case; -1 for an empty {@code needle}. */
    static int indexOf(String text, String needle, int from, boolean matchCase) {
        if (needle.isEmpty()) return -1;
        if (matchCase) return text.indexOf(needle, from);
        char first = needle.charAt(0), lower = Character.toLowerCase(first), upper = Character.toUpperCase(first);
        int last = text.length() - needle.length();
        // The next lower-case and upper-case start are each looked up once, so a text without one of them is not rescanned.
        int a = text.indexOf(lower, from), b = lower == upper ? -1 : text.indexOf(upper, from);
        while (a >= 0 || b >= 0) {
            int at = a < 0 ? b : b < 0 ? a : Math.min(a, b);
            if (at > last) return -1;
            if (text.regionMatches(true, at, needle, 0, needle.length())) return at;
            if (at == a) a = text.indexOf(lower, at + 1); else b = text.indexOf(upper, at + 1);
        }
        return -1;
    }

    /** A line whose reading stops when the search is cancelled, so an expression that backtracks forever can be stopped. */
    private record Interruptible(CharSequence text, BooleanSupplier cancelled) implements CharSequence {
        @Override public char charAt(int index) {
            if ((index & 63) == 0 && cancelled.getAsBoolean()) throw new CancellationException();
            return text.charAt(index);
        }
        @Override public int length() { return text.length(); }
        @Override public CharSequence subSequence(int start, int end) { return text.subSequence(start, end); }
        @Override public String toString() { return text.toString(); }
    }
}
