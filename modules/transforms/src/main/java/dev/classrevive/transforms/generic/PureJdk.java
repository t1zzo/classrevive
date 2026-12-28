package dev.classrevive.transforms.generic;

import dev.classrevive.transforms.generic.Machine.Box;
import dev.classrevive.transforms.generic.Machine.Refusal;
import java.lang.reflect.*;
import java.math.BigInteger;
import java.util.*;

/**
 * The JDK members {@link Machine} may call on its own values: classes whose public members are pure functions of their
 * arguments or change only their own object, with the exceptions below. Only JDK code named here ever runs; a class of the
 * analyzed jar is never seen by this class. Refused: anything reading the environment (system properties, the default
 * locale, the clock, an unseeded {@code Random}), regular expressions, streams and callbacks, and sizes over the bounds.
 */
final class PureJdk {
    static final int MAX_SIZE = 1 << 20;
    private static final int MAX_BITS = 16_384, MAX_ITERATIONS = 100_000;

    private static final Set<String> CLASSES = Set.of("java/lang/String", "java/lang/StringBuilder", "java/lang/StringBuffer",
        "java/lang/Integer", "java/lang/Long", "java/lang/Short", "java/lang/Byte", "java/lang/Character", "java/lang/Boolean",
        "java/lang/Float", "java/lang/Double", "java/lang/Number", "java/lang/Math", "java/lang/StrictMath", "java/lang/CharSequence",
        "java/util/Arrays", "java/util/Base64", "java/util/Base64$Decoder", "java/util/Base64$Encoder", "java/util/Random",
        "java/util/Objects", "java/util/ArrayList", "java/util/LinkedList", "java/util/Vector", "java/util/Stack", "java/util/List",
        "java/util/Collection", "java/util/ArrayDeque", "java/util/HashMap", "java/util/LinkedHashMap", "java/util/TreeMap",
        "java/util/Hashtable", "java/util/Map", "java/util/HashSet", "java/util/Set", "java/util/concurrent/ConcurrentHashMap",
        "java/util/BitSet", "java/util/zip/CRC32", "java/util/zip/Adler32", "java/math/BigInteger", "java/nio/charset/Charset",
        "java/nio/charset/StandardCharsets", "java/nio/ByteBuffer", "java/nio/Buffer", "java/nio/ByteOrder", "java/security/MessageDigest",
        "java/security/Key", "java/security/spec/KeySpec", "java/security/spec/AlgorithmParameterSpec", "javax/crypto/Cipher",
        "javax/crypto/SecretKey", "javax/crypto/SecretKeyFactory", "javax/crypto/spec/SecretKeySpec", "javax/crypto/spec/IvParameterSpec",
        "javax/crypto/spec/DESKeySpec", "javax/crypto/spec/DESedeKeySpec", "javax/crypto/spec/PBEKeySpec", "javax/crypto/spec/PBEParameterSpec");
    /** Static fields the interpreter may read. */
    private static final Set<String> FIELD_OWNERS = Set.of("java/nio/charset/StandardCharsets", "java/nio/ByteOrder", "java/math/BigInteger",
        "java/lang/Integer", "java/lang/Long", "java/lang/Short", "java/lang/Byte", "java/lang/Character", "java/lang/Boolean");
    /** Members of the classes above that read the environment, run a regular expression or format with the default locale. */
    private static final Set<String> REFUSED = Set.of("java/lang/Integer.getInteger", "java/lang/Long.getLong", "java/lang/Boolean.getBoolean",
        "java/lang/Math.random", "java/lang/StrictMath.random", "java/lang/String.format", "java/lang/String.formatted", "java/lang/String.matches",
        "java/lang/String.replaceAll", "java/lang/String.replaceFirst", "java/nio/charset/Charset.defaultCharset",
        "java/nio/charset/Charset.availableCharsets", "java/nio/ByteOrder.nativeOrder", "java/nio/ByteBuffer.allocateDirect",
        "java/security/MessageDigest.getProvider", "javax/crypto/Cipher.getProvider", "java/math/BigInteger.probablePrime",
        "java/math/BigInteger.nextProbablePrime", "java/math/BigInteger.isProbablePrime");
    private static final Set<String> TRANSFORMATIONS = Set.of("DES", "DESEDE", "AES", "BLOWFISH", "RC4", "ARCFOUR", "RC2",
        "PBEWITHMD5ANDDES", "PBEWITHSHA1ANDDESEDE", "PBEWITHMD5ANDTRIPLEDES");

    private PureJdk() {}

    static boolean models(String owner) { return CLASSES.contains(owner); }

    /** The JDK class of an allowlisted internal name; the platform loader cannot see the analyzed jar. */
    private static Class<?> type(String internal) {
        if (!CLASSES.contains(internal)) throw new Refusal("class " + internal);
        try { return Class.forName(internal.replace('/', '.'), true, ClassLoader.getPlatformClassLoader()); }
        catch (ClassNotFoundException missing) { throw new Refusal("class " + internal); }
    }

    private static Class<?> parameter(org.objectweb.asm.Type type) {
        return switch (type.getSort()) {
            case org.objectweb.asm.Type.INT -> int.class; case org.objectweb.asm.Type.LONG -> long.class;
            case org.objectweb.asm.Type.CHAR -> char.class; case org.objectweb.asm.Type.BYTE -> byte.class;
            case org.objectweb.asm.Type.SHORT -> short.class; case org.objectweb.asm.Type.BOOLEAN -> boolean.class;
            case org.objectweb.asm.Type.FLOAT -> float.class; case org.objectweb.asm.Type.DOUBLE -> double.class;
            case org.objectweb.asm.Type.ARRAY -> {
                if (type.getDimensions() != 1 || type.getElementType().getSort() >= org.objectweb.asm.Type.ARRAY) throw new Refusal("array parameter " + type);
                yield parameter(type.getElementType()).arrayType();
            }
            default -> type.getInternalName().equals("java/lang/Object") ? Object.class : type(type.getInternalName());
        };
    }

    static Object field(String owner, String name) {
        if (!FIELD_OWNERS.contains(owner)) throw new Refusal("field " + owner + "." + name);
        try {
            var field = type(owner).getField(name);
            if (!Modifier.isStatic(field.getModifiers())) throw new Refusal("field " + owner + "." + name);
            return fromJava(field.get(null), field.getType());
        } catch (ReflectiveOperationException missing) { throw new Refusal("field " + owner + "." + name); }
    }

    /** Calls a static or instance member; a Java exception it throws is rethrown as it is, for the caller to model. */
    static Object call(String owner, String name, String desc, Object receiver, Object[] args) throws Throwable {
        if (REFUSED.contains(owner + "." + name) || !CLASSES.contains(owner)) throw new Refusal("call " + owner + "." + name + desc);
        var types = org.objectweb.asm.Type.getArgumentTypes(desc);
        var parameters = new Class<?>[types.length]; var values = new Object[types.length];
        for (int i = 0; i < types.length; i++) { parameters[i] = parameter(types[i]); values[i] = toJava(args[i], parameters[i]); }
        guard(owner, name, desc, receiver, values);
        try {
            if (name.equals("<init>")) return type(owner).getConstructor(parameters).newInstance(values);
            Method method = type(owner).getMethod(name, parameters);
            if (Modifier.isStatic(method.getModifiers()) != (receiver == null)) throw new Refusal("call " + owner + "." + name + desc);
            if (!returns(method, desc)) throw new Refusal("return type of " + owner + "." + name);
            Object target = receiver instanceof Box box ? box.value() : receiver;
            if (target != null && !method.getDeclaringClass().isInstance(target)) throw new Refusal("receiver of " + owner + "." + name);
            Object value = fromJava(method.invoke(target, values), method.getReturnType());
            grown(target); grown(value);
            return value;
        } catch (InvocationTargetException thrown) {
            throw thrown.getCause();
        } catch (NoSuchMethodException | IllegalAccessException | InstantiationException | IllegalArgumentException unusable) {
            throw new Refusal("call " + owner + "." + name + desc);
        }
    }

    private static boolean returns(Method method, String desc) {
        return org.objectweb.asm.Type.getType(method.getReturnType()).equals(org.objectweb.asm.Type.getReturnType(desc))
            || !method.getReturnType().isPrimitive();
    }

    private static void guard(String owner, String name, String desc, Object receiver, Object[] values) {
        String member = name + desc;
        switch (owner) {
            case "java/lang/String" -> {
                if (member.equals("getBytes()[B")) ascii((String) receiver);
                if (member.equals("<init>([B)V") || member.equals("<init>([BII)V")) for (byte b : (byte[]) nonNull(values[0])) if (b < 0) throw new Refusal("default charset");
                if (name.equals("toLowerCase") || name.equals("toUpperCase")) ascii((String) receiver); // the default locale changes few letters, and i
                if (name.equals("repeat")) size((long) (int) values[0] * Math.max(1, ((String) receiver).length()));
                if (name.equals("split") && !((String) nonNull(values[0])).matches("[^\\\\.\\[\\]{}()*+?^$|]{1,16}")) throw new Refusal("regular expression");
            }
            case "java/lang/StringBuilder", "java/lang/StringBuffer" -> {
                if (Set.of("<init>(I)V", "ensureCapacity(I)V", "setLength(I)V").contains(member)) size((int) values[0]);
            }
            case "java/util/Arrays" -> {
                if (name.equals("copyOf")) size((int) values[1]);
                if (name.equals("copyOfRange")) size((long) (int) values[2] - (int) values[1]);
                if (name.startsWith("parallel") || name.equals("setAll")) throw new Refusal("call Arrays." + name);
            }
            case "java/util/Random" -> { if (member.equals("<init>()V")) throw new Refusal("unseeded Random"); }
            case "java/nio/ByteBuffer" -> { if (name.equals("allocate")) size((int) values[0]); }
            case "java/util/BitSet" -> { for (Object value : values) if (value instanceof Integer i) size(i); }
            case "java/math/BigInteger" -> {
                if (desc.contains("Ljava/util/Random;")) throw new Refusal("random BigInteger");
                if (Set.of("pow", "shiftLeft", "setBit", "flipBit").contains(name) && Math.abs((long) (int) values[0]) > MAX_BITS) throw new Refusal("BigInteger size");
            }
            case "javax/crypto/Cipher" -> {
                if (name.equals("getInstance")) transformation((String) values[0]);
                // Only decryption of the jar's own constants.
                if (name.equals("init") && (int) values[0] != javax.crypto.Cipher.DECRYPT_MODE) throw new Refusal("cipher mode " + values[0]);
            }
            case "javax/crypto/SecretKeyFactory" -> {
                if (name.equals("getInstance") && !((String) nonNull(values[0])).toUpperCase(Locale.ROOT).startsWith("PBKDF2WITHHMAC")) transformation((String) values[0]);
            }
            case "javax/crypto/spec/PBEKeySpec", "javax/crypto/spec/PBEParameterSpec" -> {
                for (int i = 0; i < values.length; i++) if (i > 0 && values[i] instanceof Integer count && count > MAX_ITERATIONS) throw new Refusal("iteration count");
            }
            default -> {
                if (name.equals("<init>")) for (Object value : values) if (value instanceof Integer capacity) size(capacity);
            }
        }
    }
    private static void transformation(String name) {
        if (!TRANSFORMATIONS.contains(((String) nonNull(name)).split("/")[0].toUpperCase(Locale.ROOT))) throw new Refusal("cipher " + name);
    }
    private static void ascii(String text) {
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) > 127) throw new Refusal("depends on the platform's defaults");
    }
    private static Object nonNull(Object value) { if (value == null) throw new Refusal("null argument"); return value; }
    private static void size(long size) { if (size > MAX_SIZE) throw new Refusal("size " + size); }
    private static void grown(Object value) {
        long size = switch (value) {
            case CharSequence text -> text.length(); case Collection<?> items -> items.size(); case Map<?,?> map -> map.size();
            case BigInteger number -> number.bitLength() / 8; case null, default -> 0;
        };
        if (size > 4L * MAX_SIZE) throw new Refusal("value too large");
    }

    /** An interpreter value as the Java argument a parameter of {@code type} takes. */
    static Object toJava(Object value, Class<?> type) {
        if (type.isPrimitive()) {
            if (type == long.class && value instanceof Long || type == float.class && value instanceof Float || type == double.class && value instanceof Double) return value;
            int i = Machine.intValue(value);
            if (type == int.class) return i;
            if (type == char.class) return (char) i;
            if (type == byte.class) return (byte) i;
            if (type == short.class) return (short) i;
            if (type == boolean.class) return i != 0;
            throw new Refusal("argument " + type);
        }
        if (value == null) return null;
        if (value instanceof Box box) value = box.value();
        else if (value instanceof Integer || value instanceof Long || value instanceof Float || value instanceof Double) throw new Refusal("primitive as an object");
        if (foreign(value)) throw new Refusal("object of the jar given to the JDK");
        if (!type.isInstance(value)) throw new Refusal("argument type " + type.getSimpleName());
        return value;
    }
    /** The interpreter's own models: they must not reach JDK code, which would see their identity or text. */
    private static boolean foreign(Object value) { return value.getClass().getName().startsWith("dev.classrevive."); }

    /** A Java result as an interpreter value: small primitives are ints, boxes stay distinct from them. */
    static Object fromJava(Object value, Class<?> type) {
        if (type.isPrimitive()) return switch (value) {
            case Character c -> (int) c; case Boolean b -> b ? 1 : 0; case Byte b -> (int) b; case Short s -> (int) s; case null -> null; default -> value;
        };
        if (value instanceof Number && !(value instanceof BigInteger) || value instanceof Character || value instanceof Boolean) return new Box(value);
        if (value instanceof Object[] array) {
            if (!(array instanceof String[])) throw new Refusal("array result");
            return new Machine.RefArray("Ljava/lang/String;", Arrays.copyOf(array, array.length, Object[].class));
        }
        if (value != null && !(value instanceof String) && !value.getClass().isArray() && !known(value)) throw new Refusal("result " + value.getClass().getSimpleName());
        return value;
    }
    private static boolean known(Object value) {
        for (String name : CLASSES) if (type(name).isInstance(value)) return true;
        return false;
    }
}
