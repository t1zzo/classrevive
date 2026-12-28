package dev.classrevive.transforms;

import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import java.util.*;

/**
 * Since Java 11 the JVM lets the classes of a nest use each other's private members. Java source gives that access only
 * inside one top-level class, so when an obfuscator renames nested classes to unrelated names, each lands in a file of its
 * own and the access no longer compiles. Such members are made package-private: a nest never spans packages. A method stays
 * private when a class above or below its own has the same signature, where dropping {@code private} would make one override
 * the other.
 */
final class NestAccess {
    /** The private members that a class printed in another source file uses. */
    static Set<ClassRenamer.MemberKey> members(Map<String,byte[]> classes) {
        var privates = new HashSet<ClassRenamer.MemberKey>(); var declared = new HashSet<ClassRenamer.MemberKey>();
        var parents = new HashMap<String,List<String>>(); var nested = new HashSet<String>();
        for (var type : classes.entrySet()) new ClassReader(type.getValue()).accept(new ClassVisitor(Opcodes.ASM9) {
            final String self = type.getKey(); boolean enumeration;
            @Override public void visit(int version, int access, String name, String signature, String superName, String[] interfaces) {
                var all = new ArrayList<String>(List.of(interfaces == null ? new String[0] : interfaces)); if (superName != null) all.add(superName);
                parents.put(self, all); enumeration = (access & Opcodes.ACC_ENUM) != 0;
            }
            @Override public void visitNestHost(String host) { nested.add(self); nested.add(host); }
            @Override public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
                if ((access & Opcodes.ACC_PRIVATE) != 0) privates.add(new ClassRenamer.MemberKey(self, name, descriptor, true));
                return null;
            }
            @Override public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                var key = new ClassRenamer.MemberKey(self, name, descriptor, false); declared.add(key);
                // An enum's constructor is private in source whatever is written.
                if ((access & Opcodes.ACC_PRIVATE) != 0 && !(enumeration && name.equals("<init>"))) privates.add(key);
                return null;
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        var result = new TreeSet<ClassRenamer.MemberKey>();
        if (nested.isEmpty() || privates.isEmpty()) return result;
        for (String self : nested) {
            byte[] bytes = classes.get(self);
            if (bytes != null) new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override public void visitMethodInsn(int opcode, String owner, String method, String type, boolean isInterface) { use(owner, method, type, false); }
                        @Override public void visitFieldInsn(int opcode, String owner, String field, String type) { use(owner, field, type, true); }
                    };
                }
                private void use(String owner, String name, String descriptor, boolean field) {
                    if (file(owner).equals(file(self))) return;
                    var key = new ClassRenamer.MemberKey(owner, name, descriptor, field);
                    if (privates.contains(key)) result.add(key);
                }
            }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        }
        result.removeIf(key -> !key.field() && !key.name().equals("<init>") && related(key, declared, parents));
        return result;
    }
    /** The top-level class a decompiler prints the class in, by its name. */
    private static String file(String name) {
        int dollar = name.indexOf('$', name.lastIndexOf('/') + 2); return dollar < 0 ? name : name.substring(0, dollar);
    }
    private static boolean related(ClassRenamer.MemberKey key, Set<ClassRenamer.MemberKey> declared, Map<String,List<String>> parents) {
        for (var other : declared) {
            if (other.owner().equals(key.owner()) || !other.name().equals(key.name()) || !other.descriptor().equals(key.descriptor())) continue;
            if (above(key.owner(), other.owner(), parents, new HashSet<>()) || above(other.owner(), key.owner(), parents, new HashSet<>())) return true;
        }
        // A superclass outside the program may declare the same method; only the JDK's roots are known not to.
        for (String type = key.owner(); type != null; ) {
            var above = parents.get(type);
            if (above == null) return !type.equals("java/lang/Object") && !type.equals("java/lang/Enum") && !type.equals("java/lang/Record");
            type = above.isEmpty() ? null : above.getLast();
        }
        return false;
    }
    private static boolean above(String from, String target, Map<String,List<String>> parents, Set<String> seen) {
        if (from.equals(target)) return true;
        return seen.add(from) && parents.getOrDefault(from, List.of()).stream().anyMatch(next -> above(next, target, parents, seen));
    }

    static void open(ClassNode node, Set<ClassRenamer.MemberKey> members) {
        if (members.isEmpty()) return;
        for (var field : node.fields) if (members.contains(new ClassRenamer.MemberKey(node.name, field.name, field.desc, true))) field.access &= ~Opcodes.ACC_PRIVATE;
        for (var method : node.methods) if (members.contains(new ClassRenamer.MemberKey(node.name, method.name, method.desc, false))) method.access &= ~Opcodes.ACC_PRIVATE;
    }
    private NestAccess() {}
}
