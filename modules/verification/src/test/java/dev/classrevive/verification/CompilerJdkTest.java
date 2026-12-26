package dev.classrevive.verification;

import dev.classrevive.bytecode.ClassInspector;
import dev.classrevive.model.ClassInfo;
import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.zip.*;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** Phase 2EA: which JDK recompiles class files newer than the running one. */
class CompilerJdkTest {
    @TempDir Path directory;

    private Path jdk(String name, String version, boolean compiler) throws IOException {
        Path home = Files.createDirectories(directory.resolve(name));
        Files.createDirectories(home.resolve("bin")); Files.createDirectories(home.resolve("lib"));
        Files.writeString(home.resolve("release"), "IMPLEMENTOR=\"Test\"\nJAVA_VERSION=\"" + version + "\"\nJAVA_VERSION_DATE=\"2025-09-16\"\n");
        Files.writeString(home.resolve("bin/java"), ""); Files.writeString(home.resolve("bin/java.exe"), "");
        if (compiler) Files.writeString(home.resolve("lib/ct.sym"), "");
        return home;
    }

    @Test void theRunningJdkCompilesEverythingItCan() {
        for (int release : new int[] {8, 17, 21}) {
            var jdk = CompilerJdk.forRelease(release).orElseThrow();
            assertEquals(Path.of(System.getProperty("java.home")), jdk.home());
            assertEquals("the running JDK", jdk.foundBy());
        }
        assertTrue(CompilerJdk.forRelease(CompilerJdk.NEWEST + 1).isEmpty(), "the round trip could not read its output");
    }

    @Test void anInstalledJdkIsReadFromItsReleaseFile() throws Exception {
        jdk("jdk-25", "25.0.1", true); jdk("jdk-23", "23", true); jdk("jdk8", "1.8.0_402", true); jdk("jre-26", "26", false);
        Files.createDirectories(directory.resolve("empty"));
        var installed = CompilerJdk.inside(directory);
        assertEquals(List.of(23, 25, 8), installed.stream().map(CompilerJdk.Jdk::feature).toList(), "a JRE has no javac");
        assertEquals(23, CompilerJdk.choose(installed, 22).orElseThrow().feature(), "the oldest that is new enough");
        assertEquals(25, CompilerJdk.choose(installed, 24).orElseThrow().feature());
        assertTrue(CompilerJdk.choose(installed, 26).isEmpty());
        // macOS keeps a JDK's files in Contents/Home.
        Path mac = Files.createDirectories(directory.resolve("mac/temurin-25.jdk/Contents"));
        Files.move(jdk("home", "25.0.1", true), mac.resolve("Home"));
        assertEquals(mac.resolve("Home").toAbsolutePath(), CompilerJdk.inside(directory.resolve("mac")).getFirst().home());
    }

    @Test void theJdkTheUserNamesWinsWhenItIsNewEnough() throws Exception {
        Path named = jdk("named", "27", true);
        System.setProperty(CompilerJdk.PROPERTY, named.toString());
        try {
            assertEquals(named.toAbsolutePath(), CompilerJdk.forRelease(24).orElseThrow().home());
            assertEquals("the running JDK", CompilerJdk.forRelease(21).orElseThrow().foundBy(), "older inputs never depend on it");
            System.setProperty(CompilerJdk.PROPERTY, "none");
            assertTrue(CompilerJdk.forRelease(24).isEmpty());
        } finally { System.clearProperty(CompilerJdk.PROPERTY); }
    }

    /** The real thing, where a newer JDK is installed (CI has one and must not skip this). */
    @Test void classesOfANewerJavaAreRecompiledAndCompared() throws Exception {
        var jdk = CompilerJdk.forRelease(22);
        if (System.getenv("CLASSREVIVE_REQUIRE_NEWER_JDK") == null) Assumptions.assumeTrue(jdk.isPresent(), "no JDK 22 or newer installed");
        int release = Math.min(jdk.orElseThrow().feature(), CompilerJdk.NEWEST);
        Path sources = Files.createDirectories(directory.resolve("sources"));
        // An unnamed variable: final in Java 22, a syntax error for javac 21.
        Files.writeString(sources.resolve("Sample.java"), """
            public class Sample {
                public int count(java.util.List<String> items) { int n = 0; for (String _ : items) n++; return n; }
                public String name(Object o) { return o instanceof Point(int x, _) ? "x" + x : "none"; }
                public record Point(int x, int y) {}
            }
            """);
        Path classes = Files.createDirectories(directory.resolve("classes"));
        var javac = new ProcessBuilder(jdk.get().home().resolve("bin").resolve("javac").toString(), "--release", Integer.toString(release), "-proc:none",
            "-d", classes.toString(), sources.resolve("Sample.java").toString()).inheritIO().start();
        assertTrue(javac.waitFor(120, TimeUnit.SECONDS));
        assertEquals(0, javac.exitValue());
        var originals = new ArrayList<ClassInfo>();
        Path jar = directory.resolve("classes.jar");
        try (var files = Files.list(classes); var zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (Path file : files.sorted().toList()) {
                byte[] bytes = Files.readAllBytes(file);
                originals.add(new ClassInspector().inspect(bytes));
                zip.putNextEntry(new ZipEntry(file.getFileName().toString())); zip.write(bytes); zip.closeEntry();
            }
        }
        assertEquals(release, originals.getFirst().javaVersion());
        var result = new CompilerVerifier().verify(sources, directory.resolve("verify"), originals, Duration.ofSeconds(120), List.of(), jar);
        assertEquals(VerificationResult.Status.COMPILED, result.status(), result.detail());
        assertEquals(result.expectedSymbols(), result.matchedSymbols(), result.detail());
        assertTrue(result.detail().contains("javac of JDK " + jdk.get().feature()), result.detail());
        assertFalse(result.roundTrip().isEmpty());
        var perFile = new PartialRoundTrip().measure(sources, directory.resolve("per-file"), originals, Duration.ofSeconds(120), List.of(), jar);
        assertEquals(1, perFile.compiledFiles());
        assertEquals(0, perFile.different());
    }
}
