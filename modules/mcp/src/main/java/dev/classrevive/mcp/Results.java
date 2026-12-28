package dev.classrevive.mcp;

import dev.classrevive.bytecode.ReferenceIndex;
import dev.classrevive.workbench.ResultIndex;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Opened result folders, kept while they are in use; a folder whose report changed is read again. */
final class Results {
    static final class Result {
        final ResultIndex index; private final Path folder; private final Object stamp; private ReferenceIndex references;
        Result(Path folder, Object stamp) throws IOException { this.folder = folder; this.stamp = stamp; this.index = ResultIndex.open(folder); }
        /** Who refers to what, read from the classes on first use. */
        synchronized ReferenceIndex references() throws IOException, InterruptedException {
            if (references == null) references = ReferenceIndex.ofJar(folder.resolve("classes.jar"), ReferenceIndex.Limits.defaults(), () -> false);
            return references;
        }
        Path folder() { return folder; }
        /** Versions saved by check_source, apart from everything the job wrote. */
        Path revised() { return folder.resolve("revised").resolve("sources"); }

        /** The internal name of the class {@code text} means: {@code a.b.C}, {@code a/b/C.java}, a nested {@code a.b.C.D} or a unique simple name. */
        String className(String text) {
            var classes = index.classes();
            String name = text.strip().replace('\\', '/'); if (name.endsWith(".java")) name = name.substring(0, name.length() - 5);
            if (classes.containsKey(name)) return name;
            String path = name.replace('.', '/');
            for (String form = path; ; ) {
                if (classes.containsKey(form)) return form;
                int slash = form.lastIndexOf('/'); if (slash < 0) break;
                form = form.substring(0, slash) + "$" + form.substring(slash + 1);
            }
            for (String known : classes.keySet()) if (index.originalName(known).equals(path)) return known;
            String last = path.substring(path.lastIndexOf('/') + 1);
            var same = classes.keySet().stream().filter(known -> simple(known).equalsIgnoreCase(last) || known.endsWith("$" + last)).limit(12).toList();
            if (same.size() == 1 && !path.contains("/")) return same.getFirst();
            throw new Tools.Problem("No class " + text + " in this result." + (same.isEmpty() ? " Use list_classes with `query` to find it." : " Did you mean: " + String.join(", ", same.stream().map(Results::dotted).toList()) + "?"));
        }
    }
    static String simple(String name) { return name.substring(name.lastIndexOf('/') + 1); }
    static String dotted(String name) { return name.replace('/', '.'); }

    private static final int KEPT = 4;
    private final Map<Path,Result> open = new LinkedHashMap<>(8, 0.75f, true);

    synchronized Result get(Path folder) throws IOException {
        Path report = folder.resolve("report.json");
        if (!Files.isRegularFile(report)) throw new Tools.Problem("Not a ClassRevive result folder (no report.json): " + folder);
        Object stamp = List.of(Files.size(report), Files.getLastModifiedTime(report).toMillis());
        var known = open.get(folder);
        if (known != null && known.stamp.equals(stamp)) return known;
        var result = new Result(folder, stamp);
        open.put(folder, result);
        if (open.size() > KEPT) open.remove(open.keySet().iterator().next());
        return result;
    }
}
