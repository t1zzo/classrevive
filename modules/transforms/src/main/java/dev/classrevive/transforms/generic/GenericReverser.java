package dev.classrevive.transforms.generic;

import dev.classrevive.transforms.IntegerConstantPass;
import dev.classrevive.transforms.TransformResult;
import dev.classrevive.transforms.generic.Machine.MethodRef;
import dev.classrevive.transforms.generic.Machine.Refusal;
import dev.classrevive.transforms.skid.Hierarchy;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.analysis.*;
import java.util.*;

/**
 * Undoes value and call obfuscation over a whole jar without knowing the obfuscator. It looks for the shape every such
 * tool must leave in the bytecode, a decoder applied to constants, and replaces it with what {@link Machine} proves the
 * decoder gives (target code is never loaded or run):
 *
 * <ul>
 * <li><b>strings and numbers</b>: a static call on constants, a read of a table its class initializer decoded, and the
 * arithmetic around them become the constant. Decoders keyed by the calling class and method (a stack trace) are answered
 * from the call's own position;</li>
 * <li><b>hidden calls</b>: an {@code invokedynamic} whose bootstrap is a method of the jar becomes the call, field access or
 * constant its call site links to.</li>
 * </ul>
 *
 * <p>A decoder in ordinary code (a case conversion that XORs, a hash) must not be folded: see {@link #evident}. Decoders
 * left without any use are removed. A changed method must pass ASM's {@link BasicVerifier} or it is restored.
 */
public final class GenericReverser implements Opcodes {
    public static final String ID = "generic";
    private static final String SUMS = "literal sums in ";
    private static final int MAX_ROUNDS = 4, MIN_SITES = 3, MAX_STRING_BYTES = 65_535;
    /** Language runtimes whose bootstrap methods may be bundled in a jar: their call sites are the program's own. */
    private static final List<String> RUNTIMES = List.of("org/codehaus/groovy/", "org/apache/groovy/", "groovy/", "scala/", "kotlin/", "clojure/", "org/jruby/", "java/", "javax/");

    public record Report(Map<String,Integer> counts, List<String> refused) {
        public Report { counts = Collections.unmodifiableMap(new LinkedHashMap<>(counts)); refused = List.copyOf(refused); }
        public int count(String name) { return counts.getOrDefault(name, 0); }
        @Override public String toString() {
            var out = new StringBuilder("Generic reversal (no obfuscator assumed):");
            counts.forEach((name, value) -> out.append(System.lineSeparator()).append("  ").append(name).append(": ").append(value));
            if (!refused.isEmpty()) out.append(System.lineSeparator()).append("  left unchanged (reason, sites): ").append(refused);
            return out.append(System.lineSeparator()).append("  assumptions: static fields are written only by the jar's bytecode; no code compares a decoded string by identity").toString();
        }
    }
    public record Result(Map<String,byte[]> entries, Report report, List<TransformResult.Change> changes) {}

    /**
     * A constant on the simulated stack: the instructions {@code first..last} push {@code value}. {@code sites}: the decoder
     * uses folded into it; {@code table}: an array read from a static field; {@code element}: a number that came out of one.
     */
    private record Item(Object value, AbstractInsnNode first, AbstractInsnNode last, List<String> sites, FieldInsnNode table, boolean element) {
        Item(Object value, AbstractInsnNode first, AbstractInsnNode last, List<String> sites, FieldInsnNode table) { this(value, first, last, sites, table, false); }
    }
    /** One decoder use found by the survey: the constants it was given and what came out. */
    private record Sample(List<Object> args, Object value) {}
    private static final class Decoder { final List<Sample> samples = new ArrayList<>(); boolean decoded; Boolean evident; }

    private final Map<String,ClassNode> nodes = new LinkedHashMap<>();
    private final Map<String,Decoder> decoders = new LinkedHashMap<>();
    private final Map<String,Integer> refusals = new TreeMap<>();
    private final Set<String> originallyUsed = new HashSet<>();
    /** Jar methods the kept evaluations followed: decoders, bootstraps and what they call. */
    private final Set<String> helpers = new HashSet<>();
    private Machine machine;
    private int strings, numbers, calls, constants;

    /** {@code entries}: jar entry name to bytes; only {@code .class} entries are read, others are returned as they are. */
    public Result apply(Map<String,byte[]> entries, int maxChanges) {
        var entryOf = new HashMap<String,String>(); var models = new ArrayList<ClassNode>();
        for (var entry : entries.entrySet()) {
            if (!entry.getKey().endsWith(".class")) continue;
            try {
                var node = read(entry.getValue());
                if (nodes.putIfAbsent(node.name, node) == null) { entryOf.put(entry.getKey(), node.name); models.add(read(entry.getValue())); }
            } catch (RuntimeException unreadable) { /* left as it is */ }
        }
        var changes = new ArrayList<TransformResult.Change>();
        onLargeStack(() -> run(models, maxChanges, changes));
        int removed = changes.isEmpty() ? 0 : removeUnused(changes);

        var changed = new HashSet<String>(); changes.forEach(change -> changed.add(change.className()));
        var output = new LinkedHashMap<String,byte[]>(); var hierarchy = new Hierarchy(nodes); int writeFailures = 0;
        for (var entry : entries.entrySet()) {
            String internal = entryOf.get(entry.getKey()); byte[] bytes = entry.getValue();
            if (internal != null && changed.contains(internal)) {
                var node = nodes.get(internal);
                try {
                    var writer = hierarchy.writer((node.version & 0xFFFF) >= V1_6 ? ClassWriter.COMPUTE_FRAMES : ClassWriter.COMPUTE_MAXS);
                    node.accept(writer); bytes = writer.toByteArray();
                } catch (RuntimeException error) {
                    writeFailures++; refuse(Hierarchy.failure(internal, error));
                    changes.removeIf(change -> change.className().equals(internal));
                }
            }
            output.put(entry.getKey(), bytes);
        }
        var counts = new LinkedHashMap<String,Integer>();
        counts.put("classes", nodes.size()); counts.put("strings decrypted", strings); counts.put("numbers decrypted", numbers);
        counts.put("hidden calls restored", calls); counts.put("hidden constants restored", constants);
        counts.put("decoders found", (int) decoders.keySet().stream().filter(this::evident).count());
        counts.put("decoders removed", removed); counts.put("methods changed", changes.size()); counts.put("class write failures", writeFailures);
        counts.put("evaluation budget reached", machine.exhausted() ? 1 : 0);
        var reasons = refusals.entrySet().stream().sorted(Map.Entry.<String,Integer>comparingByValue().reversed()).limit(40).map(e -> e.getKey() + ": " + e.getValue()).toList();
        return new Result(output, new Report(counts, reasons), changes);
    }
    private static ClassNode read(byte[] bytes) {
        var node = new ClassNode(); new ClassReader(bytes).accept(node, ClassReader.SKIP_FRAMES); return node;
    }
    private void refuse(String reason) { refusals.merge(reason.length() > 160 ? reason.substring(0, 160) : reason, 1, Integer::sum); }

    /** The interpreter recurses per interpreted call: its depth must not depend on the caller's thread. */
    private static void onLargeStack(Runnable work) {
        var failure = new Throwable[1];
        var thread = new Thread(null, () -> { try { work.run(); } catch (RuntimeException | Error error) { failure[0] = error; } }, "generic-reversal", 256L << 20);
        thread.setDaemon(true); thread.start();
        try { thread.join(); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalStateException("interrupted"); }
        if (failure[0] instanceof RuntimeException runtime) throw runtime;
        if (failure[0] instanceof Error error) throw error;
    }

    private void run(List<ClassNode> models, int maxChanges, List<TransformResult.Change> changes) {
        machine = new Machine(models);
        // First only look: whether a decoder is one is decided from all of its uses, before any of them is changed.
        for (var node : nodes.values()) if (!IntegerConstantPass.hasOpaqueAttributes(node)) for (var method : node.methods) scan(node, method, false);
        refusals.clear();
        uses(originallyUsed, new HashSet<>());
        for (var node : nodes.values()) {
            if (IntegerConstantPass.hasOpaqueAttributes(node)) { refuse("class with unknown attributes"); continue; }
            for (int m = 0; m < node.methods.size() && changes.size() < maxChanges; m++) {
                var method = node.methods.get(m);
                if (method.instructions.size() == 0) continue;
                var backup = copy(method); int[] before = {strings, numbers, calls, constants};
                int edits = 0;
                for (int round = 0; round < MAX_ROUNDS; round++) {
                    int step = link(node, method) + scan(node, method, true);
                    edits += step;
                    if (step == 0) break;
                }
                if (edits == 0) continue;
                try {
                    method.maxStack += 4;
                    new Analyzer<>(new BasicVerifier()).analyze(node.name, method);
                    changes.add(new TransformResult.Change(ID, node.name, method.name, method.desc, -1, 0, strings - before[0], calls - before[2], edits));
                } catch (AnalyzerException | RuntimeException invalid) {
                    node.methods.set(m, backup); strings = before[0]; numbers = before[1]; calls = before[2]; constants = before[3];
                    refuse("rewritten code failed ASM's BasicVerifier");
                }
            }
        }
    }
    private static MethodNode copy(MethodNode method) {
        var copy = new MethodNode(ASM9, method.access, method.name, method.desc, method.signature, method.exceptions == null ? null : method.exceptions.toArray(String[]::new));
        method.accept(copy); return copy;
    }

    // ------------------------------------------------------------------ constants

    /**
     * Walks a method's straight-line code, keeping the constants on top of the stack with the instructions that push them.
     * With {@code rewrite} the ones holding a decoder's result replace those instructions; without, uses are recorded.
     */
    private int scan(ClassNode node, MethodNode method, boolean rewrite) {
        if (machine.exhausted()) return 0;
        var targets = targets(method); var stack = new ArrayList<Item>(); int edits = 0;
        for (var insn = method.instructions.getFirst(); insn != null; ) {
            var next = insn.getNext();
            if (insn.getOpcode() < 0) {
                if (insn instanceof LabelNode && targets.contains(insn)) edits += commit(method, stack, rewrite);
                insn = next; continue;
            }
            Item made = null; int used = 0;
            try {
                Object pushed = pushed(insn);
                if (pushed != null) made = new Item(pushed, insn, insn, List.of(), null);
                else if (insn instanceof FieldInsnNode field && insn.getOpcode() == GETSTATIC && nodes.containsKey(field.owner) && readable(field)
                        && !(method.name.equals("<clinit>") && field.owner.equals(node.name))) // there the field may not have its last value yet
                    made = new Item(field, insn, insn, List.of(), field.desc.startsWith("[") ? field : null);
                else if (insn instanceof MethodInsnNode call) {
                    used = Type.getArgumentTypes(call.desc).length + (call.getOpcode() == INVOKESTATIC ? 0 : 1);
                    if (used > 0 && used <= stack.size()) made = call(node, method, call, stack.subList(stack.size() - used, stack.size()), rewrite);
                } else if (insn instanceof InsnNode && !stack.isEmpty()) {
                    int op = insn.getOpcode();
                    if (op >= IALOAD && op <= SALOAD && stack.size() >= 2) { used = 2; made = element(node, method, stack.get(stack.size() - 2), stack.getLast(), insn); }
                    else if (op >= INEG && op <= DNEG || op >= I2L && op <= I2S) { used = 1; made = arithmetic(node, method, insn, stack.getLast(), null); }
                    else if ((op >= IADD && op <= LXOR || op >= LCMP && op <= DCMPG) && stack.size() >= 2) { used = 2; made = arithmetic(node, method, insn, stack.get(stack.size() - 2), stack.getLast()); }
                }
            } catch (Refusal refusal) { if (rewrite) refuse(refusal.getMessage()); }
            if (made == null) edits += commit(method, stack, rewrite);
            else { for (int i = 0; i < used; i++) stack.removeLast(); stack.add(made); }
            insn = next;
        }
        return edits + commit(method, stack, rewrite);
    }

    /** Whether this read is a table or a number an obfuscator may keep in a static field. */
    private static boolean readable(FieldInsnNode field) { return Set.of("I", "J", "F", "D", "[I", "[J", "[F", "[D", "[Ljava/lang/String;", "[B", "[C", "[S").contains(field.desc); }

    private static Object pushed(AbstractInsnNode insn) {
        int op = insn.getOpcode();
        if (IntegerConstantPass.hasInstructionAnnotations(insn)) return null;
        if (op >= ICONST_M1 && op <= ICONST_5) return op - ICONST_0;
        if (op == BIPUSH || op == SIPUSH) return ((IntInsnNode) insn).operand;
        if (op == LCONST_0 || op == LCONST_1) return (long) (op - LCONST_0);
        if (op >= FCONST_0 && op <= FCONST_2) return (float) (op - FCONST_0);
        if (op == DCONST_0 || op == DCONST_1) return (double) (op - DCONST_0);
        if (insn instanceof LdcInsnNode ldc && (ldc.cst instanceof String || ldc.cst instanceof Number)) return Machine.constant(ldc.cst);
        return null;
    }

    /** The value of an item; a static field is read only when something needs it. */
    private Object value(ClassNode node, MethodNode method, Item item) {
        if (!(item.value() instanceof FieldInsnNode field)) return item.value();
        return machine.evaluate(node.name, method.name, () -> machine.readStatic(field.owner, field.name, field.desc)).value();
    }

    private Item element(ClassNode node, MethodNode method, Item array, Item index, AbstractInsnNode insn) {
        if (array.table() == null || !(index.value() instanceof Integer || index.value() instanceof FieldInsnNode)) return null;
        var field = array.table(); Object at = value(node, method, index);
        Object value = machine.evaluate(node.name, method.name, () -> machine.load(machine.readStatic(field.owner, field.name, field.desc), Machine.intValue(at))).value();
        if (value == null) throw new Refusal("an empty table entry");
        if (value instanceof String && !machine.decodedByInitializer(field.owner, field.name, field.desc)) return null;
        // Read as it is, a number out of a table is folded only where the table's class shows literal sums (see arithmetic).
        if (value instanceof Number) return new Item(value, array.first(), insn, join(array, index, SUMS + field.owner), null, true);
        if (!(value instanceof String)) return null;
        String decoder = "table " + field.owner + "." + field.name + ":" + field.desc;
        var record = decoders.computeIfAbsent(decoder, k -> new Decoder());
        record.decoded = machine.decodedByInitializer(field.owner, field.name, field.desc);
        if (record.evident == null) record.samples.add(new Sample(List.of(at), value));
        return new Item(value, array.first(), insn, join(array, index, decoder), null);
    }

    private Item arithmetic(ClassNode node, MethodNode method, AbstractInsnNode insn, Item a, Item b) {
        if (a.table() != null || b != null && b.table() != null) return null;
        Object left = value(node, method, a), right = b == null ? null : value(node, method, b);
        Object result = b == null ? Machine.unary(insn.getOpcode(), left) : Machine.binary(insn.getOpcode(), left, right);
        if (result == null) return null;
        // A number hidden as an XOR of two literals, or with a table entry: javac folds constants and never writes either.
        String decoder = null; boolean element = a.element() || b != null && b.element();
        boolean not = left instanceof Number x && x.longValue() == -1 || right instanceof Number y && y.longValue() == -1; // ~x
        if (element && !not && (insn.getOpcode() == IXOR || insn.getOpcode() == LXOR)) {
            decoder = "number table in " + node.name;
        } else if (b != null && !not && (insn.getOpcode() == IXOR || insn.getOpcode() == LXOR) && a.first() == a.last() && b.first() == b.last()
                && a.sites().isEmpty() && b.sites().isEmpty() && left == a.value() && right == b.value()) decoder = SUMS + node.name; // two literals
        if (decoder != null) {
            var record = decoders.computeIfAbsent(decoder, k -> new Decoder()); record.decoded = true;
            if (record.evident == null) record.samples.add(new Sample(List.of(left, right), result));
        }
        var sites = b == null ? a.sites() : join(a, b, decoder);
        if (element && decoder != null) sites = sites.stream().filter(site -> !site.startsWith(SUMS)).toList(); // this sum is the evidence
        return new Item(result, a.first(), insn, sites, null, element && decoder == null);
    }

    private static List<String> join(Item a, Item b, String extra) {
        if (a.sites().isEmpty() && b.sites().isEmpty() && extra == null) return List.of();
        var all = new ArrayList<>(a.sites()); all.addAll(b.sites());
        if (extra != null) all.add(extra);
        return all;
    }

    private Item call(ClassNode node, MethodNode method, MethodInsnNode call, List<Item> args, boolean rewrite) {
        String type = call.desc.substring(call.desc.lastIndexOf(')') + 1);
        var sites = new ArrayList<String>(); for (var arg : args) sites.addAll(arg.sites());
        if (call.owner.startsWith("java/lang/")) { // numbers written as text or bits, and the intern() of a decoded string
            boolean wrapper = call.getOpcode() == INVOKESTATIC && Set.of("parseInt", "parseLong", "intBitsToFloat", "longBitsToDouble", "reverse", "reverseBytes", "rotateLeft", "rotateRight").contains(call.name) && type.length() == 1;
            if (sites.isEmpty() || !wrapper && !call.name.equals("intern")) return null;
            Object[] values = args.stream().map(arg -> value(node, method, arg)).toArray();
            try {
                Object value = wrapper ? PureJdk.call(call.owner, call.name, call.desc, null, values) : values[0];
                return new Item(value, args.getFirst().first(), call, sites, null);
            } catch (Refusal refusal) { throw refusal; } catch (Throwable failed) { return null; }
        }
        if (call.getOpcode() != INVOKESTATIC || !nodes.containsKey(call.owner) || !Set.of("Ljava/lang/String;", "I", "J", "F", "D", "C", "S", "B").contains(type)) return null;
        String decoder = call.owner + "." + call.name + call.desc;
        var record = decoders.computeIfAbsent(decoder, k -> new Decoder());
        if (rewrite && !evident(decoder)) return null;
        if (record.samples.size() >= 8 && !record.decoded) return null; // ordinary code: enough was seen
        Object[] values = args.stream().map(arg -> arg.table() == null ? value(node, method, arg) : null).toArray();
        if (Arrays.asList(values).contains(null)) return null;
        var outcome = machine.evaluate(node.name, method.name, () -> machine.callStatic(call.owner, call.name, call.desc, values));
        if (outcome.value() == null) throw new Refusal("a decoder gives null");
        record.decoded |= outcome.decoded();
        if (!rewrite) record.samples.add(new Sample(List.of(values), outcome.value()));
        if (rewrite) outcome.followed().forEach(followed -> helpers.add(machine.name(followed)));
        sites.add(decoder);
        return new Item(outcome.value(), args.getFirst().first(), call, sites, null);
    }

    /**
     * Whether what was seen of a decoder is obfuscation. Ordinary code also calls static methods on constants, and some of
     * them XOR (a case conversion, a hash step), so all of this must hold: it XORs or uses a cipher; it is used at
     * {@value #MIN_SITES} places or more, or on text no one types; its outputs are readable and are not its inputs again.
     */
    private boolean evident(String name) {
        var decoder = decoders.get(name);
        if (decoder == null) return false;
        if (decoder.evident != null) return decoder.evident;
        var samples = decoder.samples;
        if (!decoder.decoded || samples.isEmpty()) return decoder.evident = false;
        int unreadable = 0, trivial = 0, noise = 0;
        for (var sample : samples) {
            var texts = sample.args().stream().filter(String.class::isInstance).map(String.class::cast).toList();
            if (texts.stream().anyMatch(GenericReverser::unreadable)) unreadable++;
            if (sample.value() instanceof String out && unreadable(out)) noise++;
            if (sample.value() instanceof String out && texts.stream().anyMatch(in -> in.equalsIgnoreCase(out) || out.contains(in) && !in.isEmpty())) trivial++;
        }
        boolean text = samples.getFirst().value() instanceof String;
        boolean enough = samples.size() >= MIN_SITES || unreadable == samples.size();
        // Text that is still unreadable is one layer of several, or a key the evaluation got wrong: nothing for a reader either way.
        if (text) return decoder.evident = enough && trivial == 0 && noise * 2 <= samples.size();
        // A number decoder: its keys are drawn at random, which constants in ordinary code are not.
        long random = samples.stream().filter(sample -> sample.args().stream().anyMatch(arg -> arg instanceof Number number && Math.abs(number.longValue()) >= 1 << 16 || arg instanceof String s && unreadable(s))).count();
        return decoder.evident = samples.size() >= MIN_SITES && random * 2 > samples.size();
    }
    /** Control, unassigned, private-use or surrogate characters, or scripts mixed inside one short text. */
    private static boolean unreadable(String text) {
        int odd = 0; var scripts = EnumSet.noneOf(Character.UnicodeScript.class);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i); int type = Character.getType(c);
            if (c < ' ' && c != '\n' && c != '\r' && c != '\t' || c >= 0x7F && c < 0xA0 || type == Character.UNASSIGNED || type == Character.PRIVATE_USE || type == Character.SURROGATE) odd++;
            else if (Character.isLetter(c)) scripts.add(Character.UnicodeScript.of(c));
        }
        return odd > 0 || scripts.size() >= 3;
    }

    /** Ends every constant on the simulated stack; the ones holding a decoder's result replace their instructions. */
    private int commit(MethodNode method, List<Item> stack, boolean rewrite) {
        int edits = 0;
        if (rewrite) for (var item : stack) {
            if (item.sites().isEmpty() || item.value() instanceof FieldInsnNode || !item.sites().stream().allMatch(this::evident)) continue;
            var push = push(item);
            if (push == null) { refuse("a value a class file cannot hold"); continue; }
            var instructions = method.instructions;
            instructions.insertBefore(item.first(), push);
            for (var insn = item.first(); ; ) {
                var next = insn.getNext(); boolean last = insn == item.last();
                if (insn.getOpcode() >= 0) instructions.remove(insn);
                if (last) break;
                insn = next;
            }
            edits++;
            if (item.value() instanceof String) strings++; else numbers++;
        }
        stack.clear();
        return edits;
    }
    private static AbstractInsnNode push(Item item) {
        Object value = item.value();
        if (value instanceof Integer i) {
            if (i >= -1 && i <= 5) return new InsnNode(ICONST_0 + i);
            if (i == (byte) (int) i) return new IntInsnNode(BIPUSH, i);
            return i == (short) (int) i ? new IntInsnNode(SIPUSH, i) : new LdcInsnNode(i);
        }
        if (value instanceof String text) {
            long bytes = 0;
            for (int i = 0; i < text.length(); i++) { char c = text.charAt(i); bytes += c != 0 && c < 0x80 ? 1 : c < 0x800 ? 2 : 3; }
            return bytes > MAX_STRING_BYTES ? null : new LdcInsnNode(text);
        }
        if (value instanceof Long l && (l == 0 || l == 1)) return new InsnNode(LCONST_0 + (int) (long) l);
        return value instanceof Long || value instanceof Float || value instanceof Double ? new LdcInsnNode(value) : null;
    }
    private static Set<AbstractInsnNode> targets(MethodNode method) {
        var targets = Collections.<AbstractInsnNode>newSetFromMap(new IdentityHashMap<>());
        for (var insn : method.instructions) switch (insn) {
            case JumpInsnNode jump -> targets.add(jump.label);
            case TableSwitchInsnNode s -> { targets.add(s.dflt); targets.addAll(s.labels); }
            case LookupSwitchInsnNode s -> { targets.add(s.dflt); targets.addAll(s.labels); }
            default -> { }
        }
        for (var block : method.tryCatchBlocks) { targets.add(block.start); targets.add(block.end); targets.add(block.handler); }
        return targets;
    }

    // ------------------------------------------------------------------ hidden calls

    private int link(ClassNode node, MethodNode method) {
        int edits = 0;
        for (var insn : method.instructions.toArray()) {
            if (!(insn instanceof InvokeDynamicInsnNode site) || machine.exhausted()) continue;
            String owner = site.bsm.getOwner();
            if (!nodes.containsKey(owner) || RUNTIMES.stream().anyMatch(owner::startsWith)) continue;
            try {
                var outcome = machine.evaluate(node.name, method.name, () -> machine.link(node.name, site));
                var direct = direct(node, method, site, (MethodRef) outcome.value());
                method.instructions.insertBefore(site, direct); method.instructions.remove(site);
                outcome.followed().forEach(followed -> helpers.add(machine.name(followed))); edits++;
            } catch (Refusal refusal) { refuse("invokedynamic: " + refusal.getMessage()); }
        }
        return edits;
    }

    /** The instructions doing what a linked call site does, with the site's own argument and result types. */
    private InsnList direct(ClassNode node, MethodNode method, InvokeDynamicInsnNode site, MethodRef target) {
        var out = new InsnList(); var given = Type.getArgumentTypes(site.desc); Type wanted = Type.getReturnType(site.desc);
        if (target.tag() == 0) {
            Object value = target.constant() instanceof Machine.Box box ? PureJdk.fromJava(box.value(), int.class) : target.constant();
            var push = value == null || given.length > 0 ? null : push(new Item(value, null, null, List.of(), null));
            if (push == null || !(value instanceof String ? wanted.equals(Type.getType(String.class)) : wanted.getSort() < Type.ARRAY && wanted.getSize() == (value instanceof Long || value instanceof Double ? 2 : 1)))
                throw new Refusal("the constant's type");
            out.add(push); constants++; return out;
        }
        int tag = target.tag(); boolean itf = target.itf();
        var expected = new ArrayList<Type>();
        if (tag == H_NEWINVOKESPECIAL) throw new Refusal("a constructor handle");
        if (tag == H_INVOKESPECIAL && !target.owner().equals(node.name)) throw new Refusal("a super call");
        boolean member = tag == H_INVOKEVIRTUAL || tag == H_INVOKEINTERFACE || tag == H_INVOKESPECIAL || tag == H_GETFIELD || tag == H_PUTFIELD;
        if (member) expected.add(Type.getObjectType(target.owner()));
        if (tag <= H_PUTSTATIC) { if (tag == H_PUTFIELD || tag == H_PUTSTATIC) expected.add(Type.getType(target.desc())); }
        else expected.addAll(Arrays.asList(Type.getArgumentTypes(target.desc())));
        // Arguments the bootstrap bound (a key, a name) come first: only constants can be written in the code.
        var bound = target.bound(); int rest = expected.size() - bound.size();
        if (rest != given.length) throw new Refusal("the call's argument count");
        if (!bound.isEmpty() && given.length > 0) throw new Refusal("bound arguments before others");
        for (Object value : bound) { var push = value == null ? null : push(new Item(value, null, null, List.of(), null)); if (push == null) throw new Refusal("a bound object"); out.add(push); }
        boolean casts = false;
        for (int i = 0; i < given.length; i++) if (!given[i].equals(expected.get(i))) {
            if (given[i].getSort() < Type.ARRAY || expected.get(i).getSort() < Type.ARRAY) throw new Refusal("a primitive conversion");
            casts |= !assignable(given[i], expected.get(i));
        }
        if (casts) {
            int slot = method.maxLocals; int[] slots = new int[given.length];
            for (int i = 0; i < given.length; i++) { slots[i] = slot; slot += given[i].getSize(); }
            for (int i = given.length - 1; i >= 0; i--) out.add(new VarInsnNode(given[i].getOpcode(ISTORE), slots[i]));
            for (int i = 0; i < given.length; i++) {
                out.add(new VarInsnNode(given[i].getOpcode(ILOAD), slots[i]));
                if (!assignable(given[i], expected.get(i))) out.add(new TypeInsnNode(CHECKCAST, expected.get(i).getInternalName()));
            }
            method.maxLocals = slot;
        }
        Type result = tag <= H_PUTSTATIC ? tag == H_GETFIELD || tag == H_GETSTATIC ? Type.getType(target.desc()) : Type.VOID_TYPE : Type.getReturnType(target.desc());
        switch (tag) {
            case H_GETSTATIC, H_PUTSTATIC, H_GETFIELD, H_PUTFIELD -> out.add(new FieldInsnNode(switch (tag) { case H_GETSTATIC -> GETSTATIC; case H_PUTSTATIC -> PUTSTATIC; case H_GETFIELD -> GETFIELD; default -> PUTFIELD; }, target.owner(), target.name(), target.desc()));
            default -> out.add(new MethodInsnNode(switch (tag) { case H_INVOKESTATIC -> INVOKESTATIC; case H_INVOKEINTERFACE -> INVOKEINTERFACE; case H_INVOKESPECIAL -> INVOKESPECIAL; default -> INVOKEVIRTUAL; }, target.owner(), target.name(), target.desc(), itf));
        }
        if (!result.equals(wanted)) {
            if (wanted.equals(Type.VOID_TYPE)) out.add(new InsnNode(result.getSize() == 2 ? POP2 : POP));
            else if (result.getSort() < Type.ARRAY || wanted.getSort() < Type.ARRAY) throw new Refusal("a primitive result conversion");
            else if (!assignable(result, wanted)) out.add(new TypeInsnNode(CHECKCAST, wanted.getInternalName()));
        }
        calls++;
        return out;
    }
    /** Whether the verifier takes {@code from} where {@code to} is asked: decided only for the same type and {@code Object}. */
    private static boolean assignable(Type from, Type to) { return from.equals(to) || to.getInternalName().equals("java/lang/Object"); }

    // ------------------------------------------------------------------ what is left of the obfuscator

    /** Removes the decoders and bootstraps that lost their last use; a name found in a string constant keeps its method. */
    private int removeUnused(List<TransformResult.Change> changes) {
        var candidates = new HashSet<>(helpers); candidates.removeIf(name -> name.contains(".<"));
        // Only what the reversal left without a use: a method nothing called before may be the program's interface.
        candidates.retainAll(originallyUsed);
        int removed = 0;
        for (boolean again = true; again; ) {
            again = false;
            var used = new HashSet<String>(); var texts = new HashSet<String>();
            uses(used, texts);
            for (var node : nodes.values()) for (var it = node.methods.iterator(); it.hasNext(); ) {
                var method = it.next(); String key = node.name + "." + method.name + method.desc;
                if (!candidates.contains(key) || used.contains(key) || method.name.length() > 2 && texts.contains(method.name)) continue;
                it.remove(); removed++; again = true;
                changes.removeIf(change -> change.className().equals(node.name) && change.method().equals(method.name) && change.descriptor().equals(method.desc));
                changes.add(new TransformResult.Change(ID, node.name, method.name, method.desc, -1, 0, 0, 0, 1));
            }
        }
        return removed;
    }
    /** The methods called or referenced anywhere (a method's calls to itself aside), and every string constant. */
    private void uses(Set<String> used, Set<String> texts) {
        for (var node : nodes.values()) for (var method : node.methods) {
            String self = node.name + "." + method.name + method.desc;
            for (var insn : method.instructions) switch (insn) {
                case MethodInsnNode call -> { String key = resolve(call.owner, call.name + call.desc); if (!key.equals(self)) used.add(key); }
                case InvokeDynamicInsnNode dynamic -> { reference(dynamic.bsm, used); for (Object arg : dynamic.bsmArgs) if (arg instanceof Handle handle) reference(handle, used); }
                case LdcInsnNode ldc when ldc.cst instanceof Handle handle -> reference(handle, used);
                case LdcInsnNode ldc when ldc.cst instanceof String text -> texts.add(text);
                default -> { }
            }
        }
    }
    private void reference(Handle handle, Set<String> used) { used.add(resolve(handle.getOwner(), handle.getName() + handle.getDesc())); }
    private String resolve(String owner, String member) {
        for (String t = owner; t != null && nodes.containsKey(t); t = nodes.get(t).superName)
            for (var method : nodes.get(t).methods) if ((method.name + method.desc).equals(member)) return t + "." + member;
        return owner + "." + member;
    }
}
