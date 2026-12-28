package dev.classrevive.verification;

import dev.classrevive.bytecode.ClassInspector;
import dev.classrevive.model.ClassInfo;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.zip.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.objectweb.asm.Opcodes.*;

/** Calls to members javac hides in class files; built with ASM, nothing runs. */
class SyntheticMembersTest {
    @TempDir Path directory;

    static void body(ClassWriter writer, int access, String name, String descriptor, java.util.function.Consumer<MethodVisitor> code) {
        var method = writer.visitMethod(access, name, descriptor, null, null); method.visitCode(); code.accept(method); method.visitMaxs(2, 4); method.visitEnd();
    }
    /** {@code Lib.call$default(int)} is used by {@code User}, {@code Lib.idle$default(int)} by nobody, and {@code Lib.bridge()} is a bridge. */
    static Map<String,byte[]> program() {
        var lib = new ClassWriter(0); lib.visit(V1_8, ACC_PUBLIC | ACC_SUPER, "p/Lib", null, "java/lang/Object", null);
        for (String name : List.of("call$default", "idle$default"))
            body(lib, ACC_PUBLIC | ACC_STATIC | ACC_SYNTHETIC, name, "(I)I", m -> { m.visitVarInsn(ILOAD, 0); m.visitInsn(IRETURN); });
        body(lib, ACC_PUBLIC | ACC_STATIC | ACC_SYNTHETIC | ACC_BRIDGE, "bridge", "()I", m -> { m.visitInsn(ICONST_1); m.visitInsn(IRETURN); });
        var user = new ClassWriter(0); user.visit(V1_8, ACC_PUBLIC | ACC_SUPER, "p/User", null, "java/lang/Object", null);
        body(user, ACC_PUBLIC, "<init>", "()V", m -> { m.visitVarInsn(ALOAD, 0); m.visitMethodInsn(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false); m.visitInsn(RETURN); });
        body(user, ACC_PUBLIC | ACC_STATIC, "go", "()I", m -> {
            m.visitInsn(ICONST_5); m.visitMethodInsn(INVOKESTATIC, "p/Lib", "call$default", "(I)I", false);
            m.visitMethodInsn(INVOKESTATIC, "p/Lib", "bridge", "()I", false); m.visitInsn(IADD); m.visitInsn(IRETURN);
        });
        return new TreeMap<>(Map.of("p/Lib", lib.toByteArray(), "p/User", user.toByteArray()));
    }
    static Set<String> hidden(byte[] bytes) {
        var names = new TreeSet<String>();
        new ClassReader(bytes).accept(new ClassVisitor(ASM9) {
            @Override public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                if ((access & ACC_SYNTHETIC) != 0) names.add(name); return null;
            }
        }, 0);
        return names;
    }

    @Test void onlyUsedMembersThatAreNoBridgesAreShown() {
        var program = program(); var shown = new SyntheticMembers(program).shown(program);
        assertEquals(Set.of("bridge", "idle$default"), hidden(shown.get("p/Lib")));
        assertEquals(Set.of("bridge", "call$default", "idle$default"), hidden(program.get("p/Lib")), "the classes that are compared stay as they were");
        assertSame(program.get("p/User"), shown.get("p/User"));
        var alone = new TreeMap<>(Map.of("p/Lib", program.get("p/Lib")));
        assertSame(alone, new SyntheticMembers(alone).shown(alone), "nothing outside the class calls them");
    }

    @Test void aLibraryMemberCalledThroughAnEmptySubclassIsShown() {
        var facade = new ClassWriter(0); facade.visit(V1_8, ACC_PUBLIC | ACC_SUPER, "p/Facade", null, "p/Lib", null);
        var user = new ClassWriter(0); user.visit(V1_8, ACC_PUBLIC | ACC_SUPER, "p/User", null, "java/lang/Object", null);
        body(user, ACC_PUBLIC | ACC_STATIC, "go", "()I", m -> { m.visitInsn(ICONST_5); m.visitMethodInsn(INVOKESTATIC, "p/Facade", "call$default", "(I)I", false); m.visitInsn(IRETURN); });
        var library = new TreeMap<>(Map.of("p/Lib", program().get("p/Lib"), "p/Facade", facade.toByteArray()));
        var shown = new SyntheticMembers(Map.of("p/User", user.toByteArray())).shown(library);
        assertEquals(Set.of("bridge", "idle$default"), hidden(shown.get("p/Lib")));
    }

    @Test void aFileThatCallsOneCompilesAgainstTheOriginalClasses() throws Exception {
        var program = program(); program.put("p/User", withoutBridgeCall());
        Path jar = directory.resolve("classes.jar"), sources = Files.createDirectories(directory.resolve("sources/p"));
        var originals = new ArrayList<ClassInfo>();
        try (var zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (var type : program.entrySet()) {
                zip.putNextEntry(new ZipEntry(type.getKey() + ".class")); zip.write(type.getValue()); zip.closeEntry();
                originals.add(new ClassInspector().inspect(type.getValue()));
            }
        }
        Files.writeString(sources.resolve("User.java"), "package p; public class User { public static int go() { return Lib.call$default(5); } }");
        Files.writeString(sources.resolve("Broken.java"), "package p; public class Broken { int x = missing; }");
        var result = new PartialRoundTrip().measure(directory.resolve("sources"), directory.resolve("per-file"), originals, Duration.ofSeconds(60), List.of(), jar);
        assertEquals(1, result.compiledFiles(), result.toString());
        assertEquals(0, result.different(), result.toString());
        assertFalse(Files.exists(directory.resolve("per-file-originals.jar")), "the compiler's copy is not kept");
    }
    private static byte[] withoutBridgeCall() {
        var user = new ClassWriter(0); user.visit(V1_8, ACC_PUBLIC | ACC_SUPER, "p/User", null, "java/lang/Object", null);
        body(user, ACC_PUBLIC, "<init>", "()V", m -> { m.visitVarInsn(ALOAD, 0); m.visitMethodInsn(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false); m.visitInsn(RETURN); });
        body(user, ACC_PUBLIC | ACC_STATIC, "go", "()I", m -> { m.visitInsn(ICONST_5); m.visitMethodInsn(INVOKESTATIC, "p/Lib", "call$default", "(I)I", false); m.visitInsn(IRETURN); });
        return user.toByteArray();
    }
}
