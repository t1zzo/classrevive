package dev.classrevive.transforms;

import org.objectweb.asm.*;
import org.objectweb.asm.commons.*;
import org.objectweb.asm.tree.*;
import java.util.*;

/**
 * Names the JVM accepts and Java source cannot write, handled over the whole program and the libraries it is compiled against:
 * <ul>
 * <li>a class of the unnamed package that a class of a named package uses (Java has no way to refer to it): the whole
 * unnamed package moves to a named one;</li>
 * <li>a class outside the program with a segment that is a reserved word or no identifier;</li>
 * <li>a member that is not private, or belongs to a library, whose name is a reserved word or no identifier (Kotlin's
 * {@code constructor-impl}). It is renamed by name, the same way everywhere, so overriding and overloading are unchanged.</li>
 * </ul>
 * The same plan is applied to the libraries' classes, so the compiler sees the names the sources use. Reads and rewrites
 * class files as data; nothing is loaded.
 */
public final class PortableNames {
    public static final String UNNAMED = "unnamed";

    /**
     * @param unnamedPackage the package (with its final slash) that receives the unnamed package's classes, or null when it stays
     * @param methods new name of each method name rewritten everywhere
     * @param fields new name of each field name rewritten everywhere
     * @param nestAccess whether private members that another source file of the nest uses become package-private ({@link NestAccess})
     */
    public record Plan(String unnamedPackage, Map<String,String> methods, Map<String,String> fields, boolean nestAccess) {
        public Plan(String unnamedPackage, Map<String,String> methods, Map<String,String> fields) { this(unnamedPackage, methods, fields, false); }
        public Plan {
            methods = Collections.unmodifiableMap(new TreeMap<>(methods)); fields = Collections.unmodifiableMap(new TreeMap<>(fields));
        }
        public boolean isEmpty() { return unnamedPackage == null && methods.isEmpty() && fields.isEmpty() && !nestAccess; }
        /** The name of a class that is not part of the program. */
        public String outside(String name) {
            if (ClassRenamer.special(name)) return name;
            String portable = ClassRenamer.portableName(name);
            return unnamedPackage != null && name.indexOf('/') < 0 ? unnamedPackage + portable : portable;
        }
    }
    public static final Plan NONE = new Plan(null, Map.of(), Map.of());

    /** Which names a set of classes uses, read from headers, descriptors, signatures and code. */
    public static final class Uses {
        final Set<String> packages = new TreeSet<>();
        final Set<String> memberNames = new HashSet<>();
        final Set<String> methods = new TreeSet<>(), fields = new TreeSet<>();
        final Set<String> refused = new HashSet<>();
        boolean unnamedFromNamed, opaque, nestAccess;
    }

    /** Whether a class of a named package uses one of the unnamed package. */
    public static boolean needsNamedPackage(Uses uses) { return uses.unnamedFromNamed; }

    public static Uses uses(Map<String,byte[]> classes) {
        var uses = new Uses();
        var declarations = new HashMap<String,Set<String>>();
        var calls = new ArrayList<String[]>();
        for (var type : classes.entrySet()) {
            String owner = type.getKey(); boolean named = owner.indexOf('/') >= 0;
            var node = new ClassNode(); new ClassReader(type.getValue()).accept(node, 0);
            if (IntegerConstantPass.hasOpaqueAttributes(node)) uses.opaque = true;
            int slash = owner.lastIndexOf('/'); uses.packages.add(slash < 0 ? "" : owner.substring(0, slash + 1));
            var declared = new HashSet<String>();
            boolean fixed = (node.access & Opcodes.ACC_ANNOTATION) != 0;
            for (var field : node.fields) {
                uses.memberNames.add(field.name); declared.add("f" + field.name);
                if (fixed || (node.access & Opcodes.ACC_RECORD) != 0) refuse(uses, field.name);
                else if ((field.access & Opcodes.ACC_PRIVATE) == 0) collect(uses.fields, field.name);
            }
            for (var method : node.methods) {
                uses.memberNames.add(method.name); declared.add("m" + method.name);
                if (fixed || (node.access & Opcodes.ACC_RECORD) != 0 && method.desc.startsWith("()")) refuse(uses, method.name);
                else if ((method.access & Opcodes.ACC_PRIVATE) == 0) collect(uses.methods, method.name);
            }
            declarations.put(owner, declared);
            // The copy is thrown away: a remapper without one does not visit method bodies.
            node.accept(new ClassRemapper(new ClassNode(), new Remapper() {
                @Override public String map(String name) {
                    if (named && name.indexOf('/') < 0 && !name.startsWith("[")) uses.unnamedFromNamed = true;
                    return name;
                }
                @Override public String mapMethodName(String holder, String name, String descriptor) {
                    if (!name.startsWith("<") && !ClassRenamer.portableMember(name)) calls.add(new String[] {holder, "m", name});
                    uses.memberNames.add(name);
                    return name;
                }
                @Override public String mapFieldName(String holder, String name, String descriptor) {
                    if (!ClassRenamer.portableMember(name)) calls.add(new String[] {holder, "f", name});
                    uses.memberNames.add(name);
                    return name;
                }
            }));
            for (var method : node.methods) for (var instruction : method.instructions)
                // A bootstrap method of the program may use the call's name as data (an encrypted key): that name stays.
                if (instruction instanceof InvokeDynamicInsnNode call && !call.bsm.getOwner().equals("java/lang/invoke/LambdaMetafactory"))
                    refuse(uses, call.name);
        }
        uses.nestAccess = !NestAccess.members(classes).isEmpty();
        // A name its holder does not declare is inherited, or belongs to a library.
        for (var call : calls) {
            if (declarations.getOrDefault(call[0], Set.of()).contains(call[1] + call[2])) continue;
            if (jdk(call[0])) refuse(uses, call[2]); else collect(call[1].equals("m") ? uses.methods : uses.fields, call[2]);
        }
        uses.methods.removeAll(uses.refused); uses.fields.removeAll(uses.refused);
        return uses;
    }

    private static void collect(Set<String> names, String name) {
        if (!name.startsWith("<") && !ClassRenamer.portableMember(name) && ClassRenamer.mappingExpressible(name)) names.add(name);
    }
    private static void refuse(Uses uses, String name) { if (!ClassRenamer.portableMember(name)) uses.refused.add(name); }
    private static boolean jdk(String owner) {
        return owner.startsWith("[") || owner.startsWith("java/") || owner.startsWith("javax/") || owner.startsWith("jdk/") || owner.startsWith("sun/");
    }

    /**
     * @param privates the renames already planned for private members, whose new names are not reused
     * @param libraryNames every member name the libraries declare, so that no new name meets one of them
     */
    public static Plan plan(Uses uses, ClassRenamer.MemberPlan privates, Set<String> libraryNames) {
        if (uses.opaque) return NONE;
        String unnamed = null;
        if (uses.unnamedFromNamed) {
            var used = new HashSet<String>(); uses.packages.forEach(name -> used.add(name.toLowerCase(Locale.ROOT)));
            unnamed = UNNAMED + "/";
            for (int suffix = 2; taken(used, unnamed); suffix++) unnamed = UNNAMED + "_cr" + suffix + "/";
        }
        return new Plan(unnamed, targets(uses.methods, false, uses, privates, libraryNames), targets(uses.fields, true, uses, privates, libraryNames), uses.nestAccess);
    }
    private static boolean taken(Set<String> packages, String candidate) { return packages.stream().anyMatch(name -> name.startsWith(candidate)); }

    private static Map<String,String> targets(Set<String> names, boolean fields, Uses uses, ClassRenamer.MemberPlan privates, Set<String> libraryNames) {
        var result = new TreeMap<String,String>(); var used = new HashSet<String>();
        for (String name : names) {
            String base = ClassRenamer.portableMemberName(name), target = base;
            for (int suffix = 2; ; suffix++) {
                String candidate = target;
                // The same old name in a private member gives the same new name on purpose: they were overloads of each other.
                boolean clash = used.contains(candidate) || uses.memberNames.contains(candidate) || libraryNames.contains(candidate)
                    || !ClassRenamer.portableMember(candidate) || privates.renamed().entrySet().stream().anyMatch(entry ->
                        entry.getKey().field() == fields && entry.getValue().equals(candidate) && !entry.getKey().name().equals(name));
                if (!clash) break;
                target = base + "_cr" + suffix;
            }
            used.add(target); result.put(name, target);
        }
        return result;
    }

    /** The member names a library class declares, or none when it cannot be read. */
    public static void declared(byte[] bytes, Set<String> names) {
        try {
            new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) { names.add(name); return null; }
                @Override public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) { names.add(name); return null; }
            }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        } catch (RuntimeException unreadable) { /* a damaged library class declares nothing the compiler could use */ }
    }

    /** A library's classes under the plan, by their new names; the same map when the plan changes none of them. */
    public static Map<String,byte[]> apply(Plan plan, Map<String,byte[]> library) {
        boolean[] changed = {false};
        var watching = new Names(plan) { @Override void changed() { changed[0] = true; } };
        for (byte[] bytes : library.values()) {
            if (changed[0]) break;
            // What javac reads is in the headers: a name used only inside a method body does not matter to it.
            try { new ClassReader(bytes).accept(new ClassRemapper(null, watching), ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES); }
            catch (RuntimeException unreadable) { /* copied as it is below */ }
        }
        if (!changed[0]) return library;
        var result = new TreeMap<String,byte[]>(); var remapper = new Names(plan);
        for (var type : library.entrySet()) {
            byte[] bytes = type.getValue(); String name = type.getKey();
            try {
                var reader = new ClassReader(bytes);
                if (!reader.getClassName().equals(name)) { result.put(name, bytes); continue; }
                var writer = new ClassWriter(0); reader.accept(new ClassRemapper(writer, remapper), 0);
                result.put(plan.outside(name), writer.toByteArray());
            } catch (RuntimeException unreadable) { result.put(name, bytes); }
        }
        return result;
    }

    private static class Names extends Remapper {
        private final Plan plan;
        Names(Plan plan) { this.plan = plan; }
        void changed() {}
        private String note(String from, String to) { if (!from.equals(to)) changed(); return to; }
        @Override public String map(String name) { return note(name, plan.outside(name)); }
        @Override public String mapMethodName(String owner, String name, String descriptor) { return note(name, plan.methods().getOrDefault(name, name)); }
        @Override public String mapInvokeDynamicMethodName(String name, String descriptor) { return note(name, plan.methods().getOrDefault(name, name)); }
        @Override public String mapFieldName(String owner, String name, String descriptor) { return note(name, plan.fields().getOrDefault(name, name)); }
        @Override public String mapInnerClassName(String name, String owner, String inner) { return innerName(this, name, owner, inner); }
    }
    /** ASM takes what follows the last {@code $} once the package changes, which cuts an inner name that has a {@code $} itself. */
    static String innerName(Remapper remapper, String name, String owner, String inner) {
        if (inner == null) return null;
        String mapped = remapper.map(name), simple = mapped.substring(mapped.lastIndexOf('/') + 1);
        if (simple.equals(name.substring(name.lastIndexOf('/') + 1))) return inner;
        String outer = owner == null ? null : remapper.map(owner);
        if (outer != null && mapped.startsWith(outer + "$")) return mapped.substring(outer.length() + 1);
        int index = simple.lastIndexOf('$') + 1;
        while (index < simple.length() && Character.isDigit(simple.charAt(index))) index++;
        return simple.substring(index);
    }
    private PortableNames() {}
}
