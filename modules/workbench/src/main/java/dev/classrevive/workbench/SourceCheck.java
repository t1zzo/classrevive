package dev.classrevive.workbench;

import dev.classrevive.bytecode.ClassInspector;
import dev.classrevive.model.ClassInfo;
import dev.classrevive.selection.NestingForms;
import dev.classrevive.verification.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.zip.*;

/**
 * Checks a new version of one source file of a finished job against the original bytecode: javac compiles it with the other
 * original classes and the job's libraries on the class path, and each method body is compared with the one it stands for.
 * Nothing in the result changes; nothing of the target is loaded or run.
 */
public final class SourceCheck {
    /** {@code file}: relative source path; {@code classes}: per class of the file, what each method's comparison gave. */
    public record Result(String file, VerificationResult verification, List<ClassRoundTrip> classes, Map<String,String> differences) {
        public boolean compiled() { return verification.status() == VerificationResult.Status.COMPILED; }
        /** Compiles, declares every member, and every body does what the original's does. */
        public boolean proved() { return compiled() && verification.matchedSymbols() == verification.expectedSymbols() && different() == 0 && !classes.isEmpty(); }
        public int same() { return classes.stream().mapToInt(c -> c.identical() + c.equivalent()).sum(); }
        public int different() { return classes.stream().mapToInt(ClassRoundTrip::different).sum(); }
    }
    public static final int MAX_SOURCE_CHARS = 4 * 1024 * 1024;
    private SourceCheck() {}

    /** {@code file}: {@code a/b/C.java}, as the job wrote it; {@code extra}: libraries besides those the job had. */
    public static Result run(Path output, String file, String source, List<Path> extra, Duration timeout) throws IOException {
        if (source.length() > MAX_SOURCE_CHARS) throw new IllegalArgumentException("The source exceeds " + (MAX_SOURCE_CHARS >> 20) + " Mi characters");
        String family = NestingForms.family(file);
        Path classes = output.resolve("classes.jar"), work = Files.createTempDirectory("classrevive-check");
        try {
            Path own = work.resolve("own.jar"), others = work.resolve("others.jar");
            var infos = new ArrayList<ClassInfo>(); int rest = 0;
            // A family's other files ($ files an engine wrote apart) come from the selected sources, so its classes are all there.
            Path sources = Files.createDirectory(work.resolve("sources")), selected = output.resolve(ResultIndex.SELECTION).resolve("sources");
            var original = MethodRoundTrip.readJar(classes);
            try (var mine = new ZipOutputStream(Files.newOutputStream(own)); var theirs = new ZipOutputStream(Files.newOutputStream(others))) {
                for (var entry : original.entrySet()) {
                    boolean member = NestingForms.family(entry.getKey() + ".java").equals(family);
                    if (member) infos.add(new ClassInspector().inspect(entry.getValue())); else rest++;
                    var zip = member ? mine : theirs;
                    var item = new ZipEntry(entry.getKey() + ".class"); item.setTime(0); zip.putNextEntry(item); zip.write(entry.getValue()); zip.closeEntry();
                }
            }
            if (infos.isEmpty()) throw new IllegalArgumentException("No original class belongs to " + file);
            for (var info : infos) {
                Path sibling = selected.resolve(info.name() + ".java").normalize();
                if (!(info.name() + ".java").equals(file) && sibling.startsWith(selected) && Files.isRegularFile(sibling, LinkOption.NOFOLLOW_LINKS)) copy(sibling, sources.resolve(info.name() + ".java"));
            }
            Path target = sources.resolve(file).normalize();
            if (!target.startsWith(sources)) throw new IllegalArgumentException("Not a relative source path: " + file);
            Files.createDirectories(target.getParent());
            Files.writeString(target, source, StandardCharsets.UTF_8);
            var dependencies = new ArrayList<Path>(extra);
            Path libraries = output.resolve("project").resolve("lib");
            if (Files.isDirectory(libraries, LinkOption.NOFOLLOW_LINKS)) try (var list = Files.list(libraries)) {
                for (Path jar : list.filter(path -> path.toString().endsWith(".jar")).sorted().toList()) if (dependencies.size() < RequestLimits.MAX_DEPENDENCIES + 1) dependencies.add(jar);
            }
            if (rest > 0) dependencies.addFirst(others);
            Path compile = work.resolve("compile");
            var verification = new CompilerVerifier().verify(sources, compile, infos, timeout, dependencies, own);
            var differences = new LinkedHashMap<String,String>();
            for (var type : verification.roundTrip()) for (var method : type.methods()) if (method.outcome() == MethodRoundTrip.Outcome.DIFFERENT) {
                Path recompiled = compile.resolve("classes").resolve(type.className() + ".class");
                String context = Files.isRegularFile(recompiled) ? MethodRoundTrip.differenceContext(original.get(type.className()), Files.readAllBytes(recompiled), method.name(), method.descriptor(), 3) : "";
                differences.put(type.className().replace('/', '.') + "." + method.name() + method.descriptor(), context.isEmpty() ? method.reason() : context);
            }
            return new Result(file, verification, verification.roundTrip(), differences);
        } finally {
            try (var walk = Files.walk(work)) { for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path); }
            catch (IOException | UncheckedIOException ignored) { /* a leftover temporary folder holds only copies */ }
        }
    }
    private static void copy(Path from, Path to) throws IOException { Files.createDirectories(to.getParent()); Files.copy(from, to); }
}
