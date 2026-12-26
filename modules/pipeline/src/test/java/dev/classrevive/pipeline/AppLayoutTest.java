package dev.classrevive.pipeline;

import dev.classrevive.pipeline.InputIdentifier.Verdict;
import java.io.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.zip.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static dev.classrevive.pipeline.ExecutableFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

/** Phase 2DY: archives with an application layout, written by the test itself and only read as bytes. */
class AppLayoutTest {
    @TempDir Path directory;

    private static Map<String,byte[]> entries(byte[] jar) throws IOException {
        var entries = new TreeMap<String,byte[]>();
        try (var in = new ZipInputStream(new ByteArrayInputStream(jar))) {
            for (ZipEntry entry; (entry = in.getNextEntry()) != null; ) entries.put(entry.getName(), in.readAllBytes());
        }
        return entries;
    }
    private static byte[] type(String name) throws IOException { return entries(JavaBundleTest.classes(null, name)).get(name + ".class"); }

    private byte[] springBoot() throws IOException {
        var boot = new TreeMap<String,byte[]>();
        boot.put("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\nStart-Class: app.Main\r\n\r\n".getBytes());
        boot.put("org/springframework/boot/loader/launch/JarLauncher.class", type("org/springframework/boot/loader/launch/JarLauncher"));
        boot.put("BOOT-INF/classes/app/Main.class", type("app/Main"));
        boot.put("BOOT-INF/classes/application.yml", new byte[] {1, 2, 3});
        boot.put("BOOT-INF/lib/one.jar", JavaBundleTest.classes(null, "one/A", "shared/S"));
        boot.put("BOOT-INF/lib/two.jar", JavaBundleTest.classes(null, "two/B", "shared/S", "app/Main"));
        boot.put("BOOT-INF/lib/broken.jar", new byte[] {5, 5, 5});
        return JavaBundleTest.stored(boot);
    }

    @Test void aSpringBootJarGivesItsClassesAndItsMergedLibraries() throws Exception {
        Path jar = Files.write(directory.resolve("service.jar"), springBoot());
        assertFalse(InputIdentifier.direct(jar), "engines need the classes at the root");
        var identified = InputIdentifier.identify(jar);
        assertEquals(Verdict.JAVA_ARCHIVE_OTHER_LAYOUT, identified.verdict(), identified.text());
        assertTrue(identified.javaAvailable());
        assertEquals("spring-boot", identified.selected().layout());

        var resolved = InputIdentifier.resolve(jar);
        assertEquals(Set.of("app/Main.class", "application.yml", "META-INF/MANIFEST.MF"), entries(resolved.bytes()).keySet());
        assertEquals(1, resolved.layout().outside(), "Spring Boot's loader is not the application");
        assertEquals(List.of("BOOT-INF/lib/one.jar", "BOOT-INF/lib/two.jar"), resolved.layout().merged());
        assertEquals(List.of("BOOT-INF/lib/broken.jar (no classes)"), resolved.leftOff());
        // One class path jar without a class defined twice, which the verifier refuses.
        assertEquals(Set.of("application-libraries.jar"), resolved.classpath().keySet());
        assertEquals(Set.of("one/A.class", "two/B.class", "shared/S.class"), entries(resolved.classpath().get("application-libraries.jar")).keySet());
        assertEquals(2, resolved.layout().repeated());

        // A library the caller passes itself is not defined again by the bundled copy.
        Path given = Files.write(directory.resolve("one.jar"), JavaBundleTest.classes(null, "one/A"));
        var withGiven = InputIdentifier.resolve(jar, Duration.ofMinutes(1), null, List.of(given));
        assertEquals(Set.of("two/B.class", "shared/S.class"), entries(withGiven.classpath().get("application-libraries.jar")).keySet());
    }

    @Test void aWarAndAJmodGiveTheirClassFolder() throws Exception {
        byte[] war = zip(Map.of("WEB-INF/classes/app/Servlet.class", type("app/Servlet"), "WEB-INF/classes/app.properties", new byte[] {1},
            "WEB-INF/web.xml", new byte[] {2}, "index.jsp", new byte[] {3}, "applet/Old.class", type("Old"),
            "WEB-INF/lib/one.jar", JavaBundleTest.classes(null, "one/A")));
        // The name does not matter: a war deployed as .jar is recognized by its folders.
        for (String name : List.of("shop.war", "shop.jar")) {
            var resolved = InputIdentifier.resolve(Files.write(directory.resolve(name), war));
            assertEquals(Set.of("app/Servlet.class", "app.properties", "WEB-INF/web.xml", "index.jsp"), entries(resolved.bytes()).keySet());
            assertEquals(1, resolved.classpath().size());
        }
        Path jmod = Files.write(directory.resolve("m.jmod"), concat(new byte[] {'J', 'M', 1, 0}, zip(Map.of("classes/p/Hello.class", type("p/Hello"),
            "conf/x.conf", new byte[] {1}))));
        var resolved = InputIdentifier.resolve(jmod);
        assertEquals(Set.of("p/Hello.class", "conf/x.conf"), entries(resolved.bytes()).keySet());
        assertTrue(resolved.classpath().isEmpty());
    }

    @Test void aPlainJarIsTakenAsItIs() throws Exception {
        assertTrue(InputIdentifier.direct(Files.write(directory.resolve("plain.jar"), JavaBundleTest.classes(null, "p/A"))));
        assertTrue(InputIdentifier.direct(Files.write(directory.resolve("A.class"), type("A"))));
        assertTrue(InputIdentifier.direct(Files.write(directory.resolve("broken.jar"), new byte[] {1})), "the job says what is wrong with it");
        assertFalse(InputIdentifier.direct(directory.resolve("app.war")));
    }
}
