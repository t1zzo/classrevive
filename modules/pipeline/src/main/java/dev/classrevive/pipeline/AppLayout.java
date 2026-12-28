package dev.classrevive.pipeline;

import dev.classrevive.bytecode.ClassInspector;
import dev.classrevive.model.Limits;
import java.io.*;
import java.util.*;
import java.util.zip.*;

/**
 * Phase 2DY: an application archive whose classes are not at its root: a Spring Boot jar ({@code BOOT-INF/classes}), a war
 * ({@code WEB-INF/classes}) or a jmod ({@code classes/}). It is read in memory, never run, and becomes two things:
 * <ul>
 * <li>a jar with the application's classes and resources at the root, which is what the job decompiles. Files outside the
 * class folder (web pages, {@code WEB-INF/web.xml}, the manifest) keep their path; classes outside it (Spring Boot's own
 * loader) are not the application and are left out and counted;</li>
 * <li>class-only jars with every library the archive carries ({@code BOOT-INF/lib}, {@code WEB-INF/lib},
 * {@code WEB-INF/lib-provided}), for the verifier's class path. Such an archive often holds more than the sixteen jars the
 * verifier takes, and libraries that repeat each other's classes, which it refuses: they are merged, and the first
 * definition of a class wins, as on the application's own class path. A class the verifier could not read is left out.</li>
 * </ul>
 */
final class AppLayout {
    private AppLayout() {}

    /** Below the intake limits (entries, bytes), so that a merged jar is always one the verifier can take. */
    static final int MAX_CLASSES_PER_JAR = 15_000;
    static final long MAX_CLASS_BYTES = 384L * 1024 * 1024, MAX_JAR_BYTES = 120L * 1024 * 1024;
    static final String LIBRARIES = "application-libraries";

    /**
     * {@code root}: the class folder taken; {@code jar}: the application's classes and resources; {@code libraries}: merged
     * library jars by name; {@code merged}: the archive's library jars in them; {@code leftOff}: library jars not used, each
     * with its reason; {@code outside}: class entries outside the class folder; {@code repeated}: library classes left out because
     * the application or an earlier library defines them.
     */
    record Contents(String root, byte[] jar, int classes, int resources, int outside, SortedMap<String,byte[]> libraries,
                    List<String> merged, List<String> leftOff, int libraryClasses, int repeated) {}

    /** The class folder of a layout {@link InputIdentifier} names. */
    static String root(String layout) {
        return switch (layout) { case "spring-boot" -> "BOOT-INF/classes/"; case "war" -> "WEB-INF/classes/"; default -> "classes/"; };
    }

    static boolean library(String name) {
        return name.toLowerCase(Locale.ROOT).endsWith(".jar")
            && (name.startsWith("BOOT-INF/lib/") || name.startsWith("WEB-INF/lib/") || name.startsWith("WEB-INF/lib-provided/"));
    }

    /** {@code given}: class entries the caller's own JARs define; a library's definition of the same class is left out. */
    static Contents read(byte[] b, InputIdentifier.Archive archive, Set<String> given) throws IOException {
        String root = root(archive.layout());
        var limits = Limits.defaults();
        var entries = JavaBundle.entries(b, archive);
        var out = new ByteArrayOutputStream();
        var written = new HashSet<String>();
        var own = new HashSet<String>();
        int classes = 0, resources = 0, outside = 0;
        long expanded = 0;
        try (var zip = new ZipOutputStream(out)) {
            // The class folder first: where a file of the same path exists outside it, the application's own is kept.
            for (boolean inside : new boolean[] {true, false}) for (var entry : entries) {
                if (entry.name().endsWith("/") || entry.name().startsWith(root) != inside || library(entry.name())) continue;
                String name = inside ? entry.name().substring(root.length()) : entry.name();
                boolean isClass = name.endsWith(".class");
                if (!inside && isClass) { outside++; continue; }
                if (name.isEmpty() || !written.add(name)) continue;
                expanded += entry.size();
                if (expanded > limits.maxExpandedBytes()) throw new IOException("The application's files are over the " + limits.maxExpandedBytes() + "-byte limit");
                byte[] data = bytes(b, archive, entry);
                if (data == null) {
                    if (isClass) throw new IOException("Unreadable class entry: " + NativeBinary.clean(entry.name()));
                    continue;
                }
                put(zip, name, data);
                if (isClass) { classes++; own.add(name); } else resources++;
            }
        }
        own.addAll(given);
        var libraries = libraries(b, archive, entries, own, false);
        return new Contents(root, out.toByteArray(), classes, resources, outside, libraries.jars, List.copyOf(libraries.merged),
            List.copyOf(libraries.leftOff), libraries.classes, libraries.repeated);
    }

    /**
     * A jar with the program's classes at its root and its libraries as jars inside (Eclipse's "jar in jar", a mod loader's
     * {@code META-INF/jars}, an unpacked .ear): the jar as it is, and those libraries merged as above.
     */
    static Contents carried(byte[] b, InputIdentifier.Archive archive, Set<String> given) throws IOException {
        var entries = JavaBundle.entries(b, archive);
        var own = new HashSet<>(given); int classes = 0, resources = 0;
        for (var entry : entries) if (entry.name().endsWith(".class")) { own.add(entry.name()); classes++; } else if (!entry.name().endsWith("/")) resources++;
        var libraries = libraries(b, archive, entries, own, true);
        return new Contents("its root", Arrays.copyOfRange(b, (int) archive.offset(), (int) (archive.offset() + archive.length())), classes, resources, 0,
            libraries.jars, List.copyOf(libraries.merged), List.copyOf(libraries.leftOff), libraries.classes, libraries.repeated);
    }

    private static Libraries libraries(byte[] b, InputIdentifier.Archive archive, List<JavaBundle.Entry> entries, Set<String> own, boolean anywhere) throws IOException {
        var libraries = new Libraries(own);
        for (var entry : entries) {
            if (!(anywhere ? entry.name().toLowerCase(Locale.ROOT).endsWith(".jar") : library(entry.name()))) continue;
            byte[] jar = entry.size() > Limits.defaults().maxInputBytes() ? null : bytes(b, archive, entry);
            libraries.add(entry.name(), jar);
        }
        libraries.close();
        return libraries;
    }

    private static byte[] bytes(byte[] b, InputIdentifier.Archive archive, JavaBundle.Entry entry) {
        return (entry.flags() & 1) != 0 || entry.method() != 0 && entry.method() != 8 ? null : JavaBundle.data(b, archive, entry);
    }

    private static void put(ZipOutputStream zip, String name, byte[] data) throws IOException {
        var item = new ZipEntry(name); item.setTime(0);
        zip.putNextEntry(item); zip.write(data); zip.closeEntry();
    }

    /** The merged library jars as they are filled, in the archive's order. */
    private static final class Libraries {
        final SortedMap<String,byte[]> jars = new TreeMap<>();
        final List<String> merged = new ArrayList<>(), leftOff = new ArrayList<>();
        private final Set<String> taken = new HashSet<>();
        private ByteArrayOutputStream buffer;
        private ZipOutputStream zip;
        private int inJar;
        private long expanded, compressed;
        int classes, repeated;

        Libraries(Set<String> own) { taken.addAll(own); }

        void add(String name, byte[] jar) throws IOException {
            if (jar == null) { leftOff.add(name + " (unreadable)"); return; }
            if (expanded + jar.length > MAX_CLASS_BYTES || compressed + (buffer == null ? 0 : buffer.size()) + jar.length > MAX_JAR_BYTES) {
                leftOff.add(name + " (over the library byte budget)"); return;
            }
            int before = classes, seen = 0;
            try (var in = new ZipInputStream(new ByteArrayInputStream(jar))) {
                for (ZipEntry entry; (entry = in.getNextEntry()) != null; ) {
                    String path = entry.getName();
                    // Multi-release variants and module descriptors are not class path types (DependencyClasspath drops them too).
                    if (!path.endsWith(".class") || path.startsWith("META-INF/") || path.endsWith("module-info.class")) continue;
                    seen++;
                    if (taken.contains(path)) { repeated++; continue; }
                    byte[] data = in.readNBytes(Limits.defaults().maxEntryBytes() + 1);
                    if (data.length > Limits.defaults().maxEntryBytes() || !readable(path, data)) continue;
                    if (expanded + data.length > MAX_CLASS_BYTES) { leftOff.add(name + " (in part: over the library byte budget)"); break; }
                    if (inJar == MAX_CLASSES_PER_JAR) close();
                    if (zip == null) { buffer = new ByteArrayOutputStream(); zip = new ZipOutputStream(buffer); }
                    put(zip, path, data);
                    taken.add(path); expanded += data.length; inJar++; classes++;
                }
            } catch (ZipException | EOFException | IllegalArgumentException corrupt) {
                if (classes == before) { leftOff.add(name + " (not a valid zip)"); return; }
            }
            if (classes > before) merged.add(name);
            else leftOff.add(name + (seen == 0 ? " (no classes)" : " (every class already defined, or unreadable)"));
        }

        void close() throws IOException {
            if (zip == null) return;
            zip.close();
            jars.put(LIBRARIES + (jars.isEmpty() ? "" : "-" + (jars.size() + 1)) + ".jar", buffer.toByteArray());
            compressed += buffer.size();
            zip = null; buffer = null; inJar = 0;
        }

        /** The verifier rejects a whole jar for one class it cannot parse or whose path is not its name. */
        private static boolean readable(String path, byte[] data) {
            try { return path.equals(new ClassInspector().inspect(data).name() + ".class"); }
            catch (IllegalArgumentException invalid) { return false; }
        }
    }

    static Map<String,Object> json(Contents contents) {
        var data = new TreeMap<String,Object>();
        data.put("class_folder", contents.root()); data.put("classes", (long) contents.classes()); data.put("resources", (long) contents.resources());
        data.put("classes_outside_left_out", (long) contents.outside()); data.put("libraries_merged", contents.merged());
        data.put("libraries_left_off", contents.leftOff()); data.put("library_classes", (long) contents.libraryClasses());
        data.put("library_classes_repeated", (long) contents.repeated()); data.put("library_jars", List.copyOf(contents.libraries().keySet()));
        return data;
    }

    static String text(Contents contents) {
        return "the application's " + contents.classes() + " classes and " + contents.resources() + " resource(s) from " + contents.root()
            + (contents.outside() == 0 ? "" : "; " + contents.outside() + " class(es) outside it (a launcher's own) left out") + ". Class path for verification: "
            + (contents.merged().isEmpty() ? "none in the archive" : contents.merged().size() + " bundled librar" + (contents.merged().size() == 1 ? "y" : "ies")
                + ", " + contents.libraryClasses() + " classes, merged into " + String.join(", ", contents.libraries().keySet())
                + (contents.repeated() == 0 ? "" : " (" + contents.repeated() + " repeated class(es): the first definition is kept)"))
            + (contents.leftOff().isEmpty() ? "" : ". Left off: " + NativeBinary.clean(String.join(", ", contents.leftOff().stream().limit(40).toList()))) + ".";
    }
}
