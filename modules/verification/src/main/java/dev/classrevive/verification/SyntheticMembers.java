package dev.classrevive.verification;

import java.util.*;
import org.objectweb.asm.*;

/**
 * Members marked synthetic are hidden from javac when it reads a class file, though the program calls them by name: Kotlin's
 * {@code startsWith$default} and constructors with default arguments, or accessors of nested classes an obfuscator pulled
 * apart. A recovered source that writes such a call is right and still does not compile against the class files. For the
 * compiler only, the members another class of the program uses lose the mark. Bridge methods keep it: they repeat a method
 * under another return type, and showing both makes calls ambiguous.
 */
public final class SyntheticMembers {
    /** Each member used from outside the class that owns the reference: {@code name + descriptor} to the owners named. */
    private final Map<String,Set<String>> uses = new HashMap<>();
    private final Map<String,Set<String>> declared = new HashMap<>();

    /** @param program the classes whose calls count, by internal name */
    public SyntheticMembers(Map<String,byte[]> program) {
        for (var type : program.values()) read(type, true);
    }
    private void read(byte[] type, boolean code) {
        try {
            var reader = new ClassReader(type); String self = reader.getClassName();
            declared.computeIfAbsent(self, key -> new HashSet<>());
            reader.accept(new ClassVisitor(Opcodes.ASM9) {
                @Override public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
                    declared.computeIfAbsent(self, key -> new HashSet<>()).add(name + ":" + descriptor); return null;
                }
                @Override public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                    declared.computeIfAbsent(self, key -> new HashSet<>()).add(name + descriptor);
                    return !code ? null : new MethodVisitor(Opcodes.ASM9) {
                        @Override public void visitMethodInsn(int opcode, String owner, String method, String type, boolean isInterface) { use(self, owner, method + type); }
                        @Override public void visitFieldInsn(int opcode, String owner, String field, String type) { use(self, owner, field + ":" + type); }
                    };
                }
            }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES | (code ? 0 : ClassReader.SKIP_CODE));
        } catch (RuntimeException unreadable) { /* a class ASM cannot read names nothing here */ }
    }
    private void use(String self, String owner, String member) {
        if (!owner.equals(self)) uses.computeIfAbsent(member, key -> new HashSet<>()).add(owner);
    }

    private boolean used(String owner, String member) {
        var owners = uses.get(member);
        if (owners == null) return false;
        // Named through a subclass, the reference's owner does not declare the member itself.
        return owners.contains(owner) || owners.stream().anyMatch(other -> declared.containsKey(other) && !declared.get(other).contains(member));
    }

    /** The class with its used synthetic members shown, or the same array when there are none. */
    public byte[] shown(byte[] bytes) {
        try {
            var reader = new ClassReader(bytes); String self = reader.getClassName(); boolean[] changed = {false};
            var writer = new ClassWriter(reader, 0);
            reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
                private int access(int access, String member) {
                    if ((access & Opcodes.ACC_SYNTHETIC) == 0 || (access & (Opcodes.ACC_BRIDGE | Opcodes.ACC_ABSTRACT | Opcodes.ACC_PRIVATE)) != 0 || !used(self, member)) return access;
                    changed[0] = true; return access & ~Opcodes.ACC_SYNTHETIC;
                }
                @Override public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
                    // Bridge and volatile share a bit, and so do varargs and transient: fields only have the synthetic mark checked.
                    boolean show = (access & Opcodes.ACC_SYNTHETIC) != 0 && (access & Opcodes.ACC_PRIVATE) == 0 && used(self, name + ":" + descriptor);
                    changed[0] |= show;
                    return super.visitField(show ? access & ~Opcodes.ACC_SYNTHETIC : access, name, descriptor, signature, value);
                }
                @Override public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                    return super.visitMethod(access(access, name + descriptor), name, descriptor, signature, exceptions);
                }
            }, 0);
            return changed[0] ? writer.toByteArray() : bytes;
        } catch (RuntimeException unreadable) { return bytes; }
    }

    /** {@link #shown} over a class set; the same map when nothing changes. */
    public Map<String,byte[]> shown(Map<String,byte[]> classes) {
        // Kotlin's StringsKt inherits from a chain of hidden classes: which one declares a member decides what is shown.
        for (var type : classes.values()) read(type, false);
        Map<String,byte[]> result = classes;
        for (var type : classes.entrySet()) {
            byte[] bytes = shown(type.getValue());
            if (bytes == type.getValue()) continue;
            if (result == classes) result = new TreeMap<>(classes);
            result.put(type.getKey(), bytes);
        }
        return result;
    }
}
