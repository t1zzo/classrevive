package dev.classrevive.pipeline;

import dev.classrevive.engine.*;
import dev.classrevive.verification.ClassRoundTrip;
import dev.classrevive.verification.MethodRoundTrip;
import dev.classrevive.verification.PartialRoundTrip;
import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.*;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2DR: a family whose version in another engine compiles on its own and recovers more is swapped in, as a whole,
 * when the selected sources do not compile as a whole and the result is no worse on every measure.
 */
class PerFileSwapTest {
    @TempDir Path directory;

    private static final String X_ORIGINAL = "package demo;\npublic class X {\n    public int add(int a, int b) { return a + b; }\n}\n";
    private static final String X_SWAPPED = "package demo;\npublic class X {\n    public int add(int a, int b) { return b + a; }\n}\n";
    // Y's header names a class nobody has: no engine's version compiles, so the project never compiles as a whole and
    // source repair (method bodies only) cannot fix it.
    private static final String Y_BROKEN = "package demo;\npublic class Y extends Missing {\n    public int twice(int v) { return v * 2; }\n}\n";

    @Test void aFamilyThatRecoversMoreInAnotherEngineIsSwappedInWhole() throws Exception {
        // alpha comes first and ties with beta, so the selection keeps alpha's X, whose body differs from the original.
        var alpha = writer("alpha", Map.of("demo/X.java", X_SWAPPED, "demo/Y.java", Y_BROKEN));
        var beta = writer("beta", Map.of("demo/X.java", X_ORIGINAL, "demo/Y.java", Y_BROKEN));
        var out = directory.resolve("swapped");
        var job = new DecompilationJob().runVerified(fixture(), out, List.of(alpha, beta), Duration.ofSeconds(60));
        String report = Files.readString(out.resolve("selection/selection.txt"));
        assertEquals(PerFileSwap.CANDIDATE, job.selection().candidate(), report);
        assertEquals("beta", job.selection().provenance().get("demo/X.java"), report);
        assertTrue(report.contains("Per-file swap (Phase 2DR)"), report);
        assertTrue(report.contains("  kept: at least as good on every measure and better on one"), report);
        assertTrue(report.contains("  demo/X (1 file) <- beta: classes 1 -> 1, bodies 1 -> 2"), report);
        assertEquals(X_ORIGINAL, Files.readString(out.resolve("selection/sources/demo/X.java")));
        assertEquals(X_SWAPPED, Files.readString(out.resolve("per-file-swap/sources-before/demo/X.java")));
        assertTrue(Files.readString(out.resolve("report.txt")).contains("  demo/X (1 file) <- beta"), "report.txt records the swap");
        assertTrue(Files.isDirectory(out.resolve("per-file-swap/per-file-before")));
        var perFile = job.perFile();
        assertNotNull(perFile);
        var x = perFile.classes().stream().filter(value -> value.className().equals("demo/X")).findFirst().orElseThrow();
        assertEquals(0, x.different(), "the swapped X recompiles to the original bytecode");
        assertTrue(job.selection().tried().stream().anyMatch(attempt -> attempt.id().equals(PerFileSwap.CANDIDATE)));
        // Phase 2DV: the stage as structured evidence in report.json and a tile in report.html.
        assertEquals(true, job.perFileSwap().get("kept"));
        String json = Files.readString(out.resolve("report.json"));
        assertTrue(json.contains("\"per_file_swap\":{"), json);
        assertTrue(json.contains("\"families\":[{\"bodies_after\":2,\"bodies_before\":1,\"classes_after\":1,\"classes_before\":1,"
            + "\"engine\":\"beta\",\"family\":\"demo/X\",\"files\":[\"demo/X.java\"]}]"), json);
        assertTrue(json.contains("\"selected\":\"per-file-swap\""), json);
        String html = Files.readString(out.resolve("report.html"));
        assertTrue(html.contains("Per-file swap") && html.contains("1 family swapped"), html);
        assertFalse(Files.exists(out.resolve("TARGET_EXECUTED")));
    }

    @Test void nothingChangesWhenNoOtherVersionRecoversMore() throws Exception {
        var alpha = writer("alpha", Map.of("demo/X.java", X_ORIGINAL, "demo/Y.java", Y_BROKEN));
        var beta = writer("beta", Map.of("demo/X.java", X_SWAPPED, "demo/Y.java", Y_BROKEN));
        var out = directory.resolve("unchanged");
        var job = new DecompilationJob().runVerified(fixture(), out, List.of(alpha, beta), Duration.ofSeconds(60));
        String report = Files.readString(out.resolve("selection/selection.txt"));
        assertNotEquals(PerFileSwap.CANDIDATE, job.selection().candidate(), report);
        assertEquals("alpha", job.selection().provenance().get("demo/X.java"), report);
        assertTrue(report.contains("  no family recovered more in another engine's version; the selection is unchanged"), report);
        assertEquals(X_ORIGINAL, Files.readString(out.resolve("selection/sources/demo/X.java")));
        assertEquals(Map.of("kept", false, "proposed", 0), job.perFileSwap());
        assertFalse(Files.readString(out.resolve("report.html")).contains("Per-file swap"), "no tile when nothing was proposed");
    }

    @Test void aSingleEngineIsNeverSwapped() throws Exception {
        var out = directory.resolve("single");
        var job = new DecompilationJob().runVerified(fixture(), out, List.of(writer("alpha", Map.of("demo/X.java", X_SWAPPED, "demo/Y.java", Y_BROKEN))),
            Duration.ofSeconds(60));
        assertFalse(Files.exists(out.resolve(PerFileSwap.DIRECTORY)));
        assertFalse(Files.readString(out.resolve("selection/selection.txt")).contains("Per-file swap"));
        assertNull(job.perFileSwap());
        assertFalse(Files.readString(out.resolve("report.json")).contains("per_file_swap"));
    }

    @Test void benchmarkRowsCarryTheSwapWithoutItsFamilies() throws Exception {
        // Phase 2DV: the row says whether the swap ran and was kept; the families stay in the row's own report.json.
        var corpus = Files.createDirectories(directory.resolve("corpus"));
        Files.copy(fixture(), corpus.resolve("sample.jar"));
        var output = directory.resolve("benchmark");
        new BenchmarkRunner().withCombinedOnly(true).run(corpus, output, List.of(
            writer("alpha", Map.of("demo/X.java", X_SWAPPED, "demo/Y.java", Y_BROKEN)),
            writer("beta", Map.of("demo/X.java", X_ORIGINAL, "demo/Y.java", Y_BROKEN))), Duration.ofSeconds(60));
        String json = Files.readString(output.resolve("benchmark.json"));
        assertTrue(json.contains("\"per_file_swap\":{\"families_swapped\":1,\"kept\":true,"), json);
        assertFalse(json.contains("\"family\":\"demo/X\""), json);
        assertFalse(json.contains("never_worse_guard"), "no engine was weighed: " + json);
    }

    @Test void familiesAreMeasuredWholeAndTakenOnlyWhenNoWorseOnBoth() {
        var same = new MethodRoundTrip.MethodResult("m", "()V", MethodRoundTrip.Outcome.IDENTICAL, "");
        var other = new MethodRoundTrip.MethodResult("n", "()V", MethodRoundTrip.Outcome.DIFFERENT, "");
        var measures = PerFileSwap.measures(List.of(new ClassRoundTrip("a/B", List.of(same, other)),
            new ClassRoundTrip("a/B$C", List.of(same)), new ClassRoundTrip("a/D", List.of(other))));
        assertEquals(new PerFileSwap.Measure(2, 2), measures.get("a/B"));
        assertEquals(new PerFileSwap.Measure(1, 0), measures.get("a/D"));
        assertTrue(new PerFileSwap.Measure(1, 3).dominates(new PerFileSwap.Measure(1, 2)));
        assertTrue(new PerFileSwap.Measure(2, 2).dominates(new PerFileSwap.Measure(1, 2)));
        assertFalse(new PerFileSwap.Measure(2, 1).dominates(new PerFileSwap.Measure(1, 2)), "more classes but fewer bodies is no swap");
        assertFalse(new PerFileSwap.Measure(1, 2).dominates(new PerFileSwap.Measure(1, 2)), "a tie keeps the selected version");
    }

    @Test void enginesAreMeasuredAtOnceAndReportedInOrder() throws Exception {
        // The first trial can only end after the second one did, so one after the other would never finish.
        var secondDone = new CountDownLatch(1);
        var trials = List.of(trial("alpha"), trial("beta"));
        var results = PerFileSwap.measureAll(trials, trial -> {
            try {
                if (trial.engine().equals("alpha")) assertTrue(secondDone.await(30, TimeUnit.SECONDS), "beta ran while alpha was still running");
            } catch (InterruptedException error) { throw new IOException(error); }
            secondDone.countDown();
            return new PartialRoundTrip.Result(trial.engine().length(), 0, 0, true, List.of());
        });
        assertEquals(List.of(5, 4), results.stream().map(PartialRoundTrip.Result::files).toList(), "the trials' order, not the order they ended in");
        assertEquals(List.of(), PerFileSwap.measureAll(List.of(), trial -> { throw new AssertionError("nothing to measure"); }));
    }

    @Test void aFailedMeasureStopsTheOthers() {
        // beta would sleep for a minute: it is interrupted (or never started), and measureAll returns only once it is over.
        var running = new java.util.concurrent.atomic.AtomicInteger();
        var error = assertTimeout(Duration.ofSeconds(30), () -> assertThrows(IOException.class,
            () -> PerFileSwap.measureAll(List.of(trial("alpha"), trial("beta")), trial -> {
                if (trial.engine().equals("alpha")) throw new IOException("alpha failed");
                running.incrementAndGet();
                try { Thread.sleep(60_000); } catch (InterruptedException stopped) { /* expected */ } finally { running.decrementAndGet(); }
                return null;
            })));
        assertEquals("alpha failed", error.getMessage());
        assertEquals(0, running.get(), "nothing is left running");
    }

    @Test void whenTwoEnginesRecoverTheSameTheFirstByNameIsTaken() throws Exception {
        var out = directory.resolve("tie");
        var job = new DecompilationJob().runVerified(fixture(), out, List.of(
            writer("alpha", Map.of("demo/X.java", X_SWAPPED, "demo/Y.java", Y_BROKEN)),
            writer("gamma", Map.of("demo/X.java", X_ORIGINAL, "demo/Y.java", Y_BROKEN)),
            writer("beta", Map.of("demo/X.java", X_ORIGINAL, "demo/Y.java", Y_BROKEN))), Duration.ofSeconds(60));
        assertEquals("beta", job.selection().provenance().get("demo/X.java"), Files.readString(out.resolve("selection/selection.txt")));
    }

    private PerFileSwap.Trial trial(String engine) {
        return new PerFileSwap.Trial(engine, Set.of(), directory.resolve(engine), directory.resolve(engine + "-work"));
    }

    /** An engine that copies prepared sources into its output through a single-file Java program (no target class is run). */
    private DecompilerEngine writer(String id, Map<String,String> files) throws Exception {
        Path prepared = directory.resolve("prepared-" + id);
        for (var file : files.entrySet()) {
            Path target = prepared.resolve(file.getKey());
            Files.createDirectories(target.getParent());
            Files.writeString(target, file.getValue());
        }
        Path program = directory.resolve("CopyTree.java");
        if (!Files.exists(program)) Files.writeString(program, """
            import java.nio.file.*;
            public class CopyTree {
                public static void main(String[] args) throws Exception {
                    var from = Path.of(args[0]); var to = Path.of(args[1]);
                    try (var paths = Files.walk(from)) {
                        for (var path : paths.filter(Files::isRegularFile).toList()) {
                            var target = to.resolve(from.relativize(path).toString());
                            Files.createDirectories(target.getParent());
                            Files.copy(path, target);
                        }
                    }
                }
            }
            """);
        return new DecompilerEngine() {
            public String id() { return id; }
            public String version() { return "1"; }
            public List<String> command(Path input, Path output) {
                return List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), program.toString(), prepared.toString(), output.toString());
            }
        };
    }

    private Path fixture() throws Exception {
        var archive = directory.resolve("sample.jar");
        if (Files.exists(archive)) return archive;
        var source = directory.resolve("src/demo");
        Files.createDirectories(source);
        Files.writeString(source.resolve("X.java"), X_ORIGINAL);
        // Y's class initializer would leave a marker if anything loaded it; no version of Y compiles, so X stays measurable.
        Files.writeString(source.resolve("Y.java"), "package demo;\npublic class Y {\n"
            + "    static { try { java.nio.file.Files.write(java.nio.file.Paths.get(\"TARGET_EXECUTED\"), new byte[]{1}); } catch (Exception e) { throw new RuntimeException(e); } }\n"
            + "    public int twice(int v) { return v * 2; }\n}\n");
        Path classes = Files.createDirectories(directory.resolve("classes"));
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "--release", "8", "-Xlint:-options", "-proc:none",
            "-d", classes.toString(), source.resolve("X.java").toString(), source.resolve("Y.java").toString()));
        try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            for (var name : List.of("demo/X.class", "demo/Y.class")) {
                zip.putNextEntry(new ZipEntry(name)); zip.write(Files.readAllBytes(classes.resolve(name))); zip.closeEntry();
            }
        }
        return archive;
    }
}
