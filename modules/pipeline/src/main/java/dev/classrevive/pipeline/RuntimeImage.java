package dev.classrevive.pipeline;

import java.io.IOException;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;

/**
 * Reads the {@code lib/modules} file of a runtime image made by jlink or jpackage (the JDK's "jimage" format, version 1.0):
 * a program shipped as modules has its classes only there. The file is parsed as data; the image's own reader
 * ({@code jrt-fs.jar}) is code of the target and is never loaded.
 *
 * <p>Layout: a 28-byte header in the byte order of the machine it was made for, a hash table (skipped: every location is
 * read), location offsets, locations (attribute streams), strings, then the resources.
 */
final class RuntimeImage {
    private RuntimeImage() {}
    static final int MAGIC = 0xCAFEDADA;
    private static final int HEADER = 28, RESOURCE_MAGIC = 0xCAFEFAFA, RESOURCE_HEADER = 29;
    private static final int MODULE = 1, PARENT = 2, BASE = 3, EXTENSION = 4, OFFSET = 5, COMPRESSED = 6, UNCOMPRESSED = 7;

    /** {@code files}: path without its module, first module wins; {@code modules}: the program's; {@code jdk}: count of the JDK's own. */
    record Contents(SortedMap<String,byte[]> files, List<String> modules, int jdk, int unreadable) {}

    static boolean is(byte[] b) { return b.length > HEADER && (order(b) != null); }
    private static ByteOrder order(byte[] b) {
        int first = ByteBuffer.wrap(b, 0, 4).getInt();
        return first == MAGIC ? ByteOrder.BIG_ENDIAN : first == Integer.reverseBytes(MAGIC) ? ByteOrder.LITTLE_ENDIAN : null;
    }
    /** The JDK's modules: what javac already has, and not the program. */
    static boolean jdk(String module) { return module.startsWith("java.") || module.startsWith("jdk.") || module.startsWith("oracle.") || module.isEmpty() || module.equals("modules") || module.equals("packages"); }

    static Contents read(byte[] b, long maxBytes) throws IOException {
        try {
            var image = ByteBuffer.wrap(b).order(order(b));
            int version = image.getInt(4), major = version >>> 16, table = image.getInt(16), locationBytes = image.getInt(20), stringBytes = image.getInt(24);
            if (major != 1) throw new IOException("Runtime image format " + major + " is not supported");
            long offsets = HEADER + 4L * table, locations = offsets + 4L * table, strings = locations + locationBytes, resources = strings + stringBytes;
            if (table < 0 || locationBytes < 0 || stringBytes < 0 || resources > b.length) throw new IOException("Truncated runtime image");
            var files = new TreeMap<String,byte[]>(); var modules = new TreeSet<String>(); var system = new HashSet<String>();
            int unreadable = 0; long total = 0;
            var found = new ArrayList<long[]>();
            for (int i = 0; i < table; i++) {
                long[] attributes = attributes(b, locations + image.getInt((int) offsets + 4 * i), strings);
                String module = string(b, strings + attributes[MODULE], resources);
                if (jdk(module)) { if (!module.isEmpty()) system.add(module); continue; }
                modules.add(module); found.add(attributes);
            }
            // By module, then position: the same input always gives the same jar.
            found.sort(Comparator.<long[],String>comparing(a -> string(b, strings + a[MODULE], resources)).thenComparingLong(a -> a[OFFSET]));
            for (long[] attributes : found) {
                String parent = string(b, strings + attributes[PARENT], resources), base = string(b, strings + attributes[BASE], resources), extension = string(b, strings + attributes[EXTENSION], resources);
                String path = (parent.isEmpty() ? "" : parent + "/") + base + (extension.isEmpty() ? "" : "." + extension);
                if (path.isEmpty() || path.equals("module-info.class") || files.containsKey(path)) continue;
                total += attributes[UNCOMPRESSED];
                if (total > maxBytes) throw new IOException("The program's modules are over the " + maxBytes + "-byte limit");
                byte[] data = resource(b, resources + attributes[OFFSET], attributes[COMPRESSED], attributes[UNCOMPRESSED], strings, resources);
                if (data == null) unreadable++; else files.put(path, data);
            }
            return new Contents(files, List.copyOf(modules), system.size(), unreadable);
        } catch (IndexOutOfBoundsException | NegativeArraySizeException | IllegalArgumentException corrupt) { throw new IOException("Corrupt runtime image", corrupt); }
    }

    /** An attribute stream: a byte with the kind (high five bits) and the value's length less one, then the value, high byte first. */
    private static long[] attributes(byte[] b, long at, long end) {
        var values = new long[8];
        while (at < end) {
            int head = b[(int) at++] & 0xff, kind = head >>> 3, length = (head & 7) + 1;
            if (kind == 0) break;
            long value = 0; for (int i = 0; i < length; i++) value = value << 8 | b[(int) at++] & 0xff;
            if (kind < values.length) values[kind] = value;
        }
        return values;
    }
    private static String string(byte[] b, long at, long end) {
        int from = Math.toIntExact(at), to = from; while (to < end && b[to] != 0) to++;
        return new String(b, from, to - from, StandardCharsets.UTF_8);
    }
    /** Undoes {@code zip} compression, in as many layers as there are; null for a method this reader does not know. */
    private static byte[] resource(byte[] b, long at, long compressed, long size, long strings, long resources) {
        int from = Math.toIntExact(at);
        if (size > Integer.MAX_VALUE - 8 || compressed < 0 || from + Math.max(compressed, compressed == 0 ? size : 0) > b.length) return null;
        if (compressed == 0) return Arrays.copyOfRange(b, from, from + (int) size);
        byte[] data = Arrays.copyOfRange(b, from, from + (int) compressed);
        for (int layer = 0; layer < 4; layer++) {
            if (data.length < RESOURCE_HEADER) return data;
            var header = ByteBuffer.wrap(data).order(ByteBuffer.wrap(data).getInt(0) == RESOURCE_MAGIC ? ByteOrder.BIG_ENDIAN : ByteOrder.LITTLE_ENDIAN);
            if (header.getInt(0) != RESOURCE_MAGIC) return data;
            long packed = header.getLong(4), unpacked = header.getLong(12); int name = header.getInt(20);
            if (!string(b, strings + name, resources).equals("zip") || packed < 0 || RESOURCE_HEADER + packed > data.length || unpacked < 0 || unpacked > Math.max(size, 1) * 2L + 1024) return null;
            var inflater = new Inflater();
            try {
                inflater.setInput(data, RESOURCE_HEADER, (int) packed);
                byte[] out = new byte[(int) unpacked]; int filled = 0;
                for (int n; filled < out.length && (n = inflater.inflate(out, filled, out.length - filled)) > 0; ) filled += n;
                if (filled != out.length) return null;
                data = out;
            } catch (DataFormatException corrupt) { return null; } finally { inflater.end(); }
        }
        return data;
    }
}
