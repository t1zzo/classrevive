package dev.classrevive.verification;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.analysis.*;

/**
 * Small, known gaps in what an engine writes, closed only when the class file proves what is missing. The engine's own
 * output is never edited: a tree with a gap is copied, and the copy is measured like any other candidate.
 * <ul>
 * <li>{@code enum-entries}: Kotlin 1.9 and later keep {@code EnumEntriesKt.enumEntries($VALUES)} in each enum. The engines
 * drop the synthetic {@code $VALUES} array (rightly: javac makes its own) and leave the call naming it. It becomes
 * {@code values()}, which holds the same constants.</li>
 * <li>{@code lambda-this}: JADX sometimes prints a lambda that captures {@code this} with a register name nothing declares
 * ({@code v1 -> { return run(r0, v1); }}). When the bytecode shows that every site calling that method captures
 * {@code this} there, the name becomes {@code this}.</li>
 * </ul>
 */
public final class EngineFixes {
    public record Fix(String file, int line, String rule) {}
    /** {@code sources}: the tree to use, the engine's own when nothing changed. */
    public record Result(Path sources, List<Fix> fixes) { public Result { fixes = List.copyOf(fixes); } }

    private static final Pattern ENTRIES = Pattern.compile(
        "\\benumEntries\\(\\s*(?:\\(\\s*Enum\\s*\\[\\s*\\]\\s*\\)\\s*)?((?:[\\p{L}_$][\\p{L}\\p{N}_$]*\\s*\\.\\s*)*)([\\p{L}_$][\\p{L}\\p{N}_$]*)\\s*\\)");
    private static final Pattern LAMBDA = Pattern.compile(
        "->\\s*\\{\\s*(?:return\\s+)?(?:[\\p{L}_$][\\p{L}\\p{N}_$]*\\s*\\.\\s*)*([\\p{L}_$][\\p{L}\\p{N}_$]*)\\(([\\p{L}\\p{N}_$,\\s]*)\\)\\s*;\\s*\\}");
    private static final Pattern REGISTER = Pattern.compile("r[0-9]+");

    private final Map<String,byte[]> classes;
    /** Every class of a source file's top-level class, by that class's name. */
    private final Map<String,List<String>> families = new HashMap<>();
    /** Per class family, on first use: lambda method name and argument count to whether each captured value is {@code this}. */
    private final Map<String,Map<String,boolean[]>> captures = new HashMap<>();

    /** @param classes the classes the engines read, by internal name */
    public EngineFixes(Map<String,byte[]> classes) {
        this.classes = classes;
        for (String name : classes.keySet()) {
            int dollar = name.indexOf('$', name.lastIndexOf('/') + 2);
            families.computeIfAbsent(dollar < 0 ? name : name.substring(0, dollar), key -> new ArrayList<>()).add(name);
        }
    }

    /** @param copy a folder that does not exist yet, written only when a file changes */
    public Result apply(Path sources, Path copy) throws IOException {
        var changed = new TreeMap<String,String>(); var fixes = new ArrayList<Fix>(); var files = new TreeMap<String,Path>();
        try (var walk = Files.walk(sources)) {
            for (Path path : (Iterable<Path>) walk::iterator) {
                if (Files.isSymbolicLink(path)) return new Result(sources, List.of());
                if (Files.isRegularFile(path)) files.put(sources.relativize(path).toString().replace('\\', '/'), path);
            }
        }
        for (var file : files.entrySet()) {
            if (!file.getKey().endsWith(".java") || Files.size(file.getValue()) > 16L * 1024 * 1024) continue;
            String text;
            try { text = Files.readString(file.getValue(), StandardCharsets.UTF_8); } catch (java.nio.charset.CharacterCodingException binary) { continue; }
            String fixed = fix(file.getKey(), text, fixes);
            if (!fixed.equals(text)) changed.put(file.getKey(), fixed);
        }
        if (changed.isEmpty()) return new Result(sources, List.of());
        for (var file : files.entrySet()) {
            Path target = copy.resolve(file.getKey()); Files.createDirectories(target.getParent());
            if (changed.containsKey(file.getKey())) Files.writeString(target, changed.get(file.getKey()), StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
            else Files.copy(file.getValue(), target);
        }
        return new Result(copy, fixes);
    }

    String fix(String file, String text, List<Fix> fixes) {
        boolean entries = text.contains("enumEntries("), lambda = text.contains("->");
        String family = file.substring(0, file.length() - ".java".length());
        if (!entries && !lambda || !families.containsKey(family)) return text;
        String masked = SourceText.mask(text);
        var edits = new TreeMap<Integer,String[]>();
        if (entries) for (var site = ENTRIES.matcher(masked); site.find(); )
            if (droppedValues(family, masked, site.group(2))) edits.put(site.start(1), new String[] {text.substring(site.start(1), site.end(2)), site.group(1) + "values()", "enum-entries"});
        if (lambda) for (var site = LAMBDA.matcher(masked); site.find(); ) capturedThis(family, masked, site, edits);
        if (edits.isEmpty()) return text;
        var result = new StringBuilder(); int from = 0;
        for (var edit : edits.entrySet()) {
            result.append(text, from, edit.getKey()).append(edit.getValue()[1]); from = edit.getKey() + edit.getValue()[0].length();
            fixes.add(new Fix(file, 1 + (int) text.substring(0, edit.getKey()).chars().filter(c -> c == '\n').count(), edit.getValue()[2]));
        }
        return result.append(text, from, text.length()).toString();
    }

    /** Whether the name is an enum's own array of constants and the file declares nothing by that name. */
    private boolean droppedValues(String family, String masked, String name) {
        if (Pattern.compile("[\\]\\p{L}\\p{N}_$>]\\s+" + Pattern.quote(name) + "\\s*[=;,]").matcher(masked).find()) return false;
        boolean[] found = {false};
        for (String type : families.get(family)) read(type, new ClassVisitor(Opcodes.ASM9) {
            private boolean enumeration;
            @Override public void visit(int version, int access, String self, String signature, String superName, String[] interfaces) { enumeration = (access & Opcodes.ACC_ENUM) != 0 || "java/lang/Enum".equals(superName); }
            @Override public FieldVisitor visitField(int access, String field, String descriptor, String signature, Object value) {
                found[0] |= enumeration && (access & Opcodes.ACC_STATIC) != 0 && field.equals(name) && descriptor.equals("[L" + type + ";");
                return null;
            }
        }, ClassReader.SKIP_CODE);
        return found[0];
    }

    private void capturedThis(String family, String masked, Matcher site, Map<Integer,String[]> edits) {
        String arguments = site.group(2);
        if (arguments.isBlank()) return;
        String[] parts = arguments.split(",", -1); int offset = site.start(2);
        boolean[] self = null; var found = new TreeMap<Integer,String[]>();
        for (int i = 0; i < parts.length; i++) {
            String name = parts[i].strip();
            if (REGISTER.matcher(name).matches()) {
                if (Pattern.compile("[\\]\\p{L}\\p{N}_$>]\\s+" + name + "\\s*[=;,:)]").matcher(masked).find()) return;
                if (self == null) self = captures.computeIfAbsent(family, this::captures).get(site.group(1) + "/" + parts.length);
                if (self == null || i >= self.length || !self[i]) return;
                found.put(offset + parts[i].indexOf(name), new String[] {name, "this", "lambda-this"});
            }
            offset += parts[i].length() + 1;
        }
        edits.putAll(found);
    }

    private Map<String,boolean[]> captures(String family) {
        var result = new HashMap<String,boolean[]>();
        for (String type : families.get(family)) {
            var node = new ClassNode(); if (!read(type, node, ClassReader.SKIP_DEBUG)) continue;
            for (var method : node.methods) {
                boolean any = false;
                for (var instruction : method.instructions) any |= instruction instanceof InvokeDynamicInsnNode;
                if (!any || (method.access & Opcodes.ACC_ABSTRACT) != 0) continue;
                Frame<SourceValue>[] frames;
                try { frames = new Analyzer<>(new SourceInterpreter()).analyze(node.name, method); }
                catch (AnalyzerException | RuntimeException unreadable) { frames = null; }
                for (int i = 0; i < method.instructions.size(); i++) {
                    if (!(method.instructions.get(i) instanceof InvokeDynamicInsnNode call) || !call.bsm.getOwner().equals("java/lang/invoke/LambdaMetafactory")
                        || call.bsmArgs.length < 2 || !(call.bsmArgs[1] instanceof Handle handle) || handle.getTag() != Opcodes.H_INVOKESTATIC) continue;
                    int captured = Type.getArgumentTypes(call.desc).length;
                    var self = new boolean[captured]; var frame = frames == null ? null : frames[i];
                    for (int k = 0; frame != null && k < captured; k++)
                        self[k] = isThis(method, frames, frame.getStack(frame.getStackSize() - captured + k), 0);
                    // Overloads share a name: what one site does not confirm is not used for any.
                    result.merge(handle.getName() + "/" + Type.getArgumentTypes(handle.getDesc()).length, self, (a, b) -> {
                        var both = new boolean[Math.min(a.length, b.length)];
                        for (int k = 0; k < both.length; k++) both[k] = a[k] && b[k];
                        return both;
                    });
                }
            }
        }
        return result;
    }

    /** Whether the value is {@code this}, also through a chain of copies into locals. */
    private static boolean isThis(MethodNode method, Frame<SourceValue>[] frames, SourceValue value, int depth) {
        if ((method.access & Opcodes.ACC_STATIC) != 0 || depth > 8 || value.insns.size() != 1) return false;
        if (!(value.insns.iterator().next() instanceof VarInsnNode variable) || variable.getOpcode() != Opcodes.ALOAD && variable.getOpcode() != Opcodes.ASTORE) return false;
        var frame = frames[method.instructions.indexOf(variable)];
        if (frame == null) return false;
        if (variable.getOpcode() == Opcodes.ASTORE) return isThis(method, frames, frame.getStack(frame.getStackSize() - 1), depth + 1);
        var local = frame.getLocal(variable.var);
        return local.insns.isEmpty() ? variable.var == 0 : isThis(method, frames, local, depth + 1);
    }

    private boolean read(String type, ClassVisitor visitor, int flags) {
        try { new ClassReader(classes.get(type)).accept(visitor, flags); return true; } catch (RuntimeException unreadable) { return false; }
    }
}
