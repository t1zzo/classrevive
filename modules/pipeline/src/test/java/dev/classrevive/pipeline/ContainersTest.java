package dev.classrevive.pipeline;

import dev.classrevive.pipeline.InputIdentifier.Verdict;
import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static dev.classrevive.pipeline.ExecutableFixtures.zip;
import static org.junit.jupiter.api.Assertions.*;

/** Inputs that are not jars but hold Java, written by the test itself and only read as bytes. */
class ContainersTest {
    @TempDir Path directory;

    private static Map<String,byte[]> entries(byte[] jar) throws IOException {
        var entries = new TreeMap<String,byte[]>();
        try (var in = new ZipInputStream(new ByteArrayInputStream(jar))) { for (ZipEntry entry; (entry = in.getNextEntry()) != null; ) entries.put(entry.getName(), in.readAllBytes()); }
        return entries;
    }
    private static byte[] type(String name) throws IOException { return entries(JavaBundleTest.classes(null, name)).get(name + ".class"); }
    private Path write(String name, byte[] data) throws IOException { Path file = directory.resolve(name); Files.createDirectories(file.getParent()); return Files.write(file, data); }

    @Test void aBuildFolderIsOneProgram() throws Exception {
        write("build/classes/java/test/app/Main.class", type("app/Main")); write("build/classes/java/test/app/MainTest.class", type("app/MainTest"));
        write("build/classes/java/main/app/Main.class", type("app/Main")); write("build/classes/java/main/app/Main$Part.class", type("app/Main$Part")); write("build/classes/java/main/app/icon.png", new byte[] {1});
        write("build/classes/kotlin/main/app/Extra.class", type("app/Extra")); write("build/libs/dep.jar", JavaBundleTest.classes(null, "dep/D")); write("build/notes.txt", new byte[] {2}); write("build/bad.class", new byte[] {1, 2, 3});
        Path folder = directory.resolve("build"); assertTrue(InputIdentifier.classFolder(folder)); assertFalse(InputIdentifier.direct(folder));
        var identified = InputIdentifier.identify(folder); assertEquals(Verdict.JAVA_ARCHIVE, identified.verdict(), identified.text());
        assertTrue(identified.text().contains("class folder classes/java/main/: 2 classes") && identified.text().contains("1 class(es) defined again"), identified.text());
        var resolved = InputIdentifier.resolve(folder);
        assertEquals(Set.of("app/Main.class", "app/MainTest.class", "app/Main$Part.class", "app/Extra.class", "app/icon.png", "libs/dep.jar", "notes.txt"), entries(resolved.bytes()).keySet());
        assertEquals(Set.of("dep/D.class"), entries(resolved.classpath().get("application-libraries.jar")).keySet());
        // One module's descriptor goes to the root; the descriptors of two modules cannot share a jar.
        write("build/classes/java/main/module-info.class", type("module-info")); write("build/classes/java/main/META-INF/versions/11/app/Main.class", type("app/Main"));
        assertTrue(entries(InputIdentifier.resolve(folder).bytes()).keySet().containsAll(Set.of("module-info.class", "META-INF/versions/11/app/Main.class")));
        write("build/classes/other/main/module-info.class", type("module-info")); assertFalse(entries(InputIdentifier.resolve(folder).bytes()).containsKey("module-info.class"));
        identified = InputIdentifier.identify(folder);
        assertEquals(identified.sha256(), InputIdentifier.identify(folder).sha256(), "the same files give the same bytes");

        // A folder of inputs is not a program: they are taken one by one, as before.
        write("inputs/a.jar", JavaBundleTest.classes(null, "a/A")); write("inputs/sub/B.class", type("B")); assertFalse(InputIdentifier.classFolder(directory.resolve("inputs")));
        write("loose/A.class", type("A")); write("loose/B.class", type("B")); assertFalse(InputIdentifier.classFolder(directory.resolve("loose")));
        assertThrows(IOException.class, () -> InputIdentifier.identify(directory.resolve("loose")));
    }

    /** A ustar header and its data; {@code long} names go through a GNU 'L' entry. */
    private static byte[] tar(Map<String,byte[]> files) throws IOException {
        var out = new ByteArrayOutputStream();
        for (var file : files.entrySet()) {
            if (file.getKey().length() > 99) member(out, "././@LongLink", (file.getKey() + "\0").getBytes(StandardCharsets.UTF_8), 'L');
            member(out, file.getKey(), file.getValue(), '0');
        }
        out.write(new byte[1024]); return out.toByteArray();
    }
    private static void member(ByteArrayOutputStream out, String name, byte[] data, char type) throws IOException {
        byte[] head = new byte[512]; byte[] bytes = name.getBytes(StandardCharsets.UTF_8); System.arraycopy(bytes, 0, head, 0, Math.min(bytes.length, 99));
        put(head, 100, "0000644\0"); put(head, 124, String.format("%011o\0", data.length)); put(head, 148, "        "); head[156] = (byte) type; put(head, 257, "ustar\00000");
        int sum = 0; for (byte b : head) sum += b & 0xff; put(head, 148, String.format("%06o\0 ", sum));
        out.write(head); out.write(data); out.write(new byte[(512 - data.length % 512) % 512]);
    }
    private static void put(byte[] head, int at, String text) { byte[] bytes = text.getBytes(StandardCharsets.US_ASCII); System.arraycopy(bytes, 0, head, at, bytes.length); }
    private static byte[] gzip(byte[] data) throws IOException { var out = new ByteArrayOutputStream(); try (var zip = new GZIPOutputStream(out)) { zip.write(data); } return out.toByteArray(); }

    @Test void aTarOfJarsIsABundleAndAGzippedJarIsAJar() throws Exception {
        String deep = "app-1.0/" + "very-long-folder-name/".repeat(5) + "extra.jar";
        var files = new LinkedHashMap<String,byte[]>(); files.put("./app-1.0/app.jar", JavaBundleTest.classes("app.Main", "app/Main", "app/Two")); files.put(deep, JavaBundleTest.classes(null, "x/X")); files.put("../escape.jar", JavaBundleTest.classes(null, "bad/B", "bad/C", "bad/D"));
        for (Path file : List.of(write("app.tar", tar(files)), write("app.tar.gz", gzip(tar(files))))) {
            var resolved = InputIdentifier.resolve(file); assertEquals(Verdict.JAVA_BUNDLE, resolved.identification().verdict()); assertEquals("app-1.0/app.jar", resolved.entry());
            assertEquals(Set.of(deep), resolved.classpath().keySet()); assertEquals(Files.size(file), resolved.identification().size());
        }
        byte[] jar = JavaBundleTest.classes(null, "p/A"); var single = InputIdentifier.resolve(write("a.jar.gz", gzip(jar)));
        assertArrayEquals(jar, single.bytes()); assertTrue(single.identification().format().startsWith("gzip-compressed file"), single.identification().format());
        byte[] cut = Arrays.copyOf(tar(files), 1030); assertThrows(IOException.class, () -> InputIdentifier.identify(write("cut.tar", cut)));
    }

    @Test void anEarGivesTheClassesOfItsModules() throws Exception {
        byte[] war = zip(Map.of("WEB-INF/classes/web/Servlet.class", type("web/Servlet"), "WEB-INF/lib/w.jar", JavaBundleTest.classes(null, "w/W"), "index.jsp", new byte[] {1}, "applet/A.class", type("A")));
        String xml = "<application><module><ejb>beans.jar</ejb></module><module><web><web-uri>shop.war</web-uri></web></module></application>";
        byte[] ear = zip(Map.of("META-INF/application.xml", xml.getBytes(), "beans.jar", JavaBundleTest.classes(null, "ejb/Bean"), "util.jar", JavaBundleTest.classes(null, "u/U"), "lib/l.jar", JavaBundleTest.classes(null, "l/L"), "shop.war", war));
        var resolved = InputIdentifier.resolve(write("shop.ear", ear)); var names = entries(resolved.bytes()).keySet();
        assertEquals(Verdict.JAVA_ARCHIVE, resolved.identification().verdict()); assertTrue(names.containsAll(Set.of("ejb/Bean.class", "web/Servlet.class", "shop/index.jsp", "util.jar", "lib/l.jar", "shop/WEB-INF/lib/w.jar")), names.toString()); assertFalse(names.contains("A.class"));
        assertEquals(Set.of("u/U.class", "l/L.class", "w/W.class"), entries(resolved.classpath().get("application-libraries.jar")).keySet());
    }

    @Test void anAndroidLibraryAndAMisplacedZipAreRead() throws Exception {
        byte[] aar = zip(Map.of("AndroidManifest.xml", new byte[] {1}, "classes.jar", JavaBundleTest.classes(null, "lib/View"), "libs/dep.jar", JavaBundleTest.classes(null, "d/A", "d/B")));
        var library = InputIdentifier.resolve(write("view.aar", aar)); assertEquals("classes.jar", library.entry()); assertEquals(Set.of("libs/dep.jar"), library.classpath().keySet());
        byte[] zipped = zip(Map.of("out/production/app/p/A.class", type("p/A"), "out/production/app/p/a.txt", new byte[] {1}));
        assertEquals(Set.of("p/A.class", "p/a.txt"), entries(InputIdentifier.resolve(write("out.zip", zipped)).bytes()).keySet());
        // Under the name .jar the paths stay as they are: an obfuscator may have chosen them.
        assertTrue(InputIdentifier.direct(write("odd.jar", zipped)));
    }

    @Test void aJarThatCarriesLibrariesGivesThemToTheVerifier() throws Exception {
        byte[] jar = zip(Map.of("app/Main.class", type("app/Main"), "META-INF/jars/one.jar", JavaBundleTest.classes(null, "one/A", "app/Main"), "META-INF/jars/broken.jar", new byte[] {1}));
        Path file = write("mod.jar", jar); assertFalse(InputIdentifier.direct(file));
        var resolved = InputIdentifier.resolve(file); assertArrayEquals(jar, resolved.bytes(), "the jar itself is not rewritten");
        assertEquals(Set.of("one/A.class"), entries(resolved.classpath().get("application-libraries.jar")).keySet()); assertEquals(1, resolved.leftOff().size());
        // A jar only the JDK can open is taken as it is, as before.
        byte[] prefixed = jar.clone(); prefixed[30] ^= 1; assertTrue(InputIdentifier.direct(write("strange.jar", prefixed)));
    }

    /** A runtime image as jlink lays it out, in either byte order, with a stored, a zip-compressed and an unknown resource. */
    private static byte[] image(ByteOrder order) throws IOException {
        var strings = new ByteArrayOutputStream(); var at = new HashMap<String,Integer>();
        for (String text : List.of("", "java.base", "java/lang", "Object", "class", "com.acme.app", "acme", "Main", "Part", "module-info", "zip", "compact-cp", "Odd")) { at.put(text, strings.size()); strings.write(text.getBytes()); strings.write(0); }
        var resources = new ByteArrayOutputStream(); var locations = new ByteArrayOutputStream(); locations.write(0); var offsets = new ArrayList<Integer>();
        Object[][] files = {{"java.base", "java/lang", "Object", type("java/lang/Object"), null}, {"com.acme.app", "acme", "Main", type("acme/Main"), null}, {"com.acme.app", "acme", "Part", type("acme/Part"), "zip"}, {"com.acme.app", "acme", "Odd", type("acme/Odd"), "compact-cp"}, {"com.acme.app", "", "module-info", type("module-info"), null}};
        for (var file : files) {
            byte[] data = (byte[]) file[3], stored = data; int position = resources.size();
            if (file[4] != null) {
                var packed = new ByteArrayOutputStream(); try (var deflate = new DeflaterOutputStream(packed)) { deflate.write(data); }
                stored = ByteBuffer.allocate(29 + packed.size()).order(order).putInt(0xCAFEFAFA).putLong(packed.size()).putLong(data.length).putInt(at.get(file[4])).putInt(0).put((byte) 1).put(packed.toByteArray()).array();
            }
            resources.write(stored); offsets.add(locations.size());
            long[] values = {0, at.get(file[0]), at.get(file[1]), at.get(file[2]), at.get("class"), position, file[4] == null ? 0 : stored.length, data.length};
            for (int kind = 1; kind < 8; kind++) { locations.write(kind << 3 | 3); locations.write(ByteBuffer.allocate(4).putInt((int) values[kind]).array()); }
            locations.write(0);
        }
        var out = ByteBuffer.allocate(28 + 8 * files.length + locations.size() + strings.size() + resources.size()).order(order);
        out.putInt(0xCAFEDADA).putInt(1 << 16).putInt(0).putInt(files.length).putInt(files.length).putInt(locations.size()).putInt(strings.size());
        for (int i = 0; i < files.length; i++) out.putInt(0);
        offsets.forEach(out::putInt); return out.put(locations.toByteArray()).put(strings.toByteArray()).put(resources.toByteArray()).array();
    }

    @Test void aRuntimeImageGivesTheProgramsModules() throws Exception {
        for (var order : List.of(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            var resolved = InputIdentifier.resolve(write("modules", image(order))); var found = entries(resolved.bytes());
            assertEquals(Set.of("acme/Main.class", "acme/Part.class"), found.keySet()); assertArrayEquals(type("acme/Part"), found.get("acme/Part.class"));
            String text = resolved.identification().text(); assertTrue(text.contains("the program's modules: com.acme.app") && text.contains("1 file(s) use a compression"), text);
        }
        byte[] corrupt = image(ByteOrder.LITTLE_ENDIAN); corrupt[16] = 0x7f; corrupt[18] = 0x7f; assertThrows(IOException.class, () -> InputIdentifier.identify(write("corrupt", corrupt)));
    }
    /** The format as this JDK's own jlink wrote it. */
    @Test void theRunningJdksImageIsReadAndHoldsNoProgram() throws Exception {
        Path modules = Path.of(System.getProperty("java.home"), "lib", "modules"); org.junit.jupiter.api.Assumptions.assumeTrue(Files.isRegularFile(modules) && Files.size(modules) < 256L * 1024 * 1024);
        var contents = RuntimeImage.read(Files.readAllBytes(modules), 1L << 29); assertTrue(contents.jdk() > 50, "modules: " + contents.jdk()); assertTrue(contents.files().isEmpty(), contents.modules().toString()); assertEquals(0, contents.unreadable());
    }
}
