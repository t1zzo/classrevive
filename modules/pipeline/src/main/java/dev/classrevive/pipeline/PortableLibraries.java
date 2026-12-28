package dev.classrevive.pipeline;

import dev.classrevive.transforms.ClassRenamer;
import dev.classrevive.transforms.MappingFile;
import dev.classrevive.transforms.PortableNames;
import dev.classrevive.verification.MethodRoundTrip;
import dev.classrevive.verification.SyntheticMembers;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/**
 * {@link PortableNames} in a job: the plan, its lines in the mapping file, and copies of the libraries that carry the new
 * names, so javac finds in them what the recovered sources write. The user's files are only read.
 */
final class PortableLibraries {
    static final String LIBRARIES = "libraries";

    /** The plan for these classes; none when they need nothing, or cannot be read. */
    static PortableNames.Plan plan(Map<String,byte[]> classes, ClassRenamer.MemberPlan members, List<Path> libraries) {
        try {
            var uses = PortableNames.uses(classes);
            if (PortableNames.plan(uses, members, Set.of()).isEmpty()) return PortableNames.NONE;
            var declared = new HashSet<String>();
            for (Path library : libraries) for (byte[] bytes : read(library).values()) PortableNames.declared(bytes, declared);
            return PortableNames.plan(uses, members, declared);
        } catch (RuntimeException unreadable) { return PortableNames.NONE; }
    }

    /** A library that cannot be read here is left to the verifier, which reports it. */
    private static Map<String,byte[]> read(Path library) {
        try { return MethodRoundTrip.readJar(library); } catch (IOException | RuntimeException unreadable) { return Map.of(); }
    }

    static String mapping(PortableNames.Plan plan) {
        var text = new StringBuilder("option names = portable\n");
        if (plan.unnamedPackage() != null) text.append("option unnamed-package = ").append(plan.unnamedPackage(), 0, plan.unnamedPackage().length() - 1).append('\n');
        if (plan.nestAccess()) text.append("option nest-access = package\n");
        plan.methods().forEach((from, to) -> text.append("method *#").append(from).append(" = ").append(to).append('\n'));
        plan.fields().forEach((from, to) -> text.append("field *#").append(from).append(" = ").append(to).append('\n'));
        return text.toString();
    }

    /**
     * {@code libraries} with every one the plan changes, or whose hidden (synthetic) members the program calls, replaced by a
     * rewritten copy in {@code directory/libraries/}.
     * @param program the classes the engines read, with the plan applied
     */
    static List<Path> write(PortableNames.Plan plan, List<Path> libraries, Path directory, Path program) throws IOException {
        if (libraries.isEmpty()) return libraries;
        var synthetic = new SyntheticMembers(MethodRoundTrip.readJar(program));
        var result = new ArrayList<Path>(); int number = 0;
        for (Path library : libraries) {
            number++;
            var original = read(library); var renamed = synthetic.shown(plan.isEmpty() ? original : PortableNames.apply(plan, original));
            if (renamed == original) { result.add(library); continue; }
            Path copy = Files.createDirectories(directory.resolve(LIBRARIES)).resolve(number + "-" + library.getFileName());
            try (var zip = new ZipOutputStream(Files.newOutputStream(copy, StandardOpenOption.CREATE_NEW))) {
                for (var type : renamed.entrySet()) {
                    var entry = new ZipEntry(type.getKey() + ".class"); entry.setTime(0);
                    zip.putNextEntry(entry); zip.write(type.getValue()); zip.closeEntry();
                }
            }
            result.add(copy);
        }
        return List.copyOf(result);
    }

    static PortableNames.Plan read(Path output, String directory) throws IOException {
        Path file = output.resolve(directory).resolve("mapping.txt");
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return PortableNames.NONE;
        try {
            var plan = MappingFile.parse(Files.readAllBytes(file)).portable();
            return plan == null ? PortableNames.NONE : plan;
        } catch (IllegalArgumentException error) { throw new IOException("Invalid portable-name mapping: " + error.getMessage()); }
    }
    /** The plan a finished job recorded. */
    static PortableNames.Plan readPlan(Path output) throws IOException { return read(output, DecompilationJob.CASE_DIRECTORY); }

    private static List<String> copies(Path output) throws IOException {
        Path directory = output.resolve(DecompilationJob.CASE_DIRECTORY).resolve(LIBRARIES);
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return List.of();
        try (var files = Files.list(directory)) { return files.map(file -> file.getFileName().toString()).sorted().toList(); }
    }

    static String text(PortableNames.Plan plan, Path output) throws IOException {
        var text = new StringBuilder("Names Java source cannot write, renamed everywhere (mapping in " + DecompilationJob.CASE_DIRECTORY + "/mapping.txt):\n");
        if (plan.unnamedPackage() != null) text.append("  classes of the unnamed package, which a named package cannot refer to, moved to package ")
            .append(plan.unnamedPackage(), 0, plan.unnamedPackage().length() - 1).append('\n');
        if (plan.nestAccess()) text.append("  private members other files of the same nest use are visible in their package\n");
        plan.methods().forEach((from, to) -> text.append("  method ").append(from).append(" -> ").append(to).append('\n'));
        plan.fields().forEach((from, to) -> text.append("  field ").append(from).append(" -> ").append(to).append('\n'));
        var copies = copies(output);
        if (!copies.isEmpty()) text.append("  libraries copied for the compiler, with these names and the synthetic members the program calls shown: ").append(String.join(", ", copies)).append('\n');
        return text.toString();
    }

    /** Adds {@code everywhere} to the {@code portable_names} block. */
    static Map<String,Object> json(PortableNames.Plan plan, Path output, Map<String,Object> block) throws IOException {
        if (plan.isEmpty() && copies(output).isEmpty()) return block;
        var result = block == null ? new TreeMap<String,Object>() : new TreeMap<>(block);
        var data = new TreeMap<String,Object>();
        data.put("unnamed_package", plan.unnamedPackage() == null ? null : plan.unnamedPackage().substring(0, plan.unnamedPackage().length() - 1));
        data.put("methods", new TreeMap<>(plan.methods())); data.put("fields", new TreeMap<>(plan.fields()));
        data.put("nest_access", plan.nestAccess() ? "private members another file of the same nest uses are package-private" : null);
        data.put("rewritten_libraries", copies(output));
        result.put("everywhere", data); if (!plan.isEmpty()) result.putIfAbsent("mapping_file", DecompilationJob.CASE_DIRECTORY + "/mapping.txt");
        return result;
    }
    private PortableLibraries() {}
}
