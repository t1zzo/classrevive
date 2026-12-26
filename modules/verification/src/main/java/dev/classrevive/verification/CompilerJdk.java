package dev.classrevive.verification;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Phase 2EA: the JDK whose javac recompiles the sources. ClassRevive runs on Java 21, whose javac neither targets nor reads
 * class files of Java 22 and later; for those, the compiler workers run on a newer JDK that is already installed. Every other
 * input keeps the running JDK, so its results do not depend on what else is installed. Nothing is downloaded.
 *
 * <p>A newer JDK is looked up in {@code -Dclassrevive.jdk} and {@code CLASSREVIVE_JDK} (one JDK's folder), then in
 * {@code JAVA_HOME}, {@code JDK_HOME} and the {@code JAVA_HOME_<version>_<arch>} variables of CI machines, then in the usual
 * install folders. A folder counts when its {@code release} file names the version and it has {@code bin/java} and javac's
 * {@code lib/ct.sym} (a JRE has none). A JDK the user named wins when it is new enough; otherwise the oldest that is.
 * {@code none} in place of a folder turns the lookup off.
 */
public final class CompilerJdk {
    private CompilerJdk() {}

    public static final String PROPERTY = "classrevive.jdk", VARIABLE = "CLASSREVIVE_JDK";
    /** The newest release ASM 9.11.1 reads (the round trip parses what javac writes). */
    static final int NEWEST = 28;
    private static final Pattern VERSION = Pattern.compile("JAVA_VERSION=\"(?:1\\.)?(\\d+)[^\"]*\"");

    /** An installed JDK: its folder, its feature release and where it was found. */
    public record Jdk(Path home, int feature, String foundBy) {}

    static int running() { return Runtime.version().feature(); }

    /** The JDK that compiles for {@code release}: the running one up to its own release, else an installed newer one. */
    public static Optional<Jdk> forRelease(int release) {
        if (release <= running()) return Optional.of(new Jdk(Path.of(System.getProperty("java.home")), running(), "the running JDK"));
        return release > NEWEST ? Optional.empty() : newer(release);
    }

    /** The java launcher for a compiler worker; only called for a release {@link CompilerVerifier#release} accepted. */
    static String java(int release) {
        return launcher(forRelease(release).orElseThrow(() -> new IllegalStateException("No JDK for release " + release)).home()).toString();
    }

    // One lookup per release and setting: a job starts dozens of compiler workers.
    private static final Map<String,Optional<Jdk>> FOUND = new java.util.concurrent.ConcurrentHashMap<>();

    private static Optional<Jdk> newer(int release) {
        String named = System.getProperty(PROPERTY);
        return FOUND.computeIfAbsent(release + "|" + named, key -> {
            if ("none".equals(named) || named == null && "none".equals(System.getenv(VARIABLE))) return Optional.empty();
            for (var own : new String[][] {{named, "-D" + PROPERTY}, {System.getenv(VARIABLE), VARIABLE}}) {
                var jdk = own[0] == null || own[0].isBlank() ? Optional.<Jdk>empty() : read(own[0], own[1]);
                if (jdk.isPresent() && jdk.get().feature() >= release) return jdk;
            }
            return choose(installed(), release);
        });
    }

    /** The oldest JDK that is new enough: its javac is the closest to the one that built the classes. */
    static Optional<Jdk> choose(List<Jdk> installed, int release) {
        return installed.stream().filter(jdk -> jdk.feature() >= release).min(Comparator.comparingInt(Jdk::feature));
    }

    private static List<Jdk> installed() {
        var found = new ArrayList<Jdk>();
        var environment = new TreeMap<>(System.getenv());
        environment.forEach((name, value) -> {
            if (name.equals("JAVA_HOME") || name.equals("JDK_HOME") || name.matches("JAVA_HOME_\\d+_\\w+")) read(value, name).ifPresent(found::add);
        });
        for (var folder : folders(environment, System.getProperty("user.home"))) found.addAll(inside(folder));
        return found;
    }

    /** The folders installers and version managers put JDKs in, one JDK per subfolder. */
    static List<Path> folders(Map<String,String> environment, String home) {
        var names = new LinkedHashSet<String>();
        for (String variable : List.of("ProgramFiles", "ProgramW6432", "LOCALAPPDATA")) {
            String root = environment.get(variable);
            if (root == null || root.isBlank()) continue;
            if (variable.equals("LOCALAPPDATA")) root += "\\Programs";
            for (String vendor : List.of("Java", "Eclipse Adoptium", "Microsoft", "Zulu", "Amazon Corretto", "BellSoft", "OpenJDK", "Semeru", "SapMachine"))
                names.add(root + "\\" + vendor);
        }
        names.addAll(List.of("/usr/lib/jvm", "/usr/java", "/opt/java", "/Library/Java/JavaVirtualMachines"));
        if (home != null) for (String folder : List.of(".jdks", ".gradle/jdks", ".sdkman/candidates/java", "Library/Java/JavaVirtualMachines", ".local/share/mise/installs/java", ".asdf/installs/java"))
            names.add(home + "/" + folder);
        var paths = new ArrayList<Path>();
        for (String name : names) {
            try { paths.add(Path.of(name)); } catch (InvalidPathException other) { /* another system's folder */ }
        }
        return paths;
    }

    static List<Jdk> inside(Path folder) {
        if (!Files.isDirectory(folder)) return List.of();
        try (Stream<Path> children = Files.list(folder)) {
            var found = new ArrayList<Jdk>();
            for (Path child : children.limit(200).sorted().toList()) read(child.toString(), folder.toString()).ifPresent(found::add);
            return found;
        } catch (IOException | RuntimeException unreadable) {
            return List.of();
        }
    }

    /** The JDK in {@code folder} (or in its {@code Contents/Home}, as macOS installs it); empty when it is not one. */
    static Optional<Jdk> read(String folder, String foundBy) {
        try {
            Path home = Path.of(folder).toAbsolutePath().normalize();
            if (Files.isDirectory(home.resolve("Contents/Home"))) home = home.resolve("Contents/Home");
            Path release = home.resolve("release");
            if (!Files.isRegularFile(release) || Files.size(release) > 1024 * 1024) return Optional.empty();
            if (!Files.isRegularFile(launcher(home)) || !Files.isRegularFile(home.resolve("lib/ct.sym"))) return Optional.empty();
            var version = VERSION.matcher(Files.readString(release, StandardCharsets.UTF_8));
            return version.find() ? Optional.of(new Jdk(home, Integer.parseInt(version.group(1)), foundBy)) : Optional.empty();
        } catch (IOException | RuntimeException unreadable) {
            return Optional.empty();
        }
    }

    private static Path launcher(Path home) {
        Path unix = home.resolve("bin").resolve("java"), windows = home.resolve("bin").resolve("java.exe");
        return Files.isRegularFile(windows) ? windows : unix;
    }
}
