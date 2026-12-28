package dev.classrevive.transforms;

import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.objectweb.asm.Opcodes.*;

class PortableNamesTest {
    static final ClassRenamer.MemberPlan NO_PRIVATE = new ClassRenamer.MemberPlan(Map.of(), Map.of());

    static ClassWriter type(String name, int access) {
        var writer = new ClassWriter(0); writer.visit(V17, access, name, null, "java/lang/Object", null); return writer;
    }
    static void method(ClassWriter writer, int access, String name, Runnable none, String... calls) {
        var method = writer.visitMethod(access, name, "()V", null, null); method.visitCode();
        for (int i = 0; i < calls.length; i += 2) method.visitMethodInsn(INVOKESTATIC, calls[i], calls[i + 1], "()V", false);
        method.visitInsn(RETURN); method.visitMaxs(0, 1); method.visitEnd();
    }
    static ClassNode read(byte[] bytes) { var node = new ClassNode(); new ClassReader(bytes).accept(node, 0); return node; }

    @Test void reservedWordsInClassAndPackageNamesGetASuffix() {
        assertEquals(Map.of("p/if", "p/if_", "p/if$do", "p/if_$do_", "p/A$record", "p/A$record_", "new/B", "new_/B"),
            ClassRenamer.portableIdentities(List.of("p/if", "p/if$do", "p/A", "p/A$record", "p/A$1", "new/B", "yield/C")));
        assertEquals(Map.of(), ClassRenamer.portableIdentities(List.of("p/if", "p/a", "p/a/b"), null, false), "off for Android inputs");
    }
    @Test void aClassNamedLikeAPackageMovesAside() {
        assertEquals(Map.of("p/a", "p/a_cr2", "p/a$x", "p/a_cr2$x"), ClassRenamer.portableIdentities(List.of("p/a", "p/a$x", "p/a/b")));
    }
    @Test void theUnnamedPackageMovesAsAWhole() {
        assertEquals(Map.of("a", "unnamed/a", "A", "unnamed/A", "do", "unnamed/do_"), withoutCase(ClassRenamer.portableIdentities(List.of("a", "do", "p/B"), "unnamed/", true)));
        assertEquals("unnamed/a_cr2", ClassRenamer.portableIdentities(List.of("a", "A", "p/B"), "unnamed/", true).get("a"));
    }
    private static Map<String,String> withoutCase(Map<String,String> plan) { var all = new TreeMap<>(plan); all.put("A", "unnamed/A"); return all; }

    @Test void plansOnlyNamesThatCanChangeEverywhere() {
        var a = type("p/A", ACC_PUBLIC);
        method(a, ACC_PUBLIC, "do", null, "lib/K", "x-impl", "lib/K", "fine", "q", "go", "java/lang/Odd", "jdk-name");
        method(a, ACC_PUBLIC, "for_", null); method(a, ACC_PUBLIC, "for", null);
        method(a, ACC_PRIVATE, "int", null);
        var indy = a.visitMethod(ACC_PUBLIC, "keyed-call", "()V", null, null); indy.visitCode();
        indy.visitInvokeDynamicInsn("keyed-call", "()V", new Handle(H_INVOKESTATIC, "p/A", "boot", "()V", false)); indy.visitInsn(RETURN); indy.visitMaxs(0, 1); indy.visitEnd();
        var note = type("p/Note", ACC_PUBLIC | ACC_ANNOTATION | ACC_INTERFACE | ACC_ABSTRACT); note.visitMethod(ACC_PUBLIC | ACC_ABSTRACT, "class", "()I", null, null).visitEnd();
        var classes = new TreeMap<>(Map.of("p/A", a.toByteArray(), "p/Note", note.toByteArray()));
        var plan = PortableNames.plan(PortableNames.uses(classes), NO_PRIVATE, Set.of("x_impl"));
        assertEquals("unnamed/", plan.unnamedPackage(), "p/A calls class q of the unnamed package");
        assertEquals(Map.of("do", "do_", "for", "for__cr2", "x-impl", "x_impl_cr2"), plan.methods());

        var renamed = new ClassRenamer().rename(classes, Map.of(), List.of(), false, false, plan);
        var calls = new ArrayList<String>();
        for (var node : read(renamed.classes().get("p/A")).methods) for (var step : node.instructions) if (step instanceof MethodInsnNode call) calls.add(call.owner + "." + call.name);
        assertEquals(List.of("lib/K.x_impl_cr2", "lib/K.fine", "unnamed/q.go", "java/lang/Odd.jdk-name"), calls);
    }
    @Test void theUnnamedPackageKeepsClearOfAnExistingOne() {
        var a = type("p/A", ACC_PUBLIC); method(a, ACC_PUBLIC, "m", null, "q", "go");
        var classes = Map.of("p/A", a.toByteArray(), "Unnamed/x/B", type("Unnamed/x/B", ACC_PUBLIC).toByteArray());
        assertEquals("unnamed_cr2/", PortableNames.plan(PortableNames.uses(classes), NO_PRIVATE, Set.of()).unnamedPackage());
    }
    @Test void librariesFollowThePlanAndOthersAreUntouched() {
        var plan = new PortableNames.Plan("unnamed/", Map.of("x-impl", "x_impl"), Map.of());
        var k = type("lib/K", ACC_PUBLIC); method(k, ACC_PUBLIC | ACC_STATIC, "x-impl", null); method(k, ACC_PUBLIC | ACC_STATIC, "y-impl", null);
        var library = new TreeMap<>(Map.of("lib/K", k.toByteArray(), "bew", type("bew", ACC_PUBLIC).toByteArray(), "lib/Broken", new byte[] {1, 2, 3}));
        var result = PortableNames.apply(plan, library);
        assertEquals(Set.of("lib/K", "unnamed/bew", "lib/Broken"), result.keySet());
        assertEquals(List.of("x_impl", "y-impl"), read(result.get("lib/K")).methods.stream().map(m -> m.name).toList());
        var plain = new TreeMap<>(Map.of("lib/P", type("lib/P", ACC_PUBLIC).toByteArray()));
        assertSame(plain, PortableNames.apply(plan, plain));
    }
    @Test void theMappingFileCarriesThePlan() {
        var plan = MappingFile.parse("option names = portable\noption unnamed-package = unnamed\nmethod *#x-impl = x_impl\nfield *#do = do_\n".getBytes(StandardCharsets.UTF_8)).portable();
        assertEquals(new PortableNames.Plan("unnamed/", Map.of("x-impl", "x_impl"), Map.of("do", "do_")), plan);
        assertNull(MappingFile.parse("class a = b".getBytes(StandardCharsets.UTF_8)).portable());
        for (String bad : List.of("method *#a-b = a_b", "option names = portable\nmethod *#a = if", "option names = portable\nmethod *#<init> = x"))
            assertThrows(IllegalArgumentException.class, () -> MappingFile.parse(bad.getBytes(StandardCharsets.UTF_8)), bad);
    }
}
