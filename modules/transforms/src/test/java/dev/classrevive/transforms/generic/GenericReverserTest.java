package dev.classrevive.transforms.generic;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.UnaryOperator;
import javax.tools.ToolProvider;
import static org.junit.jupiter.api.Assertions.*;
import static org.objectweb.asm.Opcodes.*;

/**
 * Fixtures written here in the shapes obfuscators use (no obfuscator's code or output): Java source whose literals the
 * test encrypts, compiled by javac. The fixtures are this project's own code, so the tests also run them, before and
 * after the reversal, to check that the constants are the ones the program computes.
 */
class GenericReverserTest {
    @TempDir Path directory;

    private Map<String,byte[]> compile(Map<String,String> sources) throws Exception {
        Path src = Files.createDirectories(directory.resolve("src-" + System.nanoTime())), out = Files.createDirectories(src.resolve("out"));
        var arguments = new ArrayList<>(List.of("-proc:none", "--release", "17", "-encoding", "UTF-8", "-d", out.toString()));
        for (var source : sources.entrySet()) {
            Path file = src.resolve(source.getKey() + ".java"); Files.createDirectories(file.getParent());
            Files.writeString(file, source.getValue()); arguments.add(file.toString());
        }
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, arguments.toArray(String[]::new)));
        var classes = new TreeMap<String,byte[]>();
        try (var files = Files.walk(out)) { for (Path file : files.filter(f -> f.toString().endsWith(".class")).toList()) classes.put(out.relativize(file).toString().replace('\\', '/'), Files.readAllBytes(file)); }
        return classes;
    }
    private static GenericReverser.Result reverse(Map<String,byte[]> classes) { return new GenericReverser().apply(classes, 10_000); }
    private static String run(Map<String,byte[]> classes, String type) throws Exception {
        var loader = new ClassLoader(ClassLoader.getPlatformClassLoader()) {
            @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
                byte[] bytes = classes.get(name.replace('.', '/') + ".class");
                if (bytes == null) throw new ClassNotFoundException(name);
                return defineClass(name, bytes, 0, bytes.length);
            }
        };
        return (String) loader.loadClass(type).getMethod("run").invoke(null);
    }
    private static Set<String> strings(byte[] bytes) {
        var node = new ClassNode(); new ClassReader(bytes).accept(node, 0); var result = new TreeSet<String>();
        for (var method : node.methods) for (var insn : method.instructions) if (insn instanceof LdcInsnNode ldc && ldc.cst instanceof String text) result.add(text);
        return result;
    }
    private static boolean has(byte[] bytes, String method) {
        var node = new ClassNode(); new ClassReader(bytes).accept(node, 0); return node.methods.stream().anyMatch(m -> m.name.equals(method));
    }
    private static String literal(String text) {
        var out = new StringBuilder("\"");
        for (char c : text.toCharArray()) {
            if (c == '"' || c == '\\') out.append('\\').append(c);
            else if (c == '\n') out.append("\\n"); else if (c == '\r') out.append("\\r");
            else if (c < ' ' || c > '~') out.append(String.format("\\u%04x", (int) c)); else out.append(c);
        }
        return out.append('"').toString();
    }
    private static String xor(String text, String key) {
        var out = new StringBuilder();
        for (int i = 0; i < text.length(); i++) out.append((char) (text.charAt(i) ^ key.charAt(i % key.length()) ^ 0x35));
        return out.toString();
    }
    /** Runs the fixture before and after, and checks that every plain text is now a literal of {@code type}. */
    private GenericReverser.Result check(Map<String,byte[]> classes, String type, String... plain) throws Exception {
        var result = reverse(classes);
        assertEquals(run(classes, type), run(result.entries(), type), "the constants are what the program computes");
        var found = strings(result.entries().get(type.replace('.', '/') + ".class"));
        for (String text : plain) assertTrue(found.contains(text), text + " not in " + found + "\n" + result.report());
        return result;
    }

    // ------------------------------------------------------------------ strings

    @Test void aDecoderKeyedByTheCallingClassAndMethod() throws Exception {
        UnaryOperator<String> e = text -> literal(xor(text, "rundemo.Main"));
        var classes = compile(Map.of("demo/Main", "package demo; public class Main { public static String run() { return a.a(" + e.apply("jdbc:h2:mem") + ") + a.a("
                + e.apply("select 1") + ").length() + a.a(" + e.apply("user=admin") + "); } }",
            "demo/a", """
                package demo; final class a { static String a(String s) {
                  StackTraceElement t = new RuntimeException().getStackTrace()[1];
                  String k = new StringBuffer(t.getMethodName()).append(t.getClassName()).toString();
                  char[] c = new char[s.length()]; int n = k.length() - 1;
                  for (int i = 0; i < c.length; i++) c[i] = (char) (s.charAt(i) ^ k.charAt(i % (n + 1)) ^ 0x35);
                  return new String(c); } }"""));
        var result = check(classes, "demo.Main", "jdbc:h2:mem", "select 1", "user=admin");
        assertEquals(3, result.report().count("strings decrypted"));
        assertFalse(has(result.entries().get("demo/a.class"), "a"), "the decoder lost its last use");
    }

    @Test void aCipherWithACacheAndAKeyTheInitializerBuilds() throws Exception {
        byte[] key = new byte[16]; for (int i = 0; i < 16; i++) key[i] = (byte) (i * 7 ^ 0x5A);
        var cipher = javax.crypto.Cipher.getInstance("AES/ECB/PKCS5Padding"); cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, new javax.crypto.spec.SecretKeySpec(key, "AES"));
        var plain = List.of("https://example.org/api", "token", "caf\u00e9"); var calls = new ArrayList<String>();
        for (int i = 0; i < plain.size(); i++) calls.add("s(\"" + Base64.getEncoder().encodeToString(cipher.doFinal(plain.get(i).getBytes(StandardCharsets.UTF_8))) + "\", " + i + ")");
        var classes = compile(Map.of("Main", """
            import java.util.*; import javax.crypto.*; import javax.crypto.spec.*; import java.nio.charset.StandardCharsets;
            public class Main {
              private static final byte[] K = new byte[16]; private static final Map<Integer,String> cache = new HashMap<>();
              static { for (int i = 0; i < 16; i++) K[i] = (byte) (i * 7 ^ 0x5A); }
              private static String s(String t, int id) {
                String hit = cache.get(id); if (hit != null) return hit;
                try {
                  Cipher c = Cipher.getInstance("AES/ECB/PKCS5Padding"); c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(K, "AES"));
                  hit = new String(c.doFinal(Base64.getDecoder().decode(t)), StandardCharsets.UTF_8); cache.put(id, hit); return hit;
                } catch (Exception e) { throw new RuntimeException(e); }
              }
              public static String run() { return CALLS; } }""".replace("CALLS", String.join(" + \",\" + ", calls))));
        check(classes, "Main", "https://example.org/api", "token", "caf\u00e9");
    }

    @Test void aTableTheInitializerDecodes() throws Exception {
        String packed = literal(xor("alpha\nbeta\ngamma\ndelta", "k9"));
        var classes = compile(Map.of("Main", """
            public class Main { private static final String[] T;
              static { String s = PACKED; char[] c = s.toCharArray(); for (int i = 0; i < c.length; i++) c[i] ^= "k9".charAt(i % 2) ^ 0x35; T = new String(c).split("\\n"); }
              public static String run() { return T[2] + T[0] + T[3]; } }""".replace("PACKED", packed)));
        check(classes, "Main", "alpha", "gamma", "delta");
    }

    @Test void anInitializerThatGoesOnWithTheProgramsOwnCode() throws Exception {
        var classes = compile(Map.of("Main", """
            public class Main { private static final int K; static final long START; static final Thread T;
              static { K = 77 ^ 12345678; START = System.nanoTime(); T = new Thread(() -> {}); }
              private static String d(String s) { StringBuilder b = new StringBuilder(); for (char c : s.toCharArray()) b.append((char) (c ^ K & 0xFFFF)); return b.toString(); }
              public static String run() { return d(A) + d(B) + d(C); } }"""
            .replace("d(A)", "d(" + literal(shift("one two", 77 ^ 12345678)) + ")").replace("d(B)", "d(" + literal(shift("three", 77 ^ 12345678)) + ")").replace("d(C)", "d(" + literal(shift("four", 77 ^ 12345678)) + ")")));
        check(classes, "Main", "one two", "three", "four");
    }
    private static String shift(String text, int key) { var out = new StringBuilder(); for (char c : text.toCharArray()) out.append((char) (c ^ key & 0xFFFF)); return out.toString(); }

    // ------------------------------------------------------------------ numbers

    @Test void numbersKeptAsASumWithATable() throws Exception {
        var classes = compile(Map.of("Main", """
            public class Main { private static final int[] T = new int[4]; private static final long[] L = new long[2];
              static { for (int i = 0; i < 4; i++) T[i] = 0x51ED270B * (i + 3); L[0] = 0x1234567890ABCDEFL; L[1] = ~L[0]; }
              static int a() { return T[1] * 31 ^ X; } static int b() { return T[2] ^ Y; } static int c() { return T[0] ^ Z; } static long d() { return L[1] ^ W; }
              public static String run() { return a() + "," + b() + "," + c() + "," + d(); } }"""
            .replace("X", String.valueOf(0x51ED270B * 4 * 31 ^ 8080)).replace("Y", String.valueOf(0x51ED270B * 5 ^ 443)).replace("Z", String.valueOf(0x51ED270B * 3 ^ 65))
            .replace("W", (~0x1234567890ABCDEFL ^ 86_400_000L) + "L")));
        var result = check(classes, "Main");
        assertEquals(4, result.report().count("numbers decrypted"), result.report().toString());
        var constants = new HashSet<Object>(); var node = new ClassNode(); new ClassReader(result.entries().get("Main.class")).accept(node, 0);
        for (var method : node.methods) for (var insn : method.instructions) if (insn instanceof IntInsnNode i) constants.add(i.operand); else if (insn instanceof LdcInsnNode ldc) constants.add(ldc.cst);
        assertTrue(constants.containsAll(List.of(8080, 443, 65, 86_400_000L)), constants.toString());
    }

    /** A table filled with sums of two literals (javac folds those, so ASM writes them) and read as it is. */
    @Test void numbersReadFromATableOfLiteralSums() {
        var writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES); writer.visit(V17, ACC_PUBLIC, "T", null, "java/lang/Object", null);
        writer.visitField(ACC_PRIVATE | ACC_STATIC, "n", "[I", null, null).visitEnd();
        int[] plain = {25565, 1024, -7}; int key = 0x3C6EF372;
        var init = writer.visitMethod(ACC_STATIC, "<clinit>", "()V", null, null); init.visitCode();
        init.visitInsn(ICONST_3); init.visitIntInsn(NEWARRAY, T_INT); init.visitFieldInsn(PUTSTATIC, "T", "n", "[I");
        for (int i = 0; i < 3; i++) {
            init.visitFieldInsn(GETSTATIC, "T", "n", "[I"); init.visitInsn(ICONST_0 + i); init.visitLdcInsn(plain[i] ^ key * (i + 1)); init.visitLdcInsn(key * (i + 1));
            init.visitInsn(IXOR); init.visitInsn(IASTORE);
        }
        init.visitInsn(RETURN); init.visitMaxs(0, 0); init.visitEnd();
        for (int i = 0; i < 3; i++) {
            var get = writer.visitMethod(ACC_PUBLIC | ACC_STATIC, "g" + i, "()I", null, null); get.visitCode();
            get.visitFieldInsn(GETSTATIC, "T", "n", "[I"); get.visitInsn(ICONST_0 + i); get.visitInsn(IALOAD); get.visitInsn(IRETURN); get.visitMaxs(0, 0); get.visitEnd();
        }
        writer.visitEnd();
        var result = reverse(Map.of("T.class", writer.toByteArray()));
        var node = new ClassNode(); new ClassReader(result.entries().get("T.class")).accept(node, 0);
        for (int i = 0; i < 3; i++) {
            String name = "g" + i; var get = node.methods.stream().filter(m -> m.name.equals(name)).findFirst().orElseThrow();
            var first = Machine.real(get.instructions.getFirst());
            assertEquals(plain[i], ((IntInsnNode) first).operand, result.report().toString());
        }
    }

    // ------------------------------------------------------------------ hidden calls

    private static final String BOOT = """
        package o; import java.lang.invoke.*;
        public final class B {
          static String d(String s) { char[] c = s.toCharArray(); for (int i = 0; i < c.length; i++) c[i] ^= 0x4E1 + i; return new String(c); }
          public static CallSite link(MethodHandles.Lookup l, String n, MethodType t, String owner, String name, String desc, int kind) throws Throwable {
            Class<?> c = Class.forName(d(owner)); MethodType m = MethodType.fromMethodDescriptorString(d(desc), B.class.getClassLoader());
            MethodHandle h = kind == 0 ? l.findStatic(c, d(name), m) : l.findVirtual(c, d(name), m);
            return new ConstantCallSite(h.asType(t)); }
          public static CallSite say(MethodHandles.Lookup l, String n, MethodType t, String s) throws Throwable {
            MutableCallSite site = new MutableCallSite(t); site.setTarget(MethodHandles.constant(String.class, d(s))); return site; } }""";
    private static String hide(String text) { char[] c = text.toCharArray(); for (int i = 0; i < c.length; i++) c[i] ^= (char) (0x4E1 + i); return new String(c); }

    @Test void callsAndTextBehindABootstrapMethodOfTheJar() throws Exception {
        var classes = compile(Map.of("o/B", BOOT, "demo/Main", """
            package demo; public class Main { private int n = 3; private static String twice(String s) { return s + s; }
              private int add(long a, int b) { return (int) a + b + n; }
              public static String run() { java.util.List<String> l = new java.util.ArrayList<>(); l.add(twice("ab")); l.add("text"); return l.get(0).concat(l.get(1)) + new Main().add(4L, 5) + Integer.parseInt("12"); } }"""));
        var plain = new ClassNode(); new ClassReader(classes.get("demo/Main.class")).accept(plain, 0);
        int hidden = 0; var before = new ArrayList<String>();
        for (var method : plain.methods) for (var insn : method.instructions.toArray()) {
            if (insn instanceof MethodInsnNode call && call.getOpcode() != INVOKESPECIAL) {
                before.add(call.owner + "." + call.name + call.desc); boolean isStatic = call.getOpcode() == INVOKESTATIC;
                // The receiver is erased to Object, as obfuscators do, so the reversal has to cast it back.
                String desc = isStatic ? call.desc : "(Ljava/lang/Object;" + call.desc.substring(1);
                method.instructions.set(insn, new InvokeDynamicInsnNode("x", desc, new Handle(H_INVOKESTATIC, "o/B", "link",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;I)Ljava/lang/invoke/CallSite;", false),
                    hide(call.owner.replace('/', '.')), hide(call.name), hide(call.desc), isStatic ? 0 : 1));
                hidden++;
            } else if (insn instanceof LdcInsnNode ldc && "text".equals(ldc.cst)) method.instructions.set(insn, new InvokeDynamicInsnNode("y", "()Ljava/lang/String;",
                new Handle(H_INVOKESTATIC, "o/B", "say", "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/String;)Ljava/lang/invoke/CallSite;", false), hide("text")));
        }
        var writer = new ClassWriter(ClassWriter.COMPUTE_MAXS); plain.accept(writer); classes.put("demo/Main.class", writer.toByteArray());
        var result = check(classes, "demo.Main", "text");
        assertEquals(hidden, result.report().count("hidden calls restored"), result.report().toString());
        assertEquals(1, result.report().count("hidden constants restored"));
        var after = new ArrayList<String>(); var node = new ClassNode(); new ClassReader(result.entries().get("demo/Main.class")).accept(node, 0);
        for (var method : node.methods) for (var insn : method.instructions) if (insn instanceof MethodInsnNode call && call.getOpcode() != INVOKESPECIAL) after.add(call.owner + "." + call.name + call.desc);
        assertEquals(before, after);
        for (String method : List.of("link", "say", "d")) assertFalse(has(result.entries().get("o/B.class"), method), method + " is left\n" + result.report());
    }

    // ------------------------------------------------------------------ what must not change

    @Test void ordinaryCodeThatXorsConstantsIsLeftAlone() throws Exception {
        var classes = compile(Map.of("Main", """
            public class Main { static final int[] CRC = new int[256];
              static { for (int i = 0; i < 256; i++) { int c = i; for (int k = 0; k < 8; k++) c = (c & 1) != 0 ? c >>> 1 ^ 0xEDB88320 : c >>> 1; CRC[i] = c; } }
              static String lower(String s) { char[] c = s.toCharArray(); for (int i = 0; i < c.length; i++) if (c[i] >= 'A' && c[i] <= 'Z') c[i] ^= 0x20; return new String(c); }
              static int mix(int h) { return h ^ h >>> 16; }
              static String repeat(String s, int n) { String r = ""; for (int i = 0; i < n; i++) r += s; return r; }
              public static String run() { return lower("ACCEPT") + lower("CONTENT-TYPE") + lower("Host") + lower("Via") + mix(1) + mix(2) + mix(3) + mix(4) + repeat("ab", 2) + repeat("-", 9) + repeat("=", 4) + CRC[1] + CRC[7]; } }"""));
        var result = reverse(classes);
        assertEquals(0, result.changes().size(), result.report().toString());
        classes.forEach((name, bytes) -> assertArrayEquals(bytes, result.entries().get(name)));
    }

    @Test void theJdksOwnClassesAreLeftAlone() throws Exception {
        var classes = new TreeMap<String,byte[]>(); var root = FileSystems.getFileSystem(URI.create("jrt:/")).getPath("modules/java.base");
        for (String folder : List.of("java/util", "java/math", "java/text", "sun/security/util"))
            try (var files = Files.walk(root.resolve(folder))) { for (Path file : files.filter(f -> f.toString().endsWith(".class")).toList()) classes.put(root.relativize(file).toString(), Files.readAllBytes(file)); }
        assertTrue(classes.size() > 1000);
        var result = reverse(classes);
        assertEquals(List.of(), result.changes().stream().map(c -> c.className() + "." + c.method()).toList(), result.report().toString());
    }

    @Test void aKeyTheProgramChangesIsRefused() throws Exception {
        String a = literal(shift("one", 9)), b = literal(shift("two", 9)), c = literal(shift("six", 9));
        var classes = compile(Map.of("Main", ("""
            public class Main { static int key = 9; static int calls;
              static String d(String s) { char[] c = s.toCharArray(); for (int i = 0; i < c.length; i++) c[i] ^= key; return new String(c); }
              static String e(String s) { calls++; char[] c = s.toCharArray(); for (int i = 0; i < c.length; i++) c[i] ^= 9; return new String(c); }
              static native int k(); static String f(String s) { char[] c = s.toCharArray(); for (int i = 0; i < c.length; i++) c[i] ^= k(); return new String(c); }
              static void set(int k) { key = k; }
              public static String run() { String r = d(A) + d(B) + d(C); set(1); return r + e(A) + e(B) + e(C) + calls; }
              static String other() { return f(A) + f(B) + f(C); } }""").replace("(A)", "(" + a + ")").replace("(B)", "(" + b + ")").replace("(C)", "(" + c + ")")));
        var result = reverse(classes);
        assertEquals(0, result.changes().size(), result.report().toString());
        assertEquals(run(classes, "Main"), run(result.entries(), "Main"));
    }

    @Test void textThatStaysUnreadableIsNotFolded() throws Exception {
        var classes = compile(Map.of("Main", ("public class Main { static String d(String s) { char[] c = s.toCharArray(); for (int i = 0; i < c.length; i++) c[i] ^= 9; return new String(c); }"
            + " public static String run() { return d(\"a\\u0001bc\") + d(\"\\u0002xyz\") + d(\"\\u0003\\u0004\"); } }")));
        var result = reverse(classes);
        assertEquals(0, result.changes().size(), result.report().toString());
    }

    @Test void codeThatNeverEndsOrGrowsWithoutBoundIsRefused() throws Exception {
        String a = literal("\u0001a"), b = literal("\u0002b"), c = literal("\u0003c");
        var classes = compile(Map.of("Main", ("""
            public class Main {
              static String loop(String s) { int x = 1; while (s.length() < 1 << 30) x ^= s.length() * 31; return "" + x; }
              static String grow(String s) { StringBuilder b = new StringBuilder(s); while (b.length() > 0) { b.append(b); b.setCharAt(0, (char) (b.charAt(0) ^ 1)); } return b.toString(); }
              static String deep(String s) { return deep(s + (char) (s.charAt(0) ^ 3)); }
              static String home(String s) { return System.getProperty("user.home") + (char) (s.charAt(0) ^ 3); }
              public static String run() { return ""; }
              static String x() { return loop(A) + loop(B) + loop(C) + grow(A) + grow(B) + grow(C) + deep(A) + deep(B) + deep(C) + home(A) + home(B) + home(C); } }""")
            .replace("(A)", "(" + a + ")").replace("(B)", "(" + b + ")").replace("(C)", "(" + c + ")")));
        var result = assertTimeoutPreemptively(java.time.Duration.ofSeconds(60), () -> reverse(classes));
        assertEquals(0, result.changes().size(), result.report().toString());
    }
}
