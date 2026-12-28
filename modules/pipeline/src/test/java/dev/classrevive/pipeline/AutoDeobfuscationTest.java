package dev.classrevive.pipeline;

import dev.classrevive.bytecode.ObfuscatorClassifier;
import dev.classrevive.engine.DecompilerEngine;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** Phase 2DD: decompile reverses an obfuscator the diagnosis recognizes with HIGH confidence, and only then. */
class AutoDeobfuscationTest {
    static final Path FIXTURES = Path.of(System.getProperty("classrevive.skidfuscatorFixtures", "missing"));
    @TempDir Path directory;

    private static List<DecompilerEngine> cfr() { return List.of(new dev.classrevive.cfr.CfrEngine()); }

    @Test void reversesARecognizedSkidfuscatorJarBeforeTheEngines() throws Exception {
        Path input = Files.copy(FIXTURES.resolve("skid-fixture-obf.jar"), directory.resolve("app.jar"));
        Path output = directory.resolve("auto");
        var job = new DecompilationJob().runVerified(input, output, cfr(), Duration.ofSeconds(120));

        var outcome = job.deobfuscation();
        assertNotNull(outcome);
        assertEquals(AutoDeobfuscation.Status.APPLIED, outcome.status(), outcome.reason());
        assertEquals("Skidfuscator", outcome.obfuscator());
        assertEquals("skidfuscator", outcome.pass());
        assertTrue(outcome.counts().getOrDefault("strings decrypted", 0) > 0, outcome.counts().toString());
        assertTrue(outcome.comparison().keptMethods() <= outcome.comparison().originalMethods());

        // Original, reversed classes and the transform evidence are kept; the worker's input copy is not.
        assertTrue(Files.isRegularFile(output.resolve("deobfuscation/input.jar")));
        assertTrue(Files.isRegularFile(output.resolve("deobfuscation/worker/transformed/transformed.jar")));
        assertTrue(Files.isRegularFile(output.resolve("deobfuscation/transform.json")));
        assertFalse(Files.exists(output.resolve(AutoDeobfuscation.INPUT)));
        assertTrue(Files.isRegularFile(output.resolve("input.jar")), "the input snapshot stays the original");

        // The engines read the reversed classes: classes.jar is the reversal, not the input.
        assertEquals(dev.classrevive.verification.MethodRoundTrip.readJar(output.resolve("deobfuscation/worker/transformed/transformed.jar")).keySet(),
            dev.classrevive.verification.MethodRoundTrip.readJar(output.resolve("classes.jar")).keySet());

        String report = Files.readString(output.resolve("report.txt"));
        assertTrue(report.contains("Deobfuscation (Phase 2DD): Skidfuscator detected ("), report);
        assertTrue(report.contains("reversal applied, " + outcome.counts().get("strings decrypted") + " strings decrypted"), report);
        assertTrue(report.contains("measured against them, not against the original"), report);
        assertFalse(report.contains("compiled against the original classes"), report);
        String json = Files.readString(output.resolve("report.json"));
        assertTrue(json.contains("\"deobfuscation\""), json);
        assertTrue(json.contains("\"measured_against\":\"reversed classes\""));
        assertTrue(json.contains("\"status\":\"APPLIED\""));
        String html = Files.readString(output.resolve("report.html"));
        assertTrue(html.contains("<p class=\"reversal\">Skidfuscator detected ("), html.substring(0, Math.min(html.length(), 4000)));
    }

    @Test void offKeepsTheObfuscatedClassesAndSaysHowToReverse() throws Exception {
        Path input = Files.copy(FIXTURES.resolve("skid-fixture-obf.jar"), directory.resolve("app.jar"));
        Path output = directory.resolve("off");
        var job = new DecompilationJob().withDeobfuscation(false).runVerified(input, output, cfr(), Duration.ofSeconds(120));
        assertEquals(AutoDeobfuscation.Status.OFF, job.deobfuscation().status());
        assertFalse(Files.exists(output.resolve("deobfuscation")));
        assertEquals(dev.classrevive.verification.MethodRoundTrip.readJar(input).keySet(),
            dev.classrevive.verification.MethodRoundTrip.readJar(output.resolve("classes.jar")).keySet());
        String report = Files.readString(output.resolve("report.txt"));
        assertTrue(report.contains("automatic reversal turned off (--deobfuscate off); 'classrevive transform --passes skidfuscator' applies it"), report);
        assertTrue(Files.readString(output.resolve("report.json")).contains("\"status\":\"OFF\""));
    }

    @Test void aCleanJarIsDecompiledAsItIs() throws Exception {
        Path input = Files.copy(FIXTURES.resolve("skid-fixture.jar"), directory.resolve("clean.jar"));
        Path output = directory.resolve("clean");
        var job = new DecompilationJob().runVerified(input, output, cfr(), Duration.ofSeconds(120));
        assertNull(job.deobfuscation());
        assertFalse(Files.exists(output.resolve("deobfuscation")));
        assertFalse(Files.readString(output.resolve("report.txt")).contains("Deobfuscation (Phase 2DD)"));
        assertFalse(Files.readString(output.resolve("report.json")).contains("\"deobfuscation\""));
    }

    @Test void onlyAHighHypothesisWithAReversalPassQualifies() {
        var high = new ObfuscatorClassifier.Hypothesis("Skidfuscator", 100, "HIGH", List.of());
        var medium = new ObfuscatorClassifier.Hypothesis("Skidfuscator", 60, "MEDIUM", List.of());
        var noPass = new ObfuscatorClassifier.Hypothesis("yGuard (renaming)", 90, "HIGH", List.of());
        var aids = new ObfuscatorClassifier.Hypothesis("Aidsfuscator", 85, "HIGH", List.of());
        assertEquals(Optional.of(high), AutoDeobfuscation.candidate(new ObfuscatorClassifier.Result("SUGGESTED", List.of(high))));
        assertEquals(Optional.empty(), AutoDeobfuscation.candidate(new ObfuscatorClassifier.Result("SUGGESTED", List.of(medium))));
        // The best hypothesis decides: a HIGH obfuscator without a pass is not overridden by a weaker one with a pass.
        assertEquals(Optional.empty(), AutoDeobfuscation.candidate(new ObfuscatorClassifier.Result("SUGGESTED", List.of(noPass, medium))));
        // Zelix KlassMaster for Java 7 and later targets (invokedynamic) goes to the same pass as its reflection configuration.
        var zkm = new ObfuscatorClassifier.Hypothesis("Zelix KlassMaster", 90, "HIGH", List.of());
        assertEquals("zkm", AutoDeobfuscation.PASSES.get(AutoDeobfuscation.candidate(
            new ObfuscatorClassifier.Result("SUGGESTED", List.of(zkm))).orElseThrow().obfuscator()));
        assertEquals("control-flow", AutoDeobfuscation.PASSES.get("BlackObfuscator"));
        assertEquals("aidsfuscator", AutoDeobfuscation.PASSES.get(AutoDeobfuscation.candidate(
            new ObfuscatorClassifier.Result("SUGGESTED", List.of(aids))).orElseThrow().obfuscator()));
        // Phase 2DK
        assertEquals("zkm", AutoDeobfuscation.PASSES.get("Zelix KlassMaster 27"));
        var radon = new ObfuscatorClassifier.Hypothesis("Radon", 100, "HIGH", List.of());
        assertEquals("radon", AutoDeobfuscation.PASSES.get(AutoDeobfuscation.candidate(
            new ObfuscatorClassifier.Result("SUGGESTED", List.of(radon))).orElseThrow().obfuscator()));
        var yguard = new ObfuscatorClassifier.Hypothesis("yGuard (renaming)", 80, "HIGH", List.of());
        assertEquals(Optional.empty(), AutoDeobfuscation.candidate(new ObfuscatorClassifier.Result("SUGGESTED", List.of(yguard))));
        assertEquals(Optional.empty(), AutoDeobfuscation.candidate(new ObfuscatorClassifier.Result("NONE", List.of())));
    }

    /** A string decoder no rule names, keyed by its caller: the generic pass evaluates it and the sources show the text. */
    @Test void anUnidentifiedObfuscatorGoesToTheGenericPass() throws Exception {
        var calls = new StringBuilder();
        for (String text : List.of("jdbc:h2:mem:orders", "select id from orders", "Content-Type", "application/json")) {
            String key = "rundemo.Main"; var hidden = new StringBuilder();
            for (int i = 0; i < text.length(); i++) hidden.append(String.format("\\u%04x", text.charAt(i) ^ key.charAt(i % key.length()) ^ 0x1A5));
            calls.append(calls.isEmpty() ? "" : " + ").append("a.a(\"").append(hidden).append("\")");
        }
        Path source = Files.createDirectories(directory.resolve("src")), classes = Files.createDirectories(directory.resolve("classes"));
        Path main = Files.writeString(source.resolve("Main.java"), "package demo; public class Main { public static String run() { return " + calls + "; } }");
        Path decoder = Files.writeString(source.resolve("a.java"), "package demo; class a { static String a(String s) { StackTraceElement t = new Throwable().getStackTrace()[1];"
            + " String k = t.getMethodName() + t.getClassName(); char[] c = s.toCharArray(); for (int i = 0; i < c.length; i++) c[i] = (char) (c[i] ^ k.charAt(i % k.length()) ^ 0x1A5);"
            + " return new String(c); } }");
        assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null, "--release", "17", "-d", classes.toString(), main.toString(), decoder.toString()));
        Path input = directory.resolve("app.jar");
        try (var jar = new java.util.jar.JarOutputStream(Files.newOutputStream(input))) {
            for (String name : List.of("demo/Main.class", "demo/a.class")) { jar.putNextEntry(new java.util.jar.JarEntry(name)); jar.write(Files.readAllBytes(classes.resolve(name))); }
        }
        Path output = directory.resolve("generic");
        var outcome = new DecompilationJob().runVerified(input, output, cfr(), Duration.ofSeconds(120)).deobfuscation();
        assertNotNull(outcome, Files.readString(output.resolve("report.txt")));
        assertEquals("generic", outcome.pass());
        assertEquals(AutoDeobfuscation.Status.APPLIED, outcome.status(), outcome.reason());
        assertEquals(4, outcome.counts().get("strings decrypted"));
        assertTrue(AutoDeobfuscation.headline(outcome).contains("generic reversal applied, 4 strings decrypted"), AutoDeobfuscation.headline(outcome));
        try (var files = Files.walk(output)) {
            assertTrue(files.filter(f -> f.endsWith("Main.java")).anyMatch(f -> { try { return Files.readString(f).contains("select id from orders"); } catch (java.io.IOException e) { return false; } }));
        }
    }

    @Test void theGenericPassNeedsAnEncryptedValueOrAHiddenCall() {
        var technique = dev.classrevive.bytecode.ObfuscationProfile.Technique.STRING_ENCRYPTION;
        var encrypted = new dev.classrevive.bytecode.ObfuscationProfile(3, 0, Map.of(technique, new dev.classrevive.bytecode.ObfuscationProfile.Count(1, 9, List.of())), Map.of());
        var renamed = new dev.classrevive.bytecode.ObfuscationProfile(3, 0, Map.of(dev.classrevive.bytecode.ObfuscationProfile.Technique.SHORT_NAMES,
            new dev.classrevive.bytecode.ObfuscationProfile.Count(3, 3, List.of())), Map.of());
        var none = new ObfuscatorClassifier.Result("UNKNOWN", List.of());
        assertEquals("generic", AutoDeobfuscation.pass(AutoDeobfuscation.candidate(none, encrypted).orElseThrow()));
        assertEquals(Optional.empty(), AutoDeobfuscation.candidate(none, renamed));
        var allatori = new ObfuscatorClassifier.Hypothesis("Allatori", 85, "HIGH", List.of()); var weak = new ObfuscatorClassifier.Hypothesis("Skidfuscator", 50, "MEDIUM", List.of());
        var skid = new ObfuscatorClassifier.Hypothesis("Skidfuscator", 90, "HIGH", List.of());
        assertEquals("generic", AutoDeobfuscation.pass(AutoDeobfuscation.candidate(new ObfuscatorClassifier.Result("SUGGESTED", List.of(allatori)), encrypted).orElseThrow()));
        assertEquals("generic", AutoDeobfuscation.pass(AutoDeobfuscation.candidate(new ObfuscatorClassifier.Result("SUGGESTED", List.of(weak)), encrypted).orElseThrow()));
        assertEquals("skidfuscator", AutoDeobfuscation.pass(AutoDeobfuscation.candidate(new ObfuscatorClassifier.Result("SUGGESTED", List.of(skid)), encrypted).orElseThrow()));
    }

    @Test void readsThePassCountsAndIgnoresListLines() throws Exception {
        Path report = directory.resolve("jar-passes.txt");
        Files.writeString(report, "Skidfuscator reversal: detected\n  strings decrypted: 12\n  strings not decrypted: 0\n"
            + "  methods the analysis refused: [a.b()V]\n");
        var counts = AutoDeobfuscation.counts(report);
        assertEquals(Map.of("strings decrypted", 12, "strings not decrypted", 0), counts);
        var outcome = new AutoDeobfuscation.Outcome("Skidfuscator", 100, "skidfuscator", AutoDeobfuscation.Status.APPLIED, null, report,
            counts, 3, null, new AutoDeobfuscation.Comparison(5, 4, List.of("sdk/SDK"), 20, 18, 6, 4));
        assertEquals("Skidfuscator detected (100/100): reversal applied, 12 strings decrypted, 3 method(s) rewritten",
            AutoDeobfuscation.headline(outcome));
        assertTrue(AutoDeobfuscation.text(outcome).contains("kept 18/20 method and 4/6 field signatures of the original; 1 of 5 classes removed (sdk/SDK)"));
    }
}
