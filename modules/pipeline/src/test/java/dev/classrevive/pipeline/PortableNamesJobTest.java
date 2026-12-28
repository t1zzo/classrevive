package dev.classrevive.pipeline;

import dev.classrevive.cfr.CfrEngine;
import dev.classrevive.engine.DecompilerEngine;
import dev.classrevive.transforms.*;
import dev.classrevive.vineflower.VineflowerEngine;
import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.zip.*;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.*;
import static org.junit.jupiter.api.Assertions.*;

/** Programs whose names the JVM accepts and Java source cannot write: compiled here from plain Java, then renamed with ASM. Nothing runs. */
class PortableNamesJobTest {
    @TempDir Path directory;

    static final Map<String,String> SOURCES = Map.of(
        "app/package-info.java", "@Deprecated package app;",
        "app/Main.java", """
            package app;
            public class Main {
                private final gone.Tool tool = new gone.Tool(3);
                public int run(Word word) { return tool.twice() + word.size() + new gone.Tool.Part().value; }
                public Step step() { return x -> x + tool.twice(); }
                public Object box(String text) { return lib.Box.construct(text); }
                public Object[] far() { return new Object[] {new far.Away(), far.Away.class}; }
            }""",
        "app/Word.java", "package app; public class Word implements Step { public int go(int x) { return x * 2; } public int go() { return go(4); } public int size() { return go() + new Inner().n; } public static class Inner { public int n = 5; } }",
        "app/Step.java", "package app; public interface Step { int go(int x); }",
        "gone/Tool.java", "package gone; public class Tool { final int n; public Tool(int n) { this.n = n; } public int twice() { return n * 2; } public static class Part { public int value = 7; } }",
        "lib/Box.java", "package lib; public final class Box { public static Object construct(Object value) { return value; } }",
        "far/Away.java", "package far; public class Away { }");
    static final Map<String,String> CLASSES = Map.of("app/Word", "app/if", "app/Word$Inner", "app/if$do", "gone/Tool", "bew", "gone/Tool$Part", "bew$a", "far/Away", "aui");

    /** Gives the compiled program its hostile names; the library's classes go to their own jar. */
    void build(Path program, Path library) throws IOException {
        Path sources = Files.createDirectories(directory.resolve("src")), classes = Files.createDirectories(directory.resolve("bin"));
        var files = new ArrayList<String>(List.of("--release", "8", "-Xlint:-options", "-d", classes.toString()));
        for (var source : SOURCES.entrySet()) {
            Path file = sources.resolve(source.getKey()); Files.createDirectories(file.getParent());
            files.add(Files.writeString(file, source.getValue()).toString());
        }
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, files.toArray(String[]::new)));
        var remapper = new Remapper() {
            @Override public String map(String name) { return CLASSES.getOrDefault(name, name); }
            @Override public String mapMethodName(String owner, String name, String descriptor) { return name.equals("go") ? "do" : name.equals("construct") ? "constructor-impl" : name; }
            @Override public String mapInvokeDynamicMethodName(String name, String descriptor) { return mapMethodName("", name, descriptor); }
            @Override public String mapInnerClassName(String name, String owner, String inner) { return map(name).substring(map(name).indexOf('$') + 1); }
        };
        try (var walk = Files.walk(classes); var own = new ZipOutputStream(Files.newOutputStream(program)); var other = new ZipOutputStream(Files.newOutputStream(library))) {
            for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) {
                var writer = new ClassWriter(0); new ClassReader(Files.readAllBytes(file)).accept(new ClassRemapper(writer, remapper), 0);
                String name = new ClassReader(writer.toByteArray()).getClassName();
                var zip = name.startsWith("lib/") || name.equals("aui") ? other : own;
                zip.putNextEntry(new ZipEntry(name + ".class")); zip.write(writer.toByteArray()); zip.closeEntry();
            }
        }
    }

    List<DecompilerEngine> engines() { return List.of(new CfrEngine(), new VineflowerEngine()); }

    @Test void namesJavaCannotWriteAreRenamedInTheProgramAndItsLibraries() throws Exception {
        Path program = directory.resolve("program.jar"), library = directory.resolve("library.jar"), out = directory.resolve("out");
        build(program, library); byte[] before = Files.readAllBytes(library);
        var job = new DecompilationJob().runVerified(program, out, engines(), Duration.ofSeconds(60), List.of(library));
        var verification = job.selection().verification();
        assertTrue(verification.complete(), job.selection().toString());
        assertEquals(0, verification.roundTrip().stream().mapToInt(type -> type.different()).sum(), job.selection().toString());
        assertEquals("unnamed/bew$a", job.caseRenames().get("bew$a")); assertEquals("app/if_$do_", job.caseRenames().get("app/if$do"));
        var plan = PortableLibraries.readPlan(out);
        assertEquals("unnamed/", plan.unnamedPackage());
        assertEquals(Map.of("do", "do_", "constructor-impl", "constructor_impl"), plan.methods());
        assertArrayEquals(before, Files.readAllBytes(library), "the user's library is only read");
        assertTrue(Files.isRegularFile(out.resolve("portable-names/libraries/1-library.jar")));
        assertTrue(Files.isRegularFile(out.resolve("selection/sources/unnamed/bew.java")));
        assertTrue(Files.readString(out.resolve("report.json")).contains("\"constructor-impl\""));
    }

    @Test void theSameNamesCompileAgainstInferredLibraries() throws Exception {
        Path program = directory.resolve("program.jar"), out = directory.resolve("out");
        build(program, directory.resolve("library.jar"));
        var job = new DecompilationJob().runVerified(program, out, engines(), Duration.ofSeconds(60));
        assertTrue(job.selection().verification().complete(), job.selection().toString());
        assertTrue(job.selection().stubBacked());
    }

    /** Nested classes an obfuscator pulled apart (no InnerClasses, unrelated names), and a library method javac hides. */
    @Test void privateAccessOfSplitNestsAndSyntheticLibraryMethodsCompile() throws Exception {
        Path sources = Files.createDirectories(directory.resolve("src")), classes = Files.createDirectories(directory.resolve("bin"));
        Files.writeString(sources.resolve("Host.java"), """
            package p;
            public class Host {
                private int secret = 4;
                private int sum(int x) { return x + secret; }
                private int shared() { return 1; }
                public static class Part { public int read(Host h) { h.secret = 2; return h.sum(h.secret) + Lib.pad(3, 0); } }
                public static class Other extends Host { public int shared() { return 2; } }
            }""");
        Files.writeString(sources.resolve("Lib.java"), "package p; public class Lib { public static int pad(int a, int mask) { return a; } }");
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "--release", "11", "-d", classes.toString(),
            sources.resolve("Host.java").toString(), sources.resolve("Lib.java").toString()));
        var names = Map.of("p/Host$Part", "p/c", "p/Host$Other", "p/d");
        Path program = directory.resolve("program.jar"), library = directory.resolve("library.jar");
        try (var walk = Files.walk(classes); var own = new ZipOutputStream(Files.newOutputStream(program)); var other = new ZipOutputStream(Files.newOutputStream(library))) {
            for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) {
                var writer = new ClassWriter(0);
                var remapped = new ClassRemapper(writer, new Remapper() {
                    @Override public String map(String name) { return names.getOrDefault(name, name); }
                    @Override public String mapMethodName(String owner, String name, String descriptor) { return name.equals("pad") ? "pad$default" : name; }
                });
                new ClassReader(Files.readAllBytes(file)).accept(new ClassVisitor(Opcodes.ASM9, remapped) {
                    @Override public void visitInnerClass(String name, String outer, String inner, int access) {}
                    @Override public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                        return super.visitMethod(name.equals("pad") ? access | Opcodes.ACC_SYNTHETIC : access, name, descriptor, signature, exceptions);
                    }
                }, 0);
                String name = new ClassReader(writer.toByteArray()).getClassName(); var zip = name.equals("p/Lib") ? other : own;
                zip.putNextEntry(new ZipEntry(name + ".class")); zip.write(writer.toByteArray()); zip.closeEntry();
            }
        }
        Path out = directory.resolve("out");
        var job = new DecompilationJob().runVerified(program, out, engines(), Duration.ofSeconds(60), List.of(library));
        var verification = job.selection().verification();
        assertTrue(verification.complete(), job.selection().toString());
        assertEquals(0, verification.roundTrip().stream().mapToInt(type -> type.different()).sum(), job.selection().toString());
        assertTrue(PortableLibraries.readPlan(out).nestAccess());
        String host = Files.readString(out.resolve("selection/sources/p/Host.java"));
        assertTrue(host.contains("private int shared()"), "a private method another class of the hierarchy repeats stays private\n" + host);
        assertFalse(host.contains("private int sum("), host);
        assertTrue(Files.isRegularFile(out.resolve("portable-names/libraries/1-library.jar")));
    }

    @Test void aProgramJavaCanWriteIsLeftAlone() throws Exception {
        var classes = new TreeMap<String,byte[]>();
        for (String name : List.of("one", "two")) {
            var writer = new ClassWriter(0); writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, name, null, name.equals("one") ? "two" : "java/lang/Object", null);
            writer.visitEnd(); classes.put(name, writer.toByteArray());
        }
        assertTrue(PortableLibraries.plan(classes, new ClassRenamer.MemberPlan(Map.of(), Map.of()), List.of()).isEmpty(), "classes of one unnamed package can name each other");
        assertEquals(List.of(), PortableLibraries.write(PortableNames.NONE, List.of(), directory, directory));
    }
}
