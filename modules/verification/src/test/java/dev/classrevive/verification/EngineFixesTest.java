package dev.classrevive.verification;

import java.nio.file.*;
import java.util.*;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** Gaps in engine output, closed from class files compiled here; nothing runs. */
class EngineFixesTest {
    @TempDir Path directory;

    Map<String,byte[]> compile(Map<String,String> sources) throws Exception {
        Path root = Files.createDirectories(directory.resolve("in")), classes = Files.createDirectories(directory.resolve("bin"));
        var command = new ArrayList<>(List.of("--release", "11", "-d", classes.toString()));
        for (var source : sources.entrySet()) {
            Path file = root.resolve(source.getKey()); Files.createDirectories(file.getParent()); command.add(Files.writeString(file, source.getValue()).toString());
        }
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, command.toArray(String[]::new)));
        var result = new TreeMap<String,byte[]>();
        try (var walk = Files.walk(classes)) {
            for (Path file : walk.filter(Files::isRegularFile).toList())
                result.put(classes.relativize(file).toString().replace('\\', '/').replaceAll("\\.class$", ""), Files.readAllBytes(file));
        }
        return result;
    }

    @Test void theDroppedArrayOfAKotlinEnumBecomesValues() throws Exception {
        var fixes = new EngineFixes(compile(Map.of("p/E.java", "package p; public enum E { A, B; static class In { enum F { C } } }", "p/N.java", "package p; class N { static N[] $VALUES; }")));
        var found = new ArrayList<EngineFixes.Fix>();
        assertEquals("enum E { A, B;\n Object e = EnumEntriesKt.enumEntries(values()); }", fixes.fix("p/E.java", "enum E { A, B;\n Object e = EnumEntriesKt.enumEntries($VALUES); }", found));
        assertEquals(List.of(new EngineFixes.Fix("p/E.java", 2, "enum-entries")), found);
        assertEquals("x = EnumEntriesKt.enumEntries((Enum[]) E.values());".replace("(Enum[]) ", ""), fixes.fix("p/E.java", "x = EnumEntriesKt.enumEntries(E.$VALUES);", found));
        for (String same : List.of("E[] $VALUES = a(); x = enumEntries($VALUES);", "x = enumEntries(other);", "// enumEntries($VALUES)")) assertEquals(same, fixes.fix("p/E.java", same, found), same);
        assertEquals("x = enumEntries($VALUES);", fixes.fix("p/N.java", "x = enumEntries($VALUES);", found), "N is no enum");
        assertEquals("x = enumEntries($VALUES);", fixes.fix("q/Unknown.java", "x = enumEntries($VALUES);", found));
    }

    @Test void aLambdaThatCapturesThisGetsItsNameBack() throws Exception {
        var fixes = new EngineFixes(compile(Map.of("p/L.java", """
            package p;
            import java.util.function.*;
            class L {
                static Function<String,Object> one, two, three;
                L(L other) {
                    L self = this;
                    one = x -> go(self, x); two = x -> mixed(other, x);
                }
                void again(L other) { three = x -> { return both(this, other, x); }; }
                static Object go(L l, String s) { return l; }
                static Object mixed(L l, String s) { return l; }
                static Object both(L a, L b, String s) { return a; }
            }""")));
        // javac names the methods itself: a lambda without an instance use is static and takes what it captures.
        var found = new ArrayList<EngineFixes.Fix>();
        assertEquals("f(v1 -> { return lambda$new$0(this, v1); });", fixes.fix("p/L.java", "f(v1 -> { return lambda$new$0(r0, v1); });", found));
        assertEquals(1, found.size());
        for (String same : List.of("f(v1 -> { return lambda$new$1(r0, v1); });", "Object r0 = null; f(v1 -> { return lambda$new$0(r0, v1); });",
            "f(v1 -> { return unknown(r0, v1); });", "f(v1 -> { return lambda$new$0(a, v1); });")) assertEquals(same, fixes.fix("p/L.java", same, found), same);
    }

    @Test void theEnginesOwnTreeIsNeverEdited() throws Exception {
        var fixes = new EngineFixes(compile(Map.of("p/E.java", "package p; public enum E { A }")));
        Path tree = Files.createDirectories(directory.resolve("tree/p")).getParent(), copy = directory.resolve("copy");
        Files.writeString(tree.resolve("p/Other.java"), "class Other {}");
        assertEquals(tree, fixes.apply(tree, copy).sources()); assertFalse(Files.exists(copy));
        Files.writeString(tree.resolve("p/E.java"), "enumEntries($VALUES)");
        var result = fixes.apply(tree, copy);
        assertEquals(copy, result.sources()); assertEquals("enumEntries($VALUES)", Files.readString(tree.resolve("p/E.java")));
        assertEquals("enumEntries(values())", Files.readString(copy.resolve("p/E.java"))); assertEquals("class Other {}", Files.readString(copy.resolve("p/Other.java")));
    }
}
