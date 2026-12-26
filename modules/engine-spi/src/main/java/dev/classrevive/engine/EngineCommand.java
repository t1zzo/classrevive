package dev.classrevive.engine;

import java.net.JarURLConnection;
import java.nio.file.Path;
import java.util.*;

public final class EngineCommand {
    private EngineCommand() {}
    public static List<String> javaWorker(Class<?> adapter, String worker, List<String> resources, String... arguments) {
        return javaWorker(adapter, worker, resources, List.of(), arguments);
    }

    /**
     * Phase 2DO: like {@link #javaWorker(Class, String, List, String...)}, with {@code external} jars the user supplied (an
     * optional engine that is never bundled) appended to the worker's class path.
     */
    public static List<String> javaWorker(Class<?> adapter, String worker, List<String> resources, List<Path> external, String... arguments) {
        try {
            var paths = new LinkedHashSet<String>();
            paths.add(Path.of(adapter.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
            for (Path jar : external) paths.add(jar.toAbsolutePath().normalize().toString());
            for (String resource : resources) {
                var location = adapter.getClassLoader().getResource(resource);
                if (location == null || !(location.openConnection() instanceof JarURLConnection connection))
                    throw new IllegalStateException("Worker dependency missing: " + resource);
                paths.add(Path.of(connection.getJarFileURL().toURI()).toString());
            }
            var command = new ArrayList<String>();
            command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
            command.addAll(List.of("-Xmx256m", "-XX:MaxMetaspaceSize=128m", "-XX:ActiveProcessorCount=2",
                "-Dfile.encoding=UTF-8", "-cp", String.join(java.io.File.pathSeparator, paths), worker));
            command.addAll(Arrays.asList(arguments));
            return List.copyOf(command);
        } catch (Exception error) { throw new IllegalStateException("Cannot locate packaged worker dependencies", error); }
    }
    /** Worker heap cap by size of the class JAR given to a decompiler (Phase 2BB). */
    static final long SMALL_INPUT = 1L << 20, MEDIUM_INPUT = 4L << 20, LARGE_INPUT = 8L << 20, HUGE_INPUT = 16L << 20;
    static final long MIB = 1L << 20;

    /**
     * Replaces the default {@code -Xmx256m} of a decompiler command with a heap sized for its input: 256 MiB up to 1 MiB,
     * 512 MiB up to 4 MiB, 1 GiB up to 8 MiB, 2 GiB up to 16 MiB and 3 GiB above. Vineflower ran out of 256 MiB on CFR 0.152
     * (2 MiB jar, 1302 classes) and wrote stubs for different classes on each run; on a 13 MiB Android app (10,713 classes)
     * Vineflower and Procyon spent 900 s collecting garbage in 1 GiB, where Vineflower needs 124 s with more. Above 1 GiB the
     * heap is also bounded by the machine: its memory shared among the workers that run at once, never below 1 GiB.
     * An unreadable size keeps 256 MiB.
     */
    public static List<String> sizedHeap(Path input, List<String> command) {
        long size;
        try { size = java.nio.file.Files.size(input); } catch (java.io.IOException | RuntimeException error) { size = 0; }
        long heap = heapMiB(size, physicalMemory(), WorkerConcurrency.limit());
        String option = "-Xmx" + heap + "m";
        return command.stream().map(argument -> argument.equals("-Xmx256m") ? option : argument).toList();
    }

    /** The heap in MiB for an input of {@code size} bytes on a machine with {@code memory} bytes running {@code workers} at once. */
    static long heapMiB(long size, long memory, int workers) {
        long wanted = size <= SMALL_INPUT ? 256 : size <= MEDIUM_INPUT ? 512 : size <= LARGE_INPUT ? 1024 : size <= HUGE_INPUT ? 2048 : 3072;
        if (wanted <= 1024 || memory <= 0) return Math.min(wanted, 1024);
        long share = memory / MIB * 6 / 10 / Math.max(1, workers);
        return Math.max(1024, Math.min(wanted, share));
    }

    private static long physicalMemory() {
        try {
            if (java.lang.management.ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) return os.getTotalMemorySize();
        } catch (RuntimeException | LinkageError unavailable) {
            // Unknown: the old 1 GiB cap applies.
        }
        return 0;
    }

    public static List<String> javaJar(Class<?> adapter, String resource, String... arguments) {
        try {
            var location = adapter.getClassLoader().getResource(resource);
            if (location == null || !(location.openConnection() instanceof JarURLConnection connection))
                throw new IllegalStateException("Engine JAR missing: " + resource);
            Path jar = Path.of(connection.getJarFileURL().toURI());
            var command = new ArrayList<String>();
            command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
            command.addAll(List.of("-Xmx256m", "-XX:MaxMetaspaceSize=128m", "-XX:ActiveProcessorCount=2",
                "-Dfile.encoding=UTF-8", "-jar", jar.toString()));
            command.addAll(Arrays.asList(arguments));
            return List.copyOf(command);
        } catch (Exception error) {
            throw new IllegalStateException("Cannot locate packaged engine", error);
        }
    }
}
