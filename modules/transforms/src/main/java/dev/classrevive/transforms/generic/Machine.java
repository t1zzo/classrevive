package dev.classrevive.transforms.generic;

import dev.classrevive.transforms.skid.Interpret;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;
import java.util.*;

/**
 * A concrete, bounded interpreter for the decoders an obfuscator adds to a jar, whatever tool wrote them. It follows the
 * jar's bytecode on values of its own and never defines, loads or initializes a jar class: objects of jar classes are
 * {@link Instance}s, the JDK is reached only through {@link PureJdk}'s allowlist, and stack traces, class names and method
 * handles are answered by models. Everything else, and every budget overrun, is a {@link Refusal}.
 *
 * <p><b>What a result depends on.</b> A value is only as good as the static fields it was read from. {@link #evaluate} keeps
 * a result when (1) every write to such a field in the jar was made by code this evaluation followed or by an initializer
 * that ran to its end, (2) nothing else in the jar could change an array or object held there, or read a field the decoder
 * writes, and (3) running it a second time gives the same result, so caches the decoder fills do not matter.
 *
 * <p>An initializer that reaches code outside this subset stops there; the fields it set before are usable under rule 1.
 */
final class Machine implements Opcodes {
    static final long CALL_STEPS = 5_000_000L, INIT_STEPS = 50_000_000L, TOTAL_STEPS = 1_500_000_000L;
    static final int MAX_DEPTH = 256, MAX_OBJECTS = 1 << 18;

    static final class Refusal extends RuntimeException {
        Refusal(String why) { super(why, null, false, false); }
    }
    /** A Java exception thrown by the interpreted code. */
    private static final class Thrown extends RuntimeException {
        final transient Object value;
        Thrown(Object value) { super(null, null, false, false); this.value = value; }
    }

    /** A boxed primitive, kept apart from the primitive itself; {@code value} is the real {@code java.lang} box. */
    record Box(Object value) {}
    /** A class constant: an internal name, an array descriptor or a primitive descriptor. */
    record ClassRef(String name) {}
    record LookupRef(String owner) {}
    record Trace(String owner, String method) {}
    /** The known top of a stack trace; the callers below it are not known, and asking for them is refused. */
    record TraceArray(List<Trace> known) {}
    record MethodTypeRef(String desc) {}
    /** A method handle: a jar or JDK member ({@code tag} as in {@link Handle}), or a constant ({@code tag} 0). */
    record MethodRef(int tag, String owner, String name, String desc, boolean itf, Object constant, List<Object> bound, String type) {
        MethodRef as(String type) { return new MethodRef(tag, owner, name, desc, itf, constant, bound, type); }
    }
    static final class Site {
        MethodRef target; final String type;
        Site(MethodRef target, String type) { this.target = target; this.type = type; }
    }
    static final class RefArray {
        final String component; final Object[] values;
        RefArray(String component, Object[] values) { this.component = component; this.values = values; }
    }
    static final class Instance {
        final String type; final Map<String,Object> fields = new HashMap<>();
        Instance(String type) { this.type = type; }
    }
    /** An exception of a JDK class. */
    static final class JdkThrowable {
        final String type; String message; final List<Trace> trace;
        JdkThrowable(String type, String message, List<Trace> trace) { this.type = type; this.message = message; this.trace = trace; }
    }
    private static final class Uninitialized {
        final String type; Object built;
        Uninitialized(String type) { this.type = type; }
    }
    private enum Opaque { THREAD, LOADER }
    private enum State { RUNNING, DONE, PARTIAL, REFUSED }

    private record Code(AbstractInsnNode[] insns, Map<AbstractInsnNode,Integer> index) {}
    private record Use(MethodNode method, AbstractInsnNode insn, boolean elementRead) {}

    private final Map<String,ClassNode> nodes;
    private final Map<String,Map<String,Object>> statics = new HashMap<>();
    private final Map<String,State> states = new HashMap<>();
    private final Map<MethodNode,Code> code = new IdentityHashMap<>();
    private final Map<String,List<Use>> writes = new HashMap<>(), reads = new HashMap<>();
    private final Map<MethodNode,String> owners = new IdentityHashMap<>();
    /** Static writes some initializer executed. */
    private final Set<AbstractInsnNode> initialized = Collections.newSetFromMap(new IdentityHashMap<>());
    /** Methods the current evaluation (or an initializer) followed, and those it must have followed to be trusted. */
    private Set<MethodNode> visited = Collections.newSetFromMap(new IdentityHashMap<>());
    /** Methods an initializer followed: what they did to a field is part of the state it left. */
    private final Set<MethodNode> initializers = Collections.newSetFromMap(new IdentityHashMap<>());
    private Set<MethodNode> required = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Deque<Trace> frames = new ArrayDeque<>();
    private final Set<String> decodingInitializers = new HashSet<>();
    private long steps, limit = CALL_STEPS, total;
    private int objects, initializing;
    private boolean decoded;

    Machine(Collection<ClassNode> classes) {
        nodes = new HashMap<>();
        for (var node : classes) nodes.putIfAbsent(node.name, node);
        for (var node : nodes.values()) for (var method : node.methods) {
            owners.put(method, node.name);
            for (var insn : method.instructions) if (insn instanceof FieldInsnNode field && (field.getOpcode() == GETSTATIC || field.getOpcode() == PUTSTATIC)) {
                String key = field.name + ":" + field.desc, declaring = staticOwner(field.owner, key);
                if (declaring == null) continue;
                (field.getOpcode() == PUTSTATIC ? writes : reads).computeIfAbsent(declaring + "." + key, k -> new ArrayList<>())
                    .add(new Use(method, insn, field.getOpcode() == GETSTATIC && elementRead(insn)));
            }
        }
    }

    /** {@code getstatic; <one push>; xaload} or {@code getstatic; arraylength}: the array itself goes nowhere else. */
    private static boolean elementRead(AbstractInsnNode insn) {
        var next = real(insn.getNext());
        if (next == null) return false;
        if (next.getOpcode() == ARRAYLENGTH) return true;
        boolean push = next.getOpcode() >= ICONST_M1 && next.getOpcode() <= ICONST_5 || next.getOpcode() == BIPUSH || next.getOpcode() == SIPUSH
            || next.getOpcode() == ILOAD || next instanceof LdcInsnNode;
        var load = push ? real(next.getNext()) : null;
        return load != null && load.getOpcode() >= IALOAD && load.getOpcode() <= SALOAD;
    }
    static AbstractInsnNode real(AbstractInsnNode insn) {
        while (insn != null && insn.getOpcode() < 0) insn = insn.getNext();
        return insn;
    }

    /** {@code owner.name(desc)} of a method of the jar. */
    String name(MethodNode method) { return owners.get(method) + "." + method.name + method.desc; }
    boolean isJar(String type) { return nodes.containsKey(type); }
    ClassNode node(String type) { return nodes.get(type); }
    long steps() { return total; }
    boolean exhausted() { return total >= TOTAL_STEPS; }

    /** What an evaluation gave: the value, whether it decoded something (XOR or a cipher), and the methods it followed. */
    record Outcome(Object value, boolean decoded, Set<MethodNode> followed) {}
    interface Work { Object run(); }

    /**
     * Runs {@code work} as code of {@code owner.method} would, twice, under the rules above; refused otherwise.
     */
    Outcome evaluate(String owner, String method, Work work) {
        Outcome first = once(owner, method, work), second = once(owner, method, work);
        if (!same(first.value(), second.value())) throw new Refusal("a second evaluation gives another result");
        return new Outcome(first.value(), first.decoded() || second.decoded(), first.followed());
    }
    private static boolean same(Object a, Object b) {
        if (a instanceof MethodRef x && b instanceof MethodRef y) return x.tag() == y.tag() && x.owner().equals(y.owner()) && x.name().equals(y.name())
            && x.desc().equals(y.desc()) && x.bound().size() == y.bound().size() && Objects.equals(x.constant(), y.constant());
        return a == null ? b == null : a.equals(b) || a.getClass().isArray() || a instanceof RefArray;
    }
    private Outcome once(String owner, String method, Work work) {
        steps = 0; limit = CALL_STEPS; decoded = false; objects = 0; initializing = 0;
        visited = Collections.newSetFromMap(new IdentityHashMap<>()); required = Collections.newSetFromMap(new IdentityHashMap<>());
        frames.clear(); frames.push(new Trace(owner, method));
        try {
            Object value = work.run();
            for (var needed : required) if (!visited.contains(needed) && !initializers.contains(needed))
                throw new Refusal("a static field it reads is also used by " + owners.get(needed) + "." + needed.name);
            return new Outcome(value, decoded, visited);
        } catch (Thrown thrown) {
            throw new Refusal("throws " + typeOf(thrown.value));
        } catch (StackOverflowError overflow) {
            throw new Refusal("stack overflow");
        } finally { total += steps; }
    }

    // ------------------------------------------------------------------ entry points used by a Work

    Object callStatic(String owner, String name, String desc, Object[] args) {
        for (String t = owner; t != null && nodes.containsKey(t); t = nodes.get(t).superName) {
            var method = method(nodes.get(t), name, desc);
            if (method != null) {
                if ((method.access & ACC_STATIC) == 0) throw new Refusal("instance method");
                boolean own = sameOrSuper(frames.peek().owner(), t);
                initialize(t);
                // A call that is removed must not take a visible initializer with it.
                if (!own && states.get(t) != State.DONE) throw new Refusal("the initializer of " + t + " was not followed to its end");
                return invoke(t, method, null, args);
            }
        }
        throw new Refusal("missing " + owner + "." + name);
    }
    private boolean sameOrSuper(String type, String target) {
        for (String t = type; t != null; ) {
            if (t.equals(target)) return true;
            var node = nodes.get(t);
            t = node == null ? null : node.superName;
        }
        return false;
    }
    Object readStatic(String owner, String name, String desc) {
        String key = name + ":" + desc, declaring = staticOwner(owner, key);
        if (declaring == null) throw new Refusal("field " + owner + "." + name);
        initialize(declaring);
        return trusted(declaring, key);
    }
    /** Whether the initializer of the class declaring this field decoded something while it ran. */
    boolean decodedByInitializer(String owner, String name, String desc) {
        String declaring = staticOwner(owner, name + ":" + desc);
        return declaring != null && decodingInitializers.contains(declaring);
    }
    Object callHandle(MethodRef handle, Object[] args) { return invokeHandle(handle, args); }

    /** The call site a bootstrap method of the jar links for one {@code invokedynamic}. */
    MethodRef link(String caller, InvokeDynamicInsnNode site) {
        var args = new Object[site.bsmArgs.length + 3];
        args[0] = new LookupRef(caller); args[1] = site.name.intern(); args[2] = new MethodTypeRef(site.desc);
        var types = Type.getArgumentTypes(site.bsm.getDesc());
        boolean varargs = false;
        var target = nodes.get(site.bsm.getOwner());
        var method = target == null ? null : method(target, site.bsm.getName(), site.bsm.getDesc());
        if (method == null || site.bsm.getTag() != H_INVOKESTATIC) throw new Refusal("bootstrap outside the jar");
        for (int i = 0; i < site.bsmArgs.length; i++) args[i + 3] = constant(site.bsmArgs[i]);
        if ((method.access & ACC_VARARGS) != 0 && types[types.length - 1].getSort() == Type.ARRAY) varargs = true;
        if (varargs) {
            int fixed = types.length - 1;
            if (args.length < fixed) throw new Refusal("bootstrap arguments");
            var rest = new Object[args.length - fixed];
            for (int i = 0; i < rest.length; i++) rest[i] = box(args[fixed + i]);
            args = Arrays.copyOf(args, fixed + 1);
            args[fixed] = new RefArray(types[fixed].getDescriptor().substring(1), rest);
        }
        if (args.length != types.length) throw new Refusal("bootstrap arguments");
        for (int i = 3; i < args.length; i++) if (types[i].getSort() == Type.OBJECT) args[i] = box(args[i]);
        Object value = callStatic(site.bsm.getOwner(), site.bsm.getName(), site.bsm.getDesc(), args);
        if (!(value instanceof Site linked) || linked.target == null) throw new Refusal("the bootstrap gives no call site");
        return linked.target;
    }
    private static Object box(Object value) {
        return value instanceof Integer || value instanceof Long || value instanceof Float || value instanceof Double ? new Box(value) : value;
    }

    // ------------------------------------------------------------------ static fields and initializers

    private Object trusted(String declaring, String key) {
        State state = states.get(declaring);
        for (var write : writes.getOrDefault(declaring + "." + key, List.of())) {
            if (initialized.contains(write.insn())) continue;
            if (state == State.DONE && write.method().name.equals("<clinit>") && owners.get(write.method()).equals(declaring)) continue;
            required.add(write.method());
            if (write.method().name.equals("<clinit>")) throw new Refusal("the initializer of " + declaring + " was not followed to " + key);
        }
        if (!statics.containsKey(declaring) || !statics.get(declaring).containsKey(key)) throw new Refusal("field " + declaring + "." + key);
        Object value = statics.get(declaring).get(key);
        if (value != null && !(value instanceof String) && !(value instanceof Integer) && !(value instanceof Long) && !(value instanceof Float)
            && !(value instanceof Double) && !(value instanceof Box))
            for (var read : reads.getOrDefault(declaring + "." + key, List.of())) if (!read.elementRead()) required.add(read.method());
        return value;
    }

    private void initialize(String type) {
        var state = states.get(type);
        if (state == State.REFUSED) throw new Refusal("the initializer of " + type + " was refused");
        if (state != null) return;
        var node = nodes.get(type);
        if (node == null) return;
        states.put(type, State.RUNNING);
        if (node.superName != null && nodes.containsKey(node.superName)) initialize(node.superName);
        var map = statics.computeIfAbsent(type, k -> new HashMap<>());
        for (var field : node.fields) if ((field.access & ACC_STATIC) != 0)
            map.put(field.name + ":" + field.desc, field.value instanceof String text ? text.intern() : field.value != null ? field.value : zero(field.desc));
        var clinit = method(node, "<clinit>", "()V");
        if (clinit == null || clinit.instructions.size() == 0) { states.put(type, State.DONE); return; }
        long savedSteps = steps, savedLimit = limit; boolean savedDecoded = decoded, outer = initializing++ == 0;
        if (outer) { steps = 0; limit = INIT_STEPS; }
        decoded = false;
        int depth = frames.size();
        try {
            invoke(type, clinit, null, new Object[0]);
            states.put(type, State.DONE);
        } catch (Refusal | Thrown stopped) {
            while (frames.size() > depth) frames.pop();
            states.put(type, State.PARTIAL);
        } finally {
            initializers.add(clinit);
            if (decoded) decodingInitializers.add(type);
            decoded = savedDecoded; initializing--;
            if (outer) { total += steps; steps = savedSteps; limit = savedLimit; }
        }
    }

    private String staticOwner(String owner, String key) {
        for (String t = owner; t != null; ) {
            var node = nodes.get(t);
            if (node == null) return null;
            for (var f : node.fields) if ((f.access & ACC_STATIC) != 0 && key.length() == f.name.length() + f.desc.length() + 1 && key.startsWith(f.name) && key.endsWith(f.desc)) return t;
            for (String i : node.interfaces) { String found = staticOwner(i, key); if (found != null) return found; }
            t = node.superName;
        }
        return null;
    }
    private static Object zero(String desc) {
        return switch (desc.charAt(0)) { case 'J' -> 0L; case 'F' -> 0f; case 'D' -> 0d; case 'L', '[' -> null; default -> 0; };
    }
    private static MethodNode method(ClassNode node, String name, String desc) {
        for (var m : node.methods) if (m.name.equals(name) && m.desc.equals(desc)) return m;
        return null;
    }
    private Map.Entry<String,MethodNode> virtual(String type, String name, String desc) {
        for (String t = type; t != null && nodes.containsKey(t); t = nodes.get(t).superName) {
            var m = method(nodes.get(t), name, desc);
            if (m != null && (m.access & (ACC_ABSTRACT | ACC_STATIC)) == 0) return Map.entry(t, m);
        }
        for (String t = type; t != null && nodes.containsKey(t); t = nodes.get(t).superName) for (String i : nodes.get(t).interfaces) {
            var found = virtual(i, name, desc);
            if (found != null) return found;
        }
        return null;
    }
    private boolean subtype(String type, String target) {
        if (type.equals(target) || target.equals("java/lang/Object")) return true;
        var node = nodes.get(type);
        if (node == null) return jdkSubtype(type, target);
        if (node.superName != null && subtype(node.superName, target)) return true;
        for (String i : node.interfaces) if (subtype(i, target)) return true;
        return false;
    }
    private static boolean jdkSubtype(String type, String target) {
        try {
            var loader = ClassLoader.getPlatformClassLoader();
            return Class.forName(target.replace('/', '.'), false, loader).isAssignableFrom(Class.forName(type.replace('/', '.'), false, loader));
        } catch (ClassNotFoundException | LinkageError outside) { return false; }
    }

    // ------------------------------------------------------------------ execution

    private Object invoke(String owner, MethodNode method, Object receiver, Object[] args) {
        if (frames.size() > MAX_DEPTH) throw new Refusal("call depth");
        if ((method.access & ACC_NATIVE) != 0) throw new Refusal("native method " + owner + "." + method.name);
        if (method.instructions.size() == 0) throw new Refusal("no code: " + owner + "." + method.name);
        visited.add(method);
        if (initializing > 0) initializers.add(method);
        var locals = new Object[method.maxLocals + 2];
        int slot = 0;
        if ((method.access & ACC_STATIC) == 0) locals[slot++] = receiver;
        var types = Type.getArgumentTypes(method.desc);
        for (int i = 0; i < types.length; i++) { locals[slot] = args[i]; slot += types[i].getSize(); }
        frames.push(new Trace(owner, method.name));
        try { return execute(owner, method, locals); }
        finally { frames.pop(); }
    }

    private Code code(MethodNode method) {
        return code.computeIfAbsent(method, m -> {
            var insns = m.instructions.toArray(); var index = new IdentityHashMap<AbstractInsnNode,Integer>();
            for (int i = 0; i < insns.length; i++) index.put(insns[i], i);
            return new Code(insns, index);
        });
    }

    private Object execute(String owner, MethodNode method, Object[] locals) {
        var c = code(method); var stack = new ArrayList<Object>(); int pc = 0, depth = frames.size();
        while (true) {
            if (++steps > limit) throw new Refusal("step budget");
            if (pc >= c.insns().length) throw new Refusal("fell off the code");
            var insn = c.insns()[pc];
            int op = insn.getOpcode();
            if (op < 0) { pc++; continue; }
            try {
                if (op >= IRETURN && op <= RETURN) return op == RETURN ? null : pop(stack);
                Integer target = step(owner, insn, op, stack, locals, c);
                pc = target == null ? pc + 1 : target;
            } catch (Thrown thrown) {
                while (frames.size() > depth) frames.pop();
                Integer handler = handler(method, c, pc, typeOf(thrown.value));
                if (handler == null) throw thrown;
                stack.clear(); stack.add(thrown.value); pc = handler;
            }
        }
    }
    private Integer handler(MethodNode method, Code c, int pc, String type) {
        for (var block : method.tryCatchBlocks)
            if (pc >= c.index().get(block.start) && pc < c.index().get(block.end) && (block.type == null || subtype(type, block.type))) return c.index().get(block.handler);
        return null;
    }
    private static String typeOf(Object throwable) { return throwable instanceof Instance object ? object.type : ((JdkThrowable) throwable).type; }
    private Thrown raise(String type, String message) { return new Thrown(new JdkThrowable(type, message, trace())); }
    private List<Trace> trace() { return List.copyOf(frames); }

    /** One instruction; the index to continue at, or null for the next one. */
    private Integer step(String owner, AbstractInsnNode insn, int op, List<Object> stack, Object[] locals, Code c) {
        switch (insn) {
            case InsnNode plain -> {
                if (op == ATHROW) {
                    Object value = pop(stack);
                    if (value == null) throw raise("java/lang/NullPointerException", null);
                    throw new Thrown(value);
                }
                simple(op, stack);
            }
            case IntInsnNode i -> stack.add(op == NEWARRAY ? newArray(i.operand, intValue(pop(stack))) : (Object) i.operand);
            case LdcInsnNode ldc -> stack.add(constant(ldc.cst));
            case VarInsnNode var -> {
                if (op >= ILOAD && op <= ALOAD) stack.add(locals[var.var]);
                else if (op >= ISTORE && op <= ASTORE) locals[var.var] = pop(stack);
                else throw new Refusal("ret");
            }
            case IincInsnNode inc -> locals[inc.var] = intValue(locals[inc.var]) + inc.incr;
            case JumpInsnNode jump -> { if (branch(op, stack)) return c.index().get(jump.label); }
            case TableSwitchInsnNode table -> {
                int key = intValue(pop(stack));
                return c.index().get(key >= table.min && key <= table.max ? table.labels.get(key - table.min) : table.dflt);
            }
            case LookupSwitchInsnNode lookup -> {
                int at = lookup.keys.indexOf(intValue(pop(stack)));
                return c.index().get(at >= 0 ? lookup.labels.get(at) : lookup.dflt);
            }
            case FieldInsnNode field -> field(field, stack);
            case TypeInsnNode type -> type(type, stack);
            case MethodInsnNode call -> call(call, stack, locals);
            case InvokeDynamicInsnNode dynamic -> dynamic(owner, dynamic, stack);
            case MultiANewArrayInsnNode multi -> {
                int[] sizes = new int[multi.dims];
                for (int i = multi.dims - 1; i >= 0; i--) sizes[i] = intValue(pop(stack));
                stack.add(multi(multi.desc, sizes, 0));
            }
            default -> throw new Refusal("instruction " + op);
        }
        return null;
    }

    static Object constant(Object cst) {
        return switch (cst) {
            case String text -> text.intern(); case Integer i -> i; case Long l -> l; case Float f -> f; case Double d -> d;
            case Type t when t.getSort() == Type.METHOD -> new MethodTypeRef(t.getDescriptor());
            case Type t -> new ClassRef(t.getInternalName());
            case Handle h -> handle(h.getTag(), h.getOwner(), h.getName(), h.getDesc(), h.isInterface());
            default -> throw new Refusal("constant " + cst.getClass().getSimpleName());
        };
    }
    static MethodRef handle(int tag, String owner, String name, String desc, boolean itf) {
        String type = switch (tag) {
            case H_INVOKESTATIC -> desc;
            case H_GETSTATIC -> "()" + desc; case H_PUTSTATIC -> "(" + desc + ")V";
            case H_GETFIELD -> "(L" + owner + ";)" + desc; case H_PUTFIELD -> "(L" + owner + ";" + desc + ")V";
            case H_NEWINVOKESPECIAL -> desc.substring(0, desc.lastIndexOf(')') + 1) + "L" + owner + ";";
            default -> "(" + (owner.startsWith("[") ? owner : "L" + owner + ";") + desc.substring(1);
        };
        return new MethodRef(tag, owner, name, desc, itf, null, List.of(), type);
    }

    private void field(FieldInsnNode field, List<Object> stack) {
        String key = field.name + ":" + field.desc;
        switch (field.getOpcode()) {
            case GETSTATIC -> {
                if (field.name.equals("TYPE") && field.desc.equals("Ljava/lang/Class;") && PRIMITIVES.containsKey(field.owner)) { stack.add(new ClassRef(PRIMITIVES.get(field.owner))); return; }
                String declaring = staticOwner(field.owner, key);
                if (declaring == null) {
                    if (isJar(field.owner)) throw new Refusal("field " + field.owner + "." + field.name);
                    stack.add(PureJdk.field(field.owner, field.name)); return;
                }
                initialize(declaring);
                // An initializer reads what it wrote itself; anyone else is held to the rules of the class comment.
                stack.add(states.get(declaring) == State.RUNNING && statics.get(declaring).containsKey(key) && inInitializer(declaring)
                    ? statics.get(declaring).get(key) : trusted(declaring, key));
            }
            case PUTSTATIC -> {
                String declaring = staticOwner(field.owner, key);
                if (declaring == null) throw new Refusal("write to " + field.owner + "." + field.name);
                initialize(declaring);
                boolean initializer = inInitializer(declaring);
                if (initializer) initialized.add(field);
                else {
                    if (initializing > 0) throw new Refusal("an initializer writes a field of " + declaring);
                    for (var read : reads.getOrDefault(declaring + "." + key, List.of())) required.add(read.method());
                    for (var write : writes.getOrDefault(declaring + "." + key, List.of())) if (!initialized.contains(write.insn())) required.add(write.method());
                }
                statics.get(declaring).put(key, pop(stack));
            }
            case GETFIELD -> {
                Object object = pop(stack);
                if (object == null) throw raise("java/lang/NullPointerException", null);
                if (!(object instanceof Instance instance)) throw new Refusal("field of " + field.owner);
                stack.add(instance.fields.containsKey(key) ? instance.fields.get(key) : zero(field.desc));
            }
            default -> {
                Object value = pop(stack), object = pop(stack);
                if (object == null) throw raise("java/lang/NullPointerException", null);
                if (!(object instanceof Instance instance)) throw new Refusal("field of " + field.owner);
                instance.fields.put(key, value);
            }
        }
    }
    private boolean inInitializer(String type) {
        for (var frame : frames) if (frame.method().equals("<clinit>")) return frame.owner().equals(type);
        return false;
    }

    private void type(TypeInsnNode insn, List<Object> stack) {
        switch (insn.getOpcode()) {
            case NEW -> {
                if (++objects > MAX_OBJECTS) throw new Refusal("too many objects");
                if (isJar(insn.desc)) { initialize(insn.desc); stack.add(new Instance(insn.desc)); }
                else if (PureJdk.models(insn.desc) || insn.desc.startsWith("java/lang/invoke/") || insn.desc.equals("java/lang/Object") || throwable(insn.desc)) stack.add(new Uninitialized(insn.desc));
                else throw new Refusal("new " + insn.desc);
            }
            case ANEWARRAY -> {
                int length = size(intValue(pop(stack)));
                stack.add(new RefArray(insn.desc.startsWith("[") ? insn.desc : "L" + insn.desc + ";", new Object[length]));
            }
            case CHECKCAST -> {
                Object value = stack.getLast();
                if (value != null && !instance(value, insn.desc)) throw raise("java/lang/ClassCastException", null);
            }
            default -> { Object value = pop(stack); stack.add(value != null && instance(value, insn.desc) ? 1 : 0); }
        }
    }
    private static boolean throwable(String type) { return type.startsWith("java/") && jdkSubtype(type, "java/lang/Throwable"); }

    /** Whether a non-null value is an instance of {@code type}; refused when the model cannot tell. */
    private boolean instance(Object value, String type) {
        if (type.equals("java/lang/Object")) return true;
        return switch (value) {
            case Instance object -> subtype(object.type, type);
            case JdkThrowable error -> subtype(error.type, type);
            case RefArray array -> type.startsWith("[") && (type.length() > 2 && (array.component.equals(type.substring(1)) || type.equals("[Ljava/lang/Object;")
                || !array.component.startsWith("[") && type.startsWith("[L") && subtype(internal(array.component), internal(type.substring(1)))));
            case ClassRef c -> type.equals("java/lang/Class");
            case MethodRef m -> type.equals("java/lang/invoke/MethodHandle");
            case MethodTypeRef m -> type.equals("java/lang/invoke/MethodType");
            case LookupRef l -> type.equals("java/lang/invoke/MethodHandles$Lookup");
            case Site s -> type.startsWith("java/lang/invoke/") && type.endsWith("CallSite");
            case TraceArray t -> type.equals("[Ljava/lang/StackTraceElement;");
            case Trace t -> type.equals("java/lang/StackTraceElement");
            case Opaque o -> type.equals(o == Opaque.THREAD ? "java/lang/Thread" : "java/lang/ClassLoader");
            case Uninitialized u -> throw new Refusal("uninitialized object");
            default -> {
                Object real = value instanceof Box box ? box.value() : value;
                if (type.startsWith("[")) yield real.getClass().isArray() && real.getClass().descriptorString().equals(type);
                if (isJar(type)) yield false;
                try { yield Class.forName(type.replace('/', '.'), false, ClassLoader.getPlatformClassLoader()).isInstance(real); }
                catch (ClassNotFoundException outside) { yield false; }
            }
        };
    }
    private static String internal(String descriptor) { return descriptor.startsWith("L") ? descriptor.substring(1, descriptor.length() - 1) : descriptor; }

    // ------------------------------------------------------------------ calls

    private Object[] arguments(String desc, List<Object> stack) {
        var args = new Object[Type.getArgumentTypes(desc).length];
        for (int i = args.length - 1; i >= 0; i--) args[i] = pop(stack);
        return args;
    }
    private void push(List<Object> stack, Object value, String desc) { if (!desc.endsWith(")V")) stack.add(value); }

    private void call(MethodInsnNode call, List<Object> stack, Object[] locals) {
        // Signature-polymorphic calls carry the call site's own types.
        if (call.owner.equals("java/lang/invoke/MethodHandle") && (call.name.equals("invoke") || call.name.equals("invokeExact"))) {
            var args = arguments(call.desc, stack);
            if (!(pop(stack) instanceof MethodRef handle)) throw new Refusal("method handle");
            push(stack, invokeHandle(handle, args), call.desc); return;
        }
        var args = arguments(call.desc, stack);
        Object receiver = call.getOpcode() == INVOKESTATIC ? null : pop(stack);
        if (receiver instanceof Uninitialized fresh && call.name.equals("<init>")) {
            Object built = construct(call, fresh, args);
            stack.replaceAll(v -> v == fresh ? built : v);
            for (int i = 0; i < locals.length; i++) if (locals[i] == fresh) locals[i] = built;
            return;
        }
        push(stack, dispatch(call.getOpcode(), call.owner, call.name, call.desc, receiver, args), call.desc);
    }

    private Object dispatch(int op, String owner, String name, String desc, Object receiver, Object[] args) {
        if (op != INVOKESTATIC && receiver == null) throw raise("java/lang/NullPointerException", null);
        if (op == INVOKESTATIC && isJar(owner)) {
            for (String t = owner; t != null && isJar(t); t = nodes.get(t).superName) {
                var method = method(nodes.get(t), name, desc);
                if (method != null && (method.access & ACC_STATIC) != 0) { initialize(t); return invoke(t, method, null, args); }
            }
            throw new Refusal("missing " + owner + "." + name);
        }
        if (receiver instanceof Instance object) {
            Map.Entry<String,MethodNode> found;
            if (op == INVOKESPECIAL) {
                var direct = isJar(owner) ? method(nodes.get(owner), name, desc) : null;
                found = direct != null ? Map.entry(owner, direct) : name.equals("<init>") ? null : virtual(owner, name, desc);
            } else found = virtual(object.type, name, desc);
            if (found != null) return invoke(found.getKey(), found.getValue(), receiver, args);
            if (name.equals("<init>") && !isJar(owner) && (owner.equals("java/lang/Object") || throwable(owner))) {
                if (!owner.equals("java/lang/Object")) object.fields.put("$trace", new TraceArray(withoutConstructors(trace())));
                return null;
            }
            if (name.equals("getStackTrace") && object.fields.get("$trace") instanceof TraceArray trace) return trace;
            if (name.equals("fillInStackTrace")) return object;
            if (name.equals("getClass")) return new ClassRef(object.type);
            if (name.equals("equals")) return args[0] == object ? 1 : 0;
            throw new Refusal("call " + owner + "." + name + " on " + object.type);
        }
        Object model = models(owner, name, desc, receiver, args);
        if (model != NONE) return model;
        if (owner.startsWith("javax/crypto/") || owner.startsWith("java/security/") || owner.startsWith("java/util/Base64") && name.equals("decode")) decoded |= !owner.startsWith("java/util/Base64");
        try { return PureJdk.call(owner, name, desc, receiver, args); }
        catch (Refusal refusal) { throw refusal; }
        catch (Exception thrown) { throw raise(thrown.getClass().getName().replace('.', '/'), thrown.getMessage()); }
        catch (Throwable error) { throw new Refusal("call failed: " + error.getClass().getSimpleName()); }
    }
    private static List<Trace> withoutConstructors(List<Trace> trace) {
        int from = 0;
        while (from < trace.size() - 1 && trace.get(from).method().equals("<init>")) from++;
        return trace.subList(from, trace.size());
    }

    private static final Object NONE = new Object();
    private static final Map<String,String> PRIMITIVES = Map.of("java/lang/Boolean", "Z", "java/lang/Byte", "B", "java/lang/Character", "C",
        "java/lang/Short", "S", "java/lang/Integer", "I", "java/lang/Long", "J", "java/lang/Float", "F", "java/lang/Double", "D", "java/lang/Void", "V");

    private Object construct(MethodInsnNode call, Uninitialized fresh, Object[] args) {
        String type = fresh.type;
        if (type.equals("java/lang/Object")) return new Instance("java/lang/Object");
        if (throwable(type)) return new JdkThrowable(type, args.length > 0 && args[0] instanceof String text ? text : null, trace());
        if (type.startsWith("java/lang/invoke/") && type.endsWith("CallSite")) {
            if (args[0] instanceof MethodRef target) return new Site(target, target.type());
            if (args[0] instanceof MethodTypeRef t && !type.contains("Constant")) return new Site(null, t.desc());
            throw new Refusal("call site");
        }
        if (type.startsWith("javax/crypto/")) decoded = true;
        try {
            Object value = PureJdk.call(type, "<init>", call.desc, null, args);
            return value;
        } catch (Refusal refusal) { throw refusal; }
        catch (Exception thrown) { throw raise(thrown.getClass().getName().replace('.', '/'), thrown.getMessage()); }
        catch (Throwable error) { throw new Refusal("constructor failed: " + error.getClass().getSimpleName()); }
    }

    /** Reflection, stack traces, method handles and array operations on this interpreter's own values. */
    private Object models(String owner, String name, String desc, Object receiver, Object[] args) {
        if (name.equals("clone") && desc.startsWith("()") && receiver != null) return copy(receiver);
        if (name.equals("getClass") && desc.equals("()Ljava/lang/Class;")) {
            if (receiver instanceof String) return new ClassRef("java/lang/String");
            throw new Refusal("getClass");
        }
        switch (owner) {
            case "java/lang/System" -> {
                if (!name.equals("arraycopy")) throw new Refusal("call System." + name);
                Object from = plain(args[0]), to = plain(args[2]);
                try { System.arraycopy(from, intValue(args[1]), to, intValue(args[3]), intValue(args[4])); }
                catch (IndexOutOfBoundsException | ArrayStoreException | NullPointerException error) { throw raise(error.getClass().getName().replace('.', '/'), null); }
                steps += Math.max(0, intValue(args[4])) / 8;
                return null;
            }
            case "java/lang/Thread" -> {
                if (name.equals("currentThread")) return Opaque.THREAD;
                if (name.equals("getStackTrace")) {
                    var known = new ArrayList<Trace>(); known.add(new Trace("java/lang/Thread", "getStackTrace")); known.addAll(frames);
                    return new TraceArray(known);
                }
                if (name.equals("getContextClassLoader")) return Opaque.LOADER;
                throw new Refusal("call Thread." + name);
            }
            case "java/lang/StackTraceElement" -> {
                var trace = (Trace) receiver;
                return switch (name) {
                    case "getClassName" -> trace.owner().replace('/', '.'); case "getMethodName" -> trace.method();
                    default -> throw new Refusal("call StackTraceElement." + name);
                };
            }
            case "java/lang/Class" -> { return classCall(name, desc, receiver, args); }
            case "java/lang/invoke/MethodHandles" -> {
                return switch (name) {
                    case "lookup" -> new LookupRef(frames.peek().owner());
                    case "constant" -> new MethodRef(0, "", "", "", false, args[1], List.of(), "()" + descriptor(args[0]));
                    case "insertArguments" -> insert((MethodRef) nonNull(args[0]), intValue(args[1]), ((RefArray) nonNull(args[2])).values);
                    case "dropArguments" -> throw new Refusal("dropArguments");
                    default -> throw new Refusal("call MethodHandles." + name);
                };
            }
            case "java/lang/invoke/MethodHandles$Lookup" -> { return lookup((LookupRef) receiver, name, args); }
            case "java/lang/invoke/MethodType" -> { return methodType(name, desc, receiver, args); }
            case "java/lang/invoke/MethodHandle" -> {
                var handle = (MethodRef) receiver;
                return switch (name) {
                    case "asType" -> handle.as(((MethodTypeRef) nonNull(args[0])).desc());
                    case "type" -> new MethodTypeRef(handle.type());
                    case "bindTo" -> insert(handle, 0, new Object[] {args[0]});
                    case "asFixedArity" -> handle;
                    case "invokeWithArguments" -> invokeHandle(handle, args[0] instanceof RefArray array ? array.values : ((List<?>) nonNull(args[0])).toArray());
                    default -> throw new Refusal("call MethodHandle." + name);
                };
            }
            case "java/lang/invoke/MutableCallSite", "java/lang/invoke/VolatileCallSite", "java/lang/invoke/ConstantCallSite", "java/lang/invoke/CallSite" -> {
                var site = (Site) receiver;
                return switch (name) {
                    case "setTarget" -> { site.target = (MethodRef) nonNull(args[0]); yield null; }
                    case "getTarget" -> site.target; case "type" -> new MethodTypeRef(site.type);
                    default -> throw new Refusal("call CallSite." + name);
                };
            }
            case "java/util/Arrays" -> {
                if (args.length > 0 && args[0] instanceof RefArray array) {
                    if (name.equals("copyOf") && args.length == 2) return new RefArray(array.component, Arrays.copyOf(array.values, size(intValue(args[1]))));
                    if (name.equals("copyOfRange") && args.length == 3) return new RefArray(array.component, Arrays.copyOfRange(array.values, intValue(args[1]), size(intValue(args[2]))));
                    throw new Refusal("call Arrays." + name + " on objects");
                }
            }
            default -> { }
        }
        if (receiver instanceof JdkThrowable error) return switch (name) {
            case "getMessage", "getLocalizedMessage" -> error.message; case "getStackTrace" -> new TraceArray(error.trace);
            case "fillInStackTrace" -> error; case "addSuppressed", "printStackTrace" -> null; case "getCause" -> throw new Refusal("exception cause");
            default -> throw new Refusal("call " + owner + "." + name);
        };
        if (receiver instanceof Opaque || receiver instanceof MethodRef || receiver instanceof ClassRef || receiver instanceof TraceArray)
            throw new Refusal("call " + owner + "." + name);
        return NONE;
    }
    private static Object plain(Object array) { return array instanceof RefArray refs ? refs.values : nonNull(array); }
    private static Object nonNull(Object value) { if (value == null) throw new Refusal("null"); return value; }

    private Object classCall(String name, String desc, Object receiver, Object[] args) {
        if (name.equals("forName")) {
            String type = ((String) nonNull(args[0])).replace('.', '/');
            if (type.startsWith("[")) return new ClassRef(type);
            if (!isJar(type) && !(type.startsWith("java/") || type.startsWith("javax/"))) throw new Refusal("class outside the jar: " + type);
            return new ClassRef(type);
        }
        String type = ((ClassRef) receiver).name();
        return switch (name) {
            case "getName" -> type.length() == 1 ? Type.getType(type).getClassName() : type.replace('/', '.');
            case "getClassLoader" -> Opaque.LOADER;
            case "isInterface" -> isJar(type) ? (nodes.get(type).access & ACC_INTERFACE) != 0 ? 1 : 0 : refuse("isInterface");
            case "getSuperclass" -> isJar(type) && nodes.get(type).superName != null && (nodes.get(type).access & ACC_INTERFACE) == 0 ? new ClassRef(nodes.get(type).superName) : refuse("getSuperclass");
            case "equals" -> receiver.equals(args[0]) ? 1 : 0;
            case "desiredAssertionStatus" -> 0;
            default -> refuse("call Class." + name + desc);
        };
    }
    private static Object refuse(String why) { throw new Refusal(why); }
    private static String descriptor(Object type) {
        String name = ((ClassRef) nonNull(type)).name();
        return name.length() == 1 || name.startsWith("[") ? name : "L" + name + ";";
    }
    private static ClassRef reference(Type type) { return new ClassRef(type.getSort() < Type.ARRAY ? type.getDescriptor() : type.getInternalName()); }

    private Object methodType(String name, String desc, Object receiver, Object[] args) {
        if (receiver == null) {
            switch (name) {
                case "fromMethodDescriptorString" -> {
                    String text = (String) nonNull(args[0]);
                    try { Type.getArgumentTypes(text); Type.getReturnType(text); } catch (RuntimeException invalid) { throw raise("java/lang/IllegalArgumentException", null); }
                    return new MethodTypeRef(text);
                }
                case "methodType" -> {
                    var parameters = new StringBuilder("(");
                    for (int i = 1; i < args.length; i++) {
                        if (args[i] instanceof RefArray array) for (Object p : array.values) parameters.append(descriptor(p));
                        else if (args[i] instanceof MethodTypeRef t) parameters.append(t.desc(), 1, t.desc().indexOf(')'));
                        else parameters.append(descriptor(args[i]));
                    }
                    return new MethodTypeRef(parameters.append(')').append(descriptor(args[0])).toString());
                }
                default -> throw new Refusal("call MethodType." + name);
            }
        }
        String type = ((MethodTypeRef) receiver).desc(); var parameters = Type.getArgumentTypes(type);
        return switch (name) {
            case "toMethodDescriptorString", "descriptorString" -> type;
            case "returnType" -> reference(Type.getReturnType(type)); case "parameterCount" -> parameters.length;
            case "parameterType" -> { int i = intValue(args[0]); if (i < 0 || i >= parameters.length) throw raise("java/lang/IndexOutOfBoundsException", null); yield reference(parameters[i]); }
            case "parameterArray" -> new RefArray("Ljava/lang/Class;", Arrays.stream(parameters).map(Machine::reference).toArray());
            case "changeReturnType" -> new MethodTypeRef(type.substring(0, type.lastIndexOf(')') + 1) + descriptor(args[0]));
            case "dropParameterTypes" -> {
                int from = intValue(args[0]), to = intValue(args[1]); var kept = new StringBuilder("(");
                for (int i = 0; i < parameters.length; i++) if (i < from || i >= to) kept.append(parameters[i].getDescriptor());
                yield new MethodTypeRef(kept.append(')').append(Type.getReturnType(type).getDescriptor()).toString());
            }
            default -> throw new Refusal("call MethodType." + name);
        };
    }

    private Object lookup(LookupRef lookup, String name, Object[] args) {
        if (name.equals("lookupClass")) return new ClassRef(lookup.owner());
        if (name.equals("in")) return new LookupRef(((ClassRef) nonNull(args[0])).name());
        int tag = switch (name) {
            case "findStatic" -> H_INVOKESTATIC; case "findVirtual" -> H_INVOKEVIRTUAL; case "findSpecial" -> H_INVOKESPECIAL; case "findConstructor" -> H_NEWINVOKESPECIAL;
            case "findGetter" -> H_GETFIELD; case "findSetter" -> H_PUTFIELD; case "findStaticGetter" -> H_GETSTATIC; case "findStaticSetter" -> H_PUTSTATIC;
            default -> throw new Refusal("call Lookup." + name);
        };
        String owner = ((ClassRef) nonNull(args[0])).name();
        if (tag == H_NEWINVOKESPECIAL) return find(tag, owner, "<init>", ((MethodTypeRef) nonNull(args[1])).desc());
        String member = (String) nonNull(args[1]);
        return find(tag, owner, member, tag <= H_PUTSTATIC ? descriptor(args[2]) : ((MethodTypeRef) nonNull(args[2])).desc());
    }
    /** The member a lookup finds, or the exception it throws; refused for one that cannot be checked. */
    private MethodRef find(int tag, String owner, String name, String desc) {
        boolean itf = false, field = tag <= H_PUTSTATIC;
        if (isJar(owner)) {
            itf = (nodes.get(owner).access & ACC_INTERFACE) != 0;
            boolean needStatic = tag == H_INVOKESTATIC || tag == H_GETSTATIC || tag == H_PUTSTATIC;
            Boolean isStatic = declared(owner, name, desc, field, new HashSet<>());
            if (isStatic == null || isStatic != needStatic) throw raise(field ? "java/lang/NoSuchFieldException" : "java/lang/NoSuchMethodException", null);
        } else if (!owner.startsWith("[")) {
            if (!owner.startsWith("java/") && !owner.startsWith("javax/")) throw new Refusal("member outside the jar");
            itf = jdkMember(tag, owner, name, desc);
        }
        if (itf && tag == H_INVOKEVIRTUAL) tag = H_INVOKEINTERFACE;
        return handle(tag, owner, name, desc, itf);
    }
    private Boolean declared(String owner, String name, String desc, boolean field, Set<String> seen) {
        var node = nodes.get(owner);
        if (node == null || !seen.add(owner)) return node == null && !owner.equals("java/lang/Object") ? refusedLookup(owner) : null;
        if (field) { for (var f : node.fields) if (f.name.equals(name) && f.desc.equals(desc)) return (f.access & ACC_STATIC) != 0; }
        else { var m = method(node, name, desc); if (m != null) return (m.access & ACC_STATIC) != 0; }
        if (name.equals("<init>")) return null;
        if (node.superName != null) { Boolean found = declared(node.superName, name, desc, field, seen); if (found != null) return found; }
        for (String i : node.interfaces) { Boolean found = declared(i, name, desc, field, seen); if (found != null) return found; }
        return null;
    }
    private static Boolean refusedLookup(String owner) { throw new Refusal("inherited from " + owner); }
    /** Checks a JDK member by reflection on the platform's classes (loaded, never initialized); whether its class is an interface. */
    private boolean jdkMember(int tag, String owner, String name, String desc) {
        try {
            var type = Class.forName(owner.replace('/', '.'), false, ClassLoader.getPlatformClassLoader());
            boolean found = false;
            for (var t = type; t != null && !found; t = t.getSuperclass()) {
                if (tag <= H_PUTSTATIC) { for (var f : t.getDeclaredFields()) found |= f.getName().equals(name) && Type.getDescriptor(f.getType()).equals(desc); }
                else if (name.equals("<init>")) { for (var k : type.getDeclaredConstructors()) found |= Type.getConstructorDescriptor(k).equals(desc); }
                else for (var m : t.getDeclaredMethods()) found |= m.getName().equals(name) && Type.getMethodDescriptor(m).equals(desc);
            }
            if (!found) for (var m : tag <= H_PUTSTATIC ? new java.lang.reflect.Method[0] : type.getMethods()) found |= m.getName().equals(name) && Type.getMethodDescriptor(m).equals(desc);
            if (!found) throw raise(tag <= H_PUTSTATIC ? "java/lang/NoSuchFieldException" : "java/lang/NoSuchMethodException", null);
            return type.isInterface();
        } catch (ClassNotFoundException | LinkageError missing) { throw new Refusal("class " + owner); }
    }

    private static MethodRef insert(MethodRef handle, int at, Object[] values) {
        if (at != 0) throw new Refusal("insertArguments at " + at);
        var types = Type.getArgumentTypes(handle.type());
        if (values.length > types.length) throw new Refusal("insertArguments");
        var bound = new ArrayList<>(handle.bound());
        for (int i = 0; i < values.length; i++) bound.add(types[i].getSort() < Type.ARRAY && values[i] instanceof Box box ? PureJdk.fromJava(box.value(), int.class) : values[i]);
        var rest = new StringBuilder("(");
        for (int i = values.length; i < types.length; i++) rest.append(types[i].getDescriptor());
        return new MethodRef(handle.tag(), handle.owner(), handle.name(), handle.desc(), handle.itf(), handle.constant(), List.copyOf(bound),
            rest.append(')').append(Type.getReturnType(handle.type()).getDescriptor()).toString());
    }

    private Object invokeHandle(MethodRef handle, Object[] given) {
        if (handle.tag() == 0) return handle.constant();
        if (handle.bound().contains(null)) throw new Refusal("null bound argument");
        var args = new ArrayList<>(handle.bound()); args.addAll(Arrays.asList(given));
        Object receiver = null;
        if (handle.tag() == H_INVOKEVIRTUAL || handle.tag() == H_INVOKEINTERFACE || handle.tag() == H_INVOKESPECIAL) receiver = args.removeFirst();
        else if (handle.tag() != H_INVOKESTATIC) throw new Refusal("field or constructor handle");
        var types = Type.getArgumentTypes(handle.desc());
        if (types.length != args.size()) throw new Refusal("method handle arguments");
        for (int i = 0; i < types.length; i++) {
            Object value = args.get(i); boolean primitive = types[i].getSort() < Type.ARRAY;
            if (primitive && value instanceof Box box) args.set(i, PureJdk.fromJava(box.value(), int.class));
            else if (!primitive) args.set(i, box(value));
        }
        int op = switch (handle.tag()) { case H_INVOKESTATIC -> INVOKESTATIC; case H_INVOKESPECIAL -> INVOKESPECIAL; default -> INVOKEVIRTUAL; };
        return dispatch(op, handle.owner(), handle.name(), handle.desc(), receiver, args.toArray());
    }

    private void dynamic(String owner, InvokeDynamicInsnNode site, List<Object> stack) {
        var args = arguments(site.desc, stack);
        if (site.bsm.getOwner().equals("java/lang/invoke/StringConcatFactory")) {
            var out = new StringBuilder(); int next = 0; var types = Type.getArgumentTypes(site.desc);
            String recipe = site.name.equals("makeConcat") || site.bsmArgs.length == 0 ? "\u0001".repeat(args.length) : (String) site.bsmArgs[0]; int constants = 1;
            for (char ch : recipe.toCharArray()) {
                if (ch == 1) { out.append(text(args[next], types[next])); next++; }
                else if (ch == 2) out.append(site.bsmArgs[constants++]);
                else out.append(ch);
            }
            stack.add(out.toString()); return;
        }
        push(stack, invokeHandle(link(owner, site), args), site.desc);
    }
    private static String text(Object value, Type type) {
        return switch (type.getSort()) {
            case Type.CHAR -> String.valueOf((char) intValue(value)); case Type.BOOLEAN -> String.valueOf(intValue(value) != 0);
            case Type.OBJECT, Type.ARRAY -> {
                if (value == null || value instanceof String) yield String.valueOf(value);
                if (value instanceof Box box) yield String.valueOf(box.value());
                throw new Refusal("text of an object");
            }
            default -> String.valueOf(value);
        };
    }

    // ------------------------------------------------------------------ values

    private static Object pop(List<Object> stack) {
        if (stack.isEmpty()) throw new Refusal("empty stack");
        return stack.removeLast();
    }
    static int intValue(Object value) {
        if (value instanceof Integer i) return i;
        throw new Refusal("not an int");
    }
    private static boolean wide(Object value) { return value instanceof Long || value instanceof Double; }
    private int size(int length) {
        if (length < 0) throw raise("java/lang/NegativeArraySizeException", null);
        if (length > PureJdk.MAX_SIZE) throw new Refusal("array size");
        steps += length / 8;
        return length;
    }
    private Object newArray(int kind, int length) {
        size(length);
        return switch (kind) {
            case T_INT -> new int[length]; case T_CHAR -> new char[length]; case T_BYTE -> new byte[length]; case T_BOOLEAN -> new boolean[length];
            case T_SHORT -> new short[length]; case T_LONG -> new long[length]; case T_FLOAT -> new float[length]; case T_DOUBLE -> new double[length];
            default -> throw new Refusal("array kind");
        };
    }
    private Object multi(String desc, int[] sizes, int at) {
        String component = desc.substring(1);
        if (component.length() == 1) return newArray(switch (component.charAt(0)) { case 'I' -> T_INT; case 'C' -> T_CHAR; case 'B' -> T_BYTE; case 'Z' -> T_BOOLEAN;
            case 'S' -> T_SHORT; case 'J' -> T_LONG; case 'F' -> T_FLOAT; default -> T_DOUBLE; }, sizes[at]);
        var array = new RefArray(component, new Object[size(sizes[at])]);
        if (at + 1 < sizes.length) for (int i = 0; i < array.values.length; i++) array.values[i] = multi(component, sizes, at + 1);
        return array;
    }
    private static Object copy(Object value) {
        return switch (value) {
            case int[] a -> a.clone(); case long[] a -> a.clone(); case byte[] a -> a.clone(); case char[] a -> a.clone(); case short[] a -> a.clone();
            case boolean[] a -> a.clone(); case float[] a -> a.clone(); case double[] a -> a.clone(); case RefArray a -> new RefArray(a.component, a.values.clone());
            default -> throw new Refusal("clone");
        };
    }

    private boolean branch(int op, List<Object> stack) {
        switch (op) {
            case GOTO -> { return true; }
            case IFNULL -> { return pop(stack) == null; }
            case IFNONNULL -> { return pop(stack) != null; }
            case IF_ACMPEQ, IF_ACMPNE -> {
                Object b = pop(stack), a = pop(stack);
                if (a instanceof Box || b instanceof Box) throw new Refusal("identity of boxed values");
                // Class, lookup and type constants are one object per class in the JVM: equal models are the same object.
                boolean same = a == b || a instanceof ClassRef && a.equals(b);
                return same == (op == IF_ACMPEQ);
            }
            case IFEQ, IFNE, IFLT, IFGE, IFGT, IFLE -> { return Interpret.compare(op, intValue(pop(stack)), 0); }
            case IF_ICMPEQ, IF_ICMPNE, IF_ICMPLT, IF_ICMPGE, IF_ICMPGT, IF_ICMPLE -> { int b = intValue(pop(stack)); return Interpret.compare(op, intValue(pop(stack)), b); }
            default -> throw new Refusal("jump " + op);
        }
    }

    /** A primitive two-operand instruction on constants; null when {@code op} is none, or it would divide by zero. */
    static Object binary(int op, Object a, Object b) {
        if (a instanceof Integer x && b instanceof Integer y && op >= IADD && op <= LXOR) return Interpret.binaryInt(op, x, y);
        if (a instanceof Long x && b instanceof Integer y) return switch (op) { case LSHL -> x << y; case LSHR -> x >> y; case LUSHR -> x >>> y; default -> null; };
        if (a instanceof Long x && b instanceof Long y) return switch (op) {
            case LADD -> x + y; case LSUB -> x - y; case LMUL -> x * y; case LDIV -> y == 0 ? null : x / y; case LREM -> y == 0 ? null : x % y;
            case LAND -> x & y; case LOR -> x | y; case LXOR -> x ^ y; case LCMP -> Long.compare(x, y); default -> null;
        };
        if (a instanceof Float x && b instanceof Float y) return switch (op) {
            case FADD -> x + y; case FSUB -> x - y; case FMUL -> x * y; case FDIV -> x / y; case FREM -> x % y;
            case FCMPL -> x > y ? 1 : x.floatValue() == y ? 0 : -1; case FCMPG -> x < y ? -1 : x.floatValue() == y ? 0 : 1; default -> null;
        };
        if (a instanceof Double x && b instanceof Double y) return switch (op) {
            case DADD -> x + y; case DSUB -> x - y; case DMUL -> x * y; case DDIV -> x / y; case DREM -> x % y;
            case DCMPL -> x > y ? 1 : x.doubleValue() == y ? 0 : -1; case DCMPG -> x < y ? -1 : x.doubleValue() == y ? 0 : 1; default -> null;
        };
        return null;
    }
    /** A primitive one-operand instruction on a constant; null when {@code op} is none. */
    static Object unary(int op, Object v) {
        return switch (v) {
            case Integer i -> switch (op) { case I2L -> (Object) (long) i; case I2F -> (float) i; case I2D -> (double) i; default -> Interpret.unaryInt(op, i); };
            case Long l -> switch (op) { case LNEG -> (Object) (-l); case L2I -> (int) (long) l; case L2F -> (float) l; case L2D -> (double) l; default -> null; };
            case Float f -> switch (op) { case FNEG -> (Object) (-f); case F2I -> (int) (float) f; case F2L -> (long) (float) f; case F2D -> (double) f; default -> null; };
            case Double d -> switch (op) { case DNEG -> (Object) (-d); case D2I -> (int) (double) d; case D2L -> (long) (double) d; case D2F -> (float) (double) d; default -> null; };
            case null, default -> null;
        };
    }

    private void simple(int op, List<Object> stack) {
        switch (op) {
            case NOP -> { }
            case ACONST_NULL -> stack.add(null);
            case ICONST_M1, ICONST_0, ICONST_1, ICONST_2, ICONST_3, ICONST_4, ICONST_5 -> stack.add(op - ICONST_0);
            case LCONST_0, LCONST_1 -> stack.add((long) (op - LCONST_0));
            case FCONST_0, FCONST_1, FCONST_2 -> stack.add((float) (op - FCONST_0));
            case DCONST_0, DCONST_1 -> stack.add((double) (op - DCONST_0));
            case MONITORENTER, MONITOREXIT, POP -> pop(stack);
            case POP2 -> { if (!wide(pop(stack))) pop(stack); }
            case DUP -> stack.add(stack.getLast());
            case DUP_X1 -> { Object a = pop(stack), b = pop(stack); stack.add(a); stack.add(b); stack.add(a); }
            case DUP_X2 -> { Object a = pop(stack), b = pop(stack); if (wide(b)) { stack.add(a); stack.add(b); stack.add(a); } else { Object c = pop(stack); stack.add(a); stack.add(c); stack.add(b); stack.add(a); } }
            case DUP2 -> { Object a = pop(stack); if (wide(a)) { stack.add(a); stack.add(a); } else { Object b = pop(stack); stack.add(b); stack.add(a); stack.add(b); stack.add(a); } }
            case DUP2_X1 -> {
                Object a = pop(stack), b = pop(stack);
                if (wide(a)) { stack.add(a); stack.add(b); stack.add(a); }
                else { Object c = pop(stack); stack.add(b); stack.add(a); stack.add(c); stack.add(b); stack.add(a); }
            }
            case SWAP -> { Object a = pop(stack), b = pop(stack); stack.add(a); stack.add(b); }
            case ARRAYLENGTH -> {
                Object array = pop(stack);
                if (array == null) throw raise("java/lang/NullPointerException", null);
                if (array instanceof TraceArray) throw new Refusal("stack depth");
                stack.add(array instanceof RefArray refs ? refs.values.length : java.lang.reflect.Array.getLength(array));
            }
            case IALOAD, LALOAD, FALOAD, DALOAD, AALOAD, BALOAD, CALOAD, SALOAD -> { int i = intValue(pop(stack)); stack.add(load(pop(stack), i)); }
            case IASTORE, LASTORE, FASTORE, DASTORE, AASTORE, BASTORE, CASTORE, SASTORE -> { Object value = pop(stack); int i = intValue(pop(stack)); store(pop(stack), i, value); }
            default -> {
                if (op == IXOR || op == LXOR) decoded = true;
                Object top = pop(stack), result = unary(op, top);
                if (result == null) {
                    Object below = pop(stack);
                    if ((op == IDIV || op == IREM) && Integer.valueOf(0).equals(top) || (op == LDIV || op == LREM) && Long.valueOf(0).equals(top)) throw raise("java/lang/ArithmeticException", "/ by zero");
                    result = binary(op, below, top);
                }
                if (result == null) throw new Refusal("opcode " + op);
                stack.add(result);
            }
        }
    }
    Object load(Object array, int i) {
        if (array == null) throw raise("java/lang/NullPointerException", null);
        if (array instanceof TraceArray trace) { if (i < 0 || i >= trace.known().size()) throw new Refusal("a caller that is not known"); return trace.known().get(i); }
        try {
            return switch (array) {
                case int[] a -> a[i]; case long[] a -> a[i]; case float[] a -> a[i]; case double[] a -> a[i]; case byte[] a -> (int) a[i];
                case char[] a -> (int) a[i]; case short[] a -> (int) a[i]; case boolean[] a -> a[i] ? 1 : 0; case RefArray a -> a.values[i];
                default -> throw new Refusal("array load");
            };
        } catch (ArrayIndexOutOfBoundsException outside) { throw raise("java/lang/ArrayIndexOutOfBoundsException", outside.getMessage()); }
    }
    private void store(Object array, int i, Object value) {
        if (array == null) throw raise("java/lang/NullPointerException", null);
        try {
            switch (array) {
                case int[] a -> a[i] = intValue(value); case byte[] a -> a[i] = (byte) intValue(value); case char[] a -> a[i] = (char) intValue(value);
                case short[] a -> a[i] = (short) intValue(value); case boolean[] a -> a[i] = (intValue(value) & 1) != 0;
                case long[] a when value instanceof Long l -> a[i] = l; case float[] a when value instanceof Float f -> a[i] = f; case double[] a when value instanceof Double d -> a[i] = d;
                case RefArray a -> {
                    if (value != null && !instance(value, a.component.startsWith("L") ? internal(a.component) : a.component)) throw raise("java/lang/ArrayStoreException", null);
                    a.values[i] = value;
                }
                default -> throw new Refusal("array store");
            }
        } catch (ArrayIndexOutOfBoundsException outside) { throw raise("java/lang/ArrayIndexOutOfBoundsException", outside.getMessage()); }
    }
}
