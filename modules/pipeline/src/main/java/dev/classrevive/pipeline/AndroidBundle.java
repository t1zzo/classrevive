package dev.classrevive.pipeline;

import dev.classrevive.model.Limits;
import java.io.*;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.*;

/**
 * Phase 2DZ: the Dalvik bytecode of an Android App Bundle ({@code .aab}) or a set of split APKs ({@code .apks}, {@code .xapk},
 * {@code .apkm}), gathered into one archive of {@code classes.dex}, {@code classes2.dex}, ... that dex2jar's worker converts
 * like an APK's. Read in memory as data; nothing is built, installed or run.
 * <ul>
 * <li>App bundle: {@code base/dex/} first, then each feature module's {@code <module>/dex/} by name.</li>
 * <li>Split APKs: the root dex files of the base APK first, then of the other splits by name. In a set bundletool wrote, only
 * {@code universal.apk} is taken when it is there, else {@code splits/}, else the first standalone APK: the others hold the same
 * code for other devices.</li>
 * </ul>
 * A class defined twice keeps its first definition, as the conversion of an APK does.
 */
final class AndroidBundle {
    private AndroidBundle() {}

    static final int MAX_DEX_FILES = 200;
    private static final Pattern MODULE_DEX = Pattern.compile("([^/]+)/dex/classes(\\d*)\\.dex");
    private static final Pattern ROOT_DEX = Pattern.compile("classes(\\d*)\\.dex");

    /**
     * {@code dex}: the gathered archive, or null when no dex file could be read; {@code sources}: where each of its entries came
     * from, in order; {@code base}: the base APK's bytes (its manifest and native libraries), or null for an app bundle;
     * {@code problems}: nested APKs and dex files that could not be read.
     */
    record Contents(byte[] dex, List<String> sources, String baseName, byte[] base, List<String> problems) {}

    private record Dex(String source, byte[] bytes) {}

    static Contents read(byte[] b, InputIdentifier.Archive archive) throws IOException {
        var problems = new ArrayList<String>();
        var dexes = new ArrayList<Dex>();
        var entries = JavaBundle.entries(b, archive);
        if (archive.android().bundleDex() > 0) {
            // The base module first, then the feature modules by name; within a module, classes.dex, classes2.dex, ...
            var modules = new TreeMap<String,JavaBundle.Entry>();
            for (var entry : entries) {
                var name = MODULE_DEX.matcher(entry.name());
                if (name.matches()) modules.put((name.group(1).equals("base") ? "0" : "1" + name.group(1)) + "/" + order(name.group(2)), entry);
            }
            for (var entry : modules.values()) add(dexes, entry.name(), b, archive, entry, problems);
            return new Contents(pack(dexes), sources(dexes), null, null, problems);
        }
        String baseName = null;
        byte[] base = null;
        long expanded = 0;
        for (var entry : apks(entries)) {
            String name = NativeBinary.clean(entry.name());
            expanded += entry.size();
            byte[] apk = entry.size() > Limits.defaults().maxInputBytes() || expanded > Limits.defaults().maxExpandedBytes() || encrypted(entry)
                ? null : JavaBundle.data(b, archive, entry);
            if (apk == null) { problems.add(name + ": not read (encrypted, over the limits, or its data does not inflate)"); continue; }
            final byte[] bytes = apk;
            var inner = InputIdentifier.archives(bytes, -1).stream().filter(a -> a.offset() == 0 && a.length() == bytes.length).findFirst().orElse(null);
            if (inner == null) { problems.add(name + ": not a valid zip"); continue; }
            var roots = new TreeMap<String,JavaBundle.Entry>();
            for (var item : JavaBundle.entries(bytes, inner)) {
                var dex = ROOT_DEX.matcher(item.name());
                if (dex.matches()) roots.put(order(dex.group(1)), item);
            }
            if (roots.isEmpty()) continue; // a configuration split: native libraries, resources or a language
            if (base == null) { base = bytes; baseName = entry.name(); }
            for (var item : roots.values()) add(dexes, entry.name() + "!/" + item.name(), bytes, inner, item, problems);
        }
        return new Contents(pack(dexes), sources(dexes), baseName, base, problems);
    }

    /** The APKs to read, the likely base first (see the class comment). */
    static List<JavaBundle.Entry> apks(List<JavaBundle.Entry> entries) {
        var apks = entries.stream().filter(entry -> entry.name().toLowerCase(Locale.ROOT).endsWith(".apk")).toList();
        var universal = apks.stream().filter(entry -> JavaBundle.base(entry.name()).equalsIgnoreCase("universal.apk")).toList();
        if (!universal.isEmpty()) return List.of(universal.getFirst());
        var order = Comparator.comparingInt((JavaBundle.Entry entry) -> rank(JavaBundle.base(entry.name()).toLowerCase(Locale.ROOT)))
            .thenComparing(JavaBundle.Entry::name);
        var splits = apks.stream().filter(entry -> entry.name().startsWith("splits/")).sorted(order).toList();
        if (!splits.isEmpty()) return splits;
        var standalone = apks.stream().filter(entry -> entry.name().startsWith("standalones/")).sorted(order).toList();
        if (!standalone.isEmpty() && standalone.size() == apks.size()) return List.of(standalone.getFirst());
        return apks.stream().sorted(order).toList();
    }

    private static int rank(String name) {
        if (name.equals("base.apk") || name.equals("base-master.apk")) return 0;
        return name.startsWith("split_") || name.startsWith("split-") || name.startsWith("config.") ? 3 : name.startsWith("base") ? 1 : 2;
    }

    /** classes.dex before classes2.dex, classes3.dex, ... in number order. */
    private static String order(String number) {
        return number.isEmpty() ? "0000000001" : "0".repeat(Math.max(0, 10 - number.length())) + number;
    }

    private static boolean encrypted(JavaBundle.Entry entry) { return (entry.flags() & 1) != 0 || entry.method() != 0 && entry.method() != 8; }

    private static void add(List<Dex> dexes, String source, byte[] b, InputIdentifier.Archive archive, JavaBundle.Entry entry, List<String> problems) {
        long total = entry.size();
        for (var dex : dexes) total += dex.bytes().length;
        byte[] bytes = dexes.size() >= MAX_DEX_FILES || total > Limits.defaults().maxExpandedBytes() || encrypted(entry) ? null : JavaBundle.data(b, archive, entry);
        if (bytes == null) problems.add(NativeBinary.clean(source) + ": not read (encrypted, over the limits, or its data does not inflate)");
        else dexes.add(new Dex(source, bytes));
    }

    private static List<String> sources(List<Dex> dexes) { return dexes.stream().map(Dex::source).toList(); }

    private static byte[] pack(List<Dex> dexes) throws IOException {
        if (dexes.isEmpty()) return null;
        var out = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(out)) {
            zip.setLevel(Deflater.BEST_SPEED);
            int index = 1;
            for (var dex : dexes) {
                var item = new ZipEntry(index == 1 ? "classes.dex" : "classes" + index + ".dex"); item.setTime(0);
                zip.putNextEntry(item); zip.write(dex.bytes()); zip.closeEntry();
                index++;
            }
        }
        return out.toByteArray();
    }
}
