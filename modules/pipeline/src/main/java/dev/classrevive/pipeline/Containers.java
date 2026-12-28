package dev.classrevive.pipeline;

import dev.classrevive.model.Limits;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.*;
import org.objectweb.asm.ClassReader;

/**
 * Inputs that hold Java in something other than a jar: a folder of classes, a tar (alone or gzipped), an enterprise archive
 * (.ear), a runtime image made by jlink, or a zip whose classes sit below a folder that is not their package. Each is read
 * in memory and rewritten as a plain zip, with every class at the path its own name gives, so that everything after this
 * step sees a jar, or a zip of jars. Nothing is run, and nothing is written.
 */
final class Containers {
    private Containers() {}

    /** {@code zip}: the plain zip; {@code format}: what the input is; {@code facts}: what was taken from where, one line each. */
    record Unpacked(byte[] zip, String format, List<String> facts) {}

    static final int MAX_FOLDER_DEPTH = 64;
    private static final Pattern MODULE_JAR = Pattern.compile("<(?:\\w+:)?(?:ejb|java|connector)>\\s*([^<]+?)\\s*</");
    /** Build folders of tests: a class of the program with the same name goes first. */
    private static final Pattern TESTS = Pattern.compile("(^|/)(test-classes|test|androidTest|testFixtures|integrationTest)/");

    /** The input as a plain zip, or null when it is none of these. */
    static Unpacked open(byte[] b, String name) throws IOException {
        if (RuntimeImage.is(b)) return image(b);
        if (b.length > 18 && (b[0] & 0xff) == 0x1f && (b[1] & 0xff) == 0x8b && b[2] == 8) {
            byte[] inner = gunzip(b);
            if (tar(inner)) return rewritten(untar(inner), "gzip-compressed tar archive", new ArrayList<>());
            // A single gzipped file: whatever it is, identified as itself.
            var next = open(inner, name);
            return next != null ? new Unpacked(next.zip(), "gzip-compressed " + next.format(), next.facts()) : new Unpacked(inner, null, List.of("gzip: " + inner.length + " bytes unpacked"));
        }
        if (tar(b)) return rewritten(untar(b), "tar archive", new ArrayList<>());
        // A .jar is taken as it is, whatever its class paths: an obfuscator may have written them that way.
        if (b.length > 4 && b[0] == 'P' && b[1] == 'K' && !name.toLowerCase(Locale.ROOT).endsWith(".jar")) {
            var archives = InputIdentifier.archives(b, -1);
            if (archives.isEmpty() || archives.getFirst().offset() != 0) return null;
            var archive = archives.getFirst();
            boolean ear = false; int misplaced = 0, checked = 0;
            for (var entry : JavaBundle.entries(b, archive)) {
                String lower = entry.name().toLowerCase(Locale.ROOT);
                if (lower.equals("meta-inf/application.xml") || lower.endsWith(".war") && archive.classEntries() == 0) ear = true;
                if (archive.layoutClassEntries() > 0 && lower.endsWith(".class") && !entry.name().startsWith("META-INF/") && checked < 200) {
                    String own = className(data(b, archive, entry)); if (own == null) continue;
                    checked++; if (!entry.name().equals(own + ".class")) misplaced++;
                }
            }
            if (ear) return enterprise(files(b, archive));
            // A few misplaced classes are an obfuscator's or a tool's; a zip of a build folder has all of them below its root.
            if (checked > 0 && misplaced == checked) return rewritten(files(b, archive), "ZIP archive of a class folder", new ArrayList<>());
        }
        return null;
    }

    /** Whether a folder is one program: it has class files below its top, and no jar or other archive at the top. */
    static boolean classFolder(Path folder) throws IOException {
        try (var top = Files.list(folder)) { if (top.anyMatch(file -> Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && file.getFileName().toString().toLowerCase(Locale.ROOT).matches(InputIdentifier.ARCHIVE_NAMES))) return false; }
        try (var walk = Files.walk(folder, MAX_FOLDER_DEPTH)) { return walk.anyMatch(file -> file.toString().endsWith(".class") && !folder.equals(file.getParent()) && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)); }
        catch (UncheckedIOException unreadable) { throw unreadable.getCause(); }
    }
    static Unpacked folder(Path folder) throws IOException {
        var limits = Limits.defaults(); var files = new TreeMap<String,byte[]>(); long total = 0;
        try (var walk = Files.walk(folder, MAX_FOLDER_DEPTH)) {
            for (var iterator = walk.iterator(); iterator.hasNext(); ) {
                Path file = iterator.next();
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
                total += Files.size(file);
                if (files.size() >= limits.maxEntries() || total > limits.maxExpandedBytes()) throw new IOException("The folder is over the limit of " + limits.maxEntries() + " files or " + limits.maxExpandedBytes() + " bytes");
                files.put(folder.relativize(file).toString().replace('\\', '/'), Files.readAllBytes(file));
            }
        } catch (UncheckedIOException unreadable) { throw unreadable.getCause(); }
        return rewritten(files, "folder of class files", new ArrayList<>());
    }

    // ---- rewriting ----

    /** Every class at its own name's path, and the files of its root folder beside it; the first definition of a class wins. */
    private static Unpacked rewritten(SortedMap<String,byte[]> files, String format, List<String> facts) throws IOException {
        var out = new LinkedHashMap<String,byte[]>(); var roots = new TreeMap<String,Integer>(); int repeated = 0, unreadable = 0;
        var classes = files.keySet().stream().filter(path -> path.endsWith(".class")).sorted(Comparator.comparing((String path) -> TESTS.matcher(path).find()).thenComparing(Comparator.naturalOrder())).toList();
        // One module's descriptor belongs to the jar; those of several modules cannot share one.
        long modules = classes.stream().filter(path -> path.equals("module-info.class") || path.endsWith("/module-info.class") && !path.contains("META-INF/versions/")).count();
        for (String path : classes) {
            String own = className(files.get(path));
            if (own == null) { unreadable++; continue; }
            int versioned = path.indexOf("META-INF/versions/");
            if (versioned >= 0) { out.putIfAbsent(path.substring(versioned), files.get(path)); continue; }
            if (own.equals("module-info")) { if (modules == 1) out.put("module-info.class", files.get(path)); continue; }
            if (path.equals(own + ".class") || path.endsWith("/" + own + ".class")) roots.merge(path.substring(0, path.length() - own.length() - 6), 1, Integer::sum);
            if (out.putIfAbsent(own + ".class", files.get(path)) != null) repeated++;
        }
        // Longest root first, so that a file goes with the class folder it is in, not with one above it.
        var byLength = roots.keySet().stream().sorted(Comparator.comparingInt(String::length).reversed()).toList();
        for (var file : files.entrySet()) {
            if (file.getKey().endsWith(".class")) continue;
            String path = file.getKey();
            for (String root : byLength) if (path.startsWith(root)) { path = path.substring(root.length()); break; }
            out.putIfAbsent(path, file.getValue());
        }
        roots.forEach((root, count) -> facts.add("class folder " + (root.isEmpty() ? "(the top)" : NativeBinary.clean(root)) + ": " + count + " classes"));
        if (repeated > 0) facts.add(repeated + " class(es) defined again in another folder: the first is kept, the program's before its tests'");
        if (unreadable > 0) facts.add(unreadable + " .class file(s) are not class files and were left out");
        return new Unpacked(zip(out), format, List.copyOf(facts));
    }

    /**
     * An .ear: the classes of its modules (EJB and client jars, and each war's {@code WEB-INF/classes}) together, as the
     * program; the jars of its library folder and of the wars, kept as jars, for the class path.
     */
    private static Unpacked enterprise(SortedMap<String,byte[]> files) throws IOException {
        var out = new LinkedHashMap<String,byte[]>(); var facts = new ArrayList<String>(); int repeated = 0;
        byte[] descriptor = files.get("META-INF/application.xml"); var declared = new HashSet<String>();
        if (descriptor != null) { var matcher = MODULE_JAR.matcher(new String(descriptor, StandardCharsets.UTF_8)); while (matcher.find()) declared.add(matcher.group(1)); }
        for (var file : files.entrySet()) {
            String path = file.getKey(), lower = path.toLowerCase(Locale.ROOT);
            boolean war = lower.endsWith(".war"), module = war || lower.endsWith(".jar") && (declared.isEmpty() ? !path.contains("/") : declared.contains(path));
            if (!module) { out.putIfAbsent(path, file.getValue()); continue; }
            var archives = InputIdentifier.archives(file.getValue(), -1);
            if (archives.isEmpty() || archives.getFirst().offset() != 0) { facts.add("module " + NativeBinary.clean(path) + ": not a valid zip, left out"); continue; }
            int classes = 0;
            for (var entry : files(file.getValue(), archives.getFirst()).entrySet()) {
                String name = entry.getKey();
                if (war && name.startsWith("WEB-INF/classes/")) name = name.substring("WEB-INF/classes/".length());
                else if (war && name.endsWith(".class")) continue;
                else if (!name.endsWith(".class") || name.startsWith("META-INF/")) name = path.substring(0, path.length() - 4) + "/" + name;
                if (out.putIfAbsent(name, entry.getValue()) != null) { if (name.endsWith(".class")) repeated++; } else if (name.endsWith(".class")) classes++;
            }
            facts.add("module " + NativeBinary.clean(path) + ": " + classes + " classes");
        }
        if (repeated > 0) facts.add(repeated + " class(es) defined again in another module: the first is kept");
        return new Unpacked(zip(out), "enterprise archive (EAR)", List.copyOf(facts));
    }
    private static Unpacked image(byte[] b) throws IOException {
        var contents = RuntimeImage.read(b, Limits.defaults().maxExpandedBytes()); var facts = new ArrayList<String>();
        facts.add(contents.jdk() + " modules of the JDK itself, left out");
        facts.add(contents.modules().isEmpty() ? "no other module: the program is not in this file (look for its jars next to the runtime)" : "the program's modules: " + NativeBinary.clean(String.join(", ", contents.modules())));
        if (contents.unreadable() > 0) facts.add(contents.unreadable() + " file(s) use a compression this reader does not know and were left out");
        return new Unpacked(zip(contents.files()), "Java runtime image (jlink, lib/modules)", List.copyOf(facts));
    }

    // ---- reading ----

    private static SortedMap<String,byte[]> files(byte[] b, InputIdentifier.Archive archive) throws IOException {
        var files = new TreeMap<String,byte[]>(); long total = 0;
        for (var entry : JavaBundle.entries(b, archive)) {
            String name = entry.name().replace('\\', '/');
            if (name.endsWith("/") || !safe(name)) continue;
            total += entry.size(); if (total > Limits.defaults().maxExpandedBytes()) throw new IOException("The archive's files are over the " + Limits.defaults().maxExpandedBytes() + "-byte limit");
            byte[] data = data(b, archive, entry); if (data != null) files.putIfAbsent(name, data);
        }
        return files;
    }
    private static byte[] data(byte[] b, InputIdentifier.Archive archive, JavaBundle.Entry entry) { return (entry.flags() & 1) != 0 || entry.method() != 0 && entry.method() != 8 ? null : JavaBundle.data(b, archive, entry); }
    /** The class's own name, or null when these are not the bytes of a class with a usable one. */
    private static String className(byte[] data) {
        if (data == null || data.length < 10 || (data[0] & 0xff) != 0xca || (data[1] & 0xff) != 0xfe || (data[2] & 0xff) != 0xba || (data[3] & 0xff) != 0xbe) return null;
        try { String name = new ClassReader(data).getClassName(); return safe(name) ? name : null; } catch (RuntimeException corrupt) { return null; }
    }
    private static boolean safe(String path) {
        if (path.isEmpty() || path.startsWith("/") || path.indexOf('\0') >= 0) return false;
        for (String part : path.split("/", -1)) if (part.isEmpty() || part.equals(".") || part.equals("..")) return false;
        return true;
    }
    private static byte[] gunzip(byte[] b) throws IOException {
        long limit = Limits.defaults().maxInputBytes();
        try (var in = new GZIPInputStream(new ByteArrayInputStream(b))) {
            byte[] out = in.readNBytes((int) Math.min(limit + 1, Integer.MAX_VALUE - 8));
            if (out.length > limit) throw new IOException("The unpacked file exceeds the " + limit + "-byte limit");
            return out;
        } catch (ZipException | EOFException corrupt) { throw new IOException("Corrupt gzip file", corrupt); }
    }

    /** A tar's first header: its checksum (the sum of the header's bytes, its own field as spaces) is right. */
    private static boolean tar(byte[] b) { return b.length >= 1024 && b[0] != 0 && checksum(b, 0); }
    private static boolean checksum(byte[] b, int at) {
        long sum = 0; for (int i = 0; i < 512; i++) sum += i >= 148 && i < 156 ? ' ' : b[at + i] & 0xff;
        return sum == octal(b, at + 148, 8);
    }
    private static long octal(byte[] b, int at, int length) {
        if ((b[at] & 0x80) != 0) { long value = b[at] & 0x7f; for (int i = 1; i < length; i++) value = value << 8 | b[at + i] & 0xff; return value; }
        long value = 0; boolean digits = false;
        for (int i = at; i < at + length; i++) { int c = b[i]; if (c >= '0' && c <= '7') { value = value * 8 + c - '0'; digits = true; } else if (digits) break; else if (c != ' ' && c != 0) return -1; }
        return digits ? value : -1;
    }
    private static String text(byte[] b, int at, int length) { int end = at; while (end < at + length && b[end] != 0) end++; return new String(b, at, end - at, StandardCharsets.UTF_8); }
    /** The regular files of a tar (ustar, with GNU long names and pax paths); links and devices are not followed. */
    private static SortedMap<String,byte[]> untar(byte[] b) throws IOException {
        var files = new TreeMap<String,byte[]>(); String longName = null;
        for (long at = 0; at + 512 <= b.length && b[(int) at] != 0; ) {
            int head = (int) at; if (!checksum(b, head)) throw new IOException("Corrupt tar header at " + at);
            long size = octal(b, head + 124, 12); int type = b[head + 156];
            if (size < 0 || at + 512 + size > b.length) throw new IOException("Truncated tar archive");
            int data = head + 512;
            if (type == 'L') longName = text(b, data, (int) size);
            else if (type == 'x') { String path = pax(new String(b, data, (int) size, StandardCharsets.UTF_8)); if (path != null) longName = path; }
            else if (type != 'g') {
                String prefix = text(b, head + 257, 5).equals("ustar") && b[head + 262] == 0 ? text(b, head + 345, 155) : "", name = longName != null ? longName : (prefix.isEmpty() ? "" : prefix + "/") + text(b, head, 100);
                longName = null; while (name.startsWith("./")) name = name.substring(2);
                if ((type == '0' || type == 0) && safe(name)) { if (files.size() >= Limits.defaults().maxEntries()) throw new IOException("The archive has too many files"); files.put(name, Arrays.copyOfRange(b, data, data + (int) size)); }
            }
            at += 512 + (size + 511) / 512 * 512;
        }
        return files;
    }
    /** The path of a pax header, whose records are {@code "<length> <key>=<value>\n"}. */
    private static String pax(String records) { var matcher = Pattern.compile("(?:^|\\n)\\d+ path=([^\\n]*)").matcher(records); return matcher.find() ? matcher.group(1) : null; }

    private static byte[] zip(Map<String,byte[]> files) throws IOException {
        var out = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(out)) {
            // The manifest first, as jar tools write it.
            var names = new ArrayList<>(files.keySet()); if (names.remove("META-INF/MANIFEST.MF")) names.addFirst("META-INF/MANIFEST.MF");
            for (String name : names) { var entry = new ZipEntry(name); entry.setTime(0); zip.putNextEntry(entry); zip.write(files.get(name)); zip.closeEntry(); }
        }
        if (out.size() > Limits.defaults().maxInputBytes()) throw new IOException("The input's files exceed the " + Limits.defaults().maxInputBytes() + "-byte limit");
        return out.toByteArray();
    }
}
