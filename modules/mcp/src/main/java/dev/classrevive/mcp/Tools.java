package dev.classrevive.mcp;

import dev.classrevive.bytecode.*;
import dev.classrevive.bytecode.ReferenceIndex.Ref;
import dev.classrevive.pipeline.*;
import dev.classrevive.workbench.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.regex.*;

/**
 * The tools an agent sees. Each answers in short plain text with the evidence next to the answer, in pages, and says what
 * to call next when something is missing. Jobs write only new folders; {@code check_source} saves only under
 * {@code revised/} of a result. No tool runs anything from the analyzed file.
 */
final class Tools {
    /** A mistake the caller can fix; its message is the tool's answer, marked as an error. */
    static final class Problem extends RuntimeException { Problem(String message) { super(message, null, false, false); } }
    private interface Body { String run(Args args, McpServer.Progress progress) throws IOException, InterruptedException; }
    private record Tool(Map<String,Object> definition, Set<String> parameters, Body body) {}

    static final int MAX_CHARS = 40_000, DEFAULT_WAIT = 45, MAX_WAIT = 600;
    private final Map<String,Tool> tools = new LinkedHashMap<>();
    private final ServerOptions options; private final Jobs jobs = new Jobs(); private final Results results = new Results();

    Tools(ServerOptions options) {
        this.options = options;
        String result = "Absolute path of the result folder decompile gave", type = "Class name: a.b.C, a.b.C$Nested or a unique simple name";
        add("identify", "Identify a file", "Say what a file is, from its bytes: class, jar, Spring Boot, war, Android app, an exe with Java inside or something else, and whether it can be decompiled. Also names obfuscation in a .jar or .class.", true, this::identify,
            required("path", "string", "Absolute path of the file, or of a folder of class files"));
        add("decompile", "Decompile", "Recover the Java sources of a file with several engines, undo recognized obfuscation, recompile and compare with the original bytecode. Returns the overview of the result, or a job id for job_status when it takes longer than wait_seconds. Never overwrites: each job writes a new folder.", false, this::decompile,
            required("path", "string", "Absolute path of a .jar, .class, .war, .ear, .jmod, .aar, .apk, .dex, .aab, .tar.gz or other file that holds Java, or of a folder of class files such as build/classes"),
            optional("output", "string", "Absolute path of a new folder for the result. Default: a new one in the server's results folder"),
            optional("engines", "string", "Comma-separated: cfr, vineflower, procyon, jadx, or all. More engines: better and slower. Default: cfr,vineflower"),
            optional("classpath", "strings", "Absolute paths of up to 16 library jars the file needs to compile"),
            optional("entry", "string", "For a bundle of jars: the nested jar to decompile"),
            optional("deobfuscate", "boolean", "Undo recognized obfuscation first. Default: true"),
            optional("infer_names", "string", "Guess readable names for obfuscated ones, marked as inferred: off, high, medium or low (the least confidence kept). Default: off"),
            optional("timeout_seconds", "integer", "Limit per engine and compile attempt, 1 to 3600. Default: 120; raise it for large files"),
            optional("wait_seconds", "integer", "How long to wait before returning a job id, 0 to 600. Default: 45"));
        add("job_status", "Job status", "Follow a decompile job: waits for it to end, up to wait_seconds, then returns the overview or its current step.", true, this::jobStatus,
            required("job_id", "string", "The id decompile returned"), optional("wait_seconds", "integer", "0 to 600. Default: 45"));
        add("cancel_job", "Cancel a job", "Stop a decompile job that is queued or running.", false, this::cancelJob, required("job_id", "string", "The id decompile returned"));
        add("overview", "Overview of a result", "What a result holds and how far to trust it: compilation, trust levels, engines, obfuscation and its reversal, entry points, packages, missing libraries.", true, (args, progress) -> overview(result(args)),
            required("result", "string", result));
        add("list_classes", "List classes", "List classes with their trust level and measured methods.", true, this::listClasses,
            required("result", "string", result), optional("query", "string", "Text the class name contains, any letter case"),
            optional("package", "string", "Only this package and those below it, such as com.acme"),
            optional("level", "string", "Only one trust level: EXACT, CLOSE, PER_FILE, PARTIAL or UNVERIFIED"),
            optional("offset", "integer", "Classes to skip. Default: 0"), optional("limit", "integer", "1 to 1000. Default: 200"));
        add("read_source", "Read source", "Read a class's Java source with line numbers, its trust level, compile errors and the methods that are not proved.", true, this::readSource,
            required("result", "string", result), required("class", "string", type), optional("method", "string", "Only this method (<init> for constructors)"),
            optional("engine", "string", "A version other than the selected one: cfr, vineflower, procyon, jadx, or revised for one saved by check_source"),
            optional("start_line", "integer", "First line. Default: 1"), optional("max_lines", "integer", "1 to 2000. Default: 600"));
        add("read_bytecode", "Read bytecode", "Read a class's bytecode as text: the truth when a decompiled method is in doubt.", true, this::readBytecode,
            required("result", "string", result), required("class", "string", type), optional("method", "string", "Only methods with this name"));
        add("outline", "Class outline", "A class's superclass, interfaces, subclasses, fields and methods with descriptors, and how each method was measured.", true, this::outline,
            required("result", "string", result), required("class", "string", type));
        add("search", "Search", "Search the selected sources line by line (text, strings, API calls), or the names of classes, methods and fields.", true, this::search,
            required("result", "string", result), required("query", "string", "Text, or a Java regular expression with regex"),
            optional("in", "string", "sources or names. Default: sources"), optional("regex", "boolean", "Default: false"), optional("case_sensitive", "boolean", "Default: false"),
            optional("package", "string", "Only this package and those below it"), optional("offset", "integer", "Matches to skip. Default: 0"), optional("limit", "integer", "1 to 500. Default: 100"));
        add("usages", "Find usages", "Where a class, method or field is used, read from the bytecode. Works for the file's classes and for library ones, such as java.lang.Runtime exec.", true, this::usages,
            required("result", "string", result), required("class", "string", "Class name, of the file or of a library (full name)"), optional("member", "string", "Method or field name. Without it: uses of the class"),
            optional("descriptor", "string", "One overload, such as (I)V"), optional("offset", "integer", "Default: 0"), optional("limit", "integer", "1 to 500. Default: 100"));
        add("callers", "Call tree", "Who calls a method, who calls those, and so on.", true, this::callers,
            required("result", "string", result), required("class", "string", type), required("method", "string", "Method name (<init> for constructors)"),
            optional("descriptor", "string", "One overload, such as (I)V"), optional("depth", "integer", "1 to 8. Default: 3"));
        add("api_calls", "Library calls by purpose", "What the program reaches outside itself, by purpose (network, processes, files, reflection, class loading, crypto, native code, databases, serialization), with counts and callers. A static clue, not proof that the code runs.", true, this::apiCalls,
            required("result", "string", result), optional("category", "string", "One purpose, in detail: " + String.join(", ", API.keySet())));
        add("compile_errors", "Compile errors", "The compile errors left in the selected sources, by file.", true, this::compileErrors,
            required("result", "string", result), optional("class", "string", "Only this class's file"), optional("limit", "integer", "1 to 1000. Default: 100"));
        add("check_source", "Check a repaired source", "Compile a new version of a class's file against the original classes and compare every method with the original bytecode. Give the whole file in `source`, or `edits` to the current version. Proves or refutes a repair; the result itself is not changed.", false, this::checkSource,
            required("result", "string", result), required("class", "string", type), optional("source", "string", "The complete new text of the file"),
            optional("edits", "edits", "Replacements to the current version, applied in order; each `old` must occur exactly once"),
            optional("engine", "string", "The version `edits` start from. Default: revised when it exists, else the selected one"),
            optional("classpath", "strings", "Absolute paths of more library jars"), optional("save", "boolean", "Keep this version in the result's revised/sources folder when it compiles. Default: false"));
        add("rename", "Rename classes and members", "Write a copy of a .jar with readable names, then decompile that copy. Rules, one per item: `class com.acme.a=com.acme.Login` (same package; its nested classes follow), `method com.acme.a#x(I)V=load`, `field com.acme.a#y=count` (private members only; owners by their old name). The names are guesses, not recovered originals.", false, this::rename,
            required("path", "string", "Absolute path of the .jar, or of a result folder (its classes are renamed)"), required("rules", "strings", "Rename rules"),
            optional("output", "string", "Absolute path of a new folder. Default: a new one in the server's results folder"));
    }

    // ------------------------------------------------------------------ definitions and arguments

    private record Parameter(String name, String type, String description, boolean required) {}
    private static Parameter required(String name, String type, String description) { return new Parameter(name, type, description, true); }
    private static Parameter optional(String name, String type, String description) { return new Parameter(name, type, description, false); }

    private void add(String name, String title, String description, boolean readOnly, Body body, Parameter... parameters) {
        var properties = new LinkedHashMap<String,Object>(); var names = new LinkedHashSet<String>(); var needed = new ArrayList<Object>();
        for (var parameter : parameters) {
            var schema = new LinkedHashMap<String,Object>();
            switch (parameter.type()) {
                case "strings" -> { schema.put("type", "array"); schema.put("items", Map.of("type", "string")); }
                case "edits" -> {
                    var item = new LinkedHashMap<String,Object>(); item.put("type", "object");
                    var fields = new LinkedHashMap<String,Object>(); fields.put("old", Map.of("type", "string")); fields.put("new", Map.of("type", "string"));
                    item.put("properties", fields); item.put("required", List.of("old", "new")); schema.put("type", "array"); schema.put("items", item);
                }
                default -> schema.put("type", parameter.type());
            }
            schema.put("description", parameter.description()); properties.put(parameter.name(), schema); names.add(parameter.name());
            if (parameter.required()) needed.add(parameter.name());
        }
        var input = new LinkedHashMap<String,Object>(); input.put("type", "object"); input.put("properties", properties); input.put("required", needed); input.put("additionalProperties", false);
        var hints = new LinkedHashMap<String,Object>(); hints.put("title", title); hints.put("readOnlyHint", readOnly); hints.put("destructiveHint", false); hints.put("openWorldHint", false);
        var definition = new LinkedHashMap<String,Object>(); definition.put("name", name); definition.put("title", title); definition.put("description", description); definition.put("inputSchema", input); definition.put("annotations", hints);
        tools.put(name, new Tool(definition, names, body));
    }
    List<Object> list() { return tools.values().stream().map(tool -> (Object) tool.definition()).toList(); }
    boolean has(String name) { return tools.containsKey(name); }
    void close() { jobs.close(); }

    String call(String name, Map<String,Object> arguments, McpServer.Progress progress) throws IOException, InterruptedException {
        var tool = tools.get(name);
        for (String given : arguments.keySet()) if (!tool.parameters().contains(given)) throw new Problem("Unknown argument: " + given + ". Takes: " + String.join(", ", tool.parameters()));
        try { return tool.body().run(new Args(arguments), progress); }
        catch (IllegalArgumentException invalid) { throw new Problem(String.valueOf(invalid.getMessage())); }
    }

    private record Args(Map<String,Object> values) {
        String text(String name) { String value = optional(name); if (value == null || value.isBlank()) throw new Problem("Missing argument: " + name); return value; }
        String optional(String name) {
            Object value = values.get(name); if (value == null) return null;
            if (value instanceof String text) return text;
            throw new Problem(name + " must be a string");
        }
        boolean flag(String name, boolean otherwise) {
            Object value = values.get(name); if (value == null) return otherwise;
            if (value instanceof Boolean flag) return flag;
            throw new Problem(name + " must be true or false");
        }
        int number(String name, int otherwise, int least, int most) {
            Object value = values.get(name); if (value == null) return otherwise;
            if (!(value instanceof Number number) || number.doubleValue() != Math.rint(number.doubleValue())) throw new Problem(name + " must be a whole number");
            if (number.doubleValue() < least || number.doubleValue() > most) throw new Problem(name + " must be " + least + " to " + most);
            return number.intValue();
        }
        List<String> texts(String name) {
            Object value = values.get(name); if (value == null) return List.of();
            if (!(value instanceof List<?> list) || !list.stream().allMatch(String.class::isInstance)) throw new Problem(name + " must be a list of strings");
            return list.stream().map(String.class::cast).toList();
        }
    }
    private Results.Result result(Args args) throws IOException {
        Path folder = options.allowed(args.text("result"));
        return results.get(folder);
    }
    private List<Path> jars(Args args) throws IOException {
        var jars = new ArrayList<Path>();
        for (String text : args.texts("classpath")) { Path jar = options.allowed(text); if (!Files.isRegularFile(jar)) throw new Problem("Library not found: " + jar); jars.add(jar); }
        return RequestLimits.dependencies(jars);
    }
    private Path input(Args args) throws IOException {
        Path path = options.allowed(args.text("path"));
        if (InputIdentifier.classFolder(path)) return path;
        if (Files.isDirectory(path)) throw new Problem("This folder is not one program (no class files in folders below it, or jars at its top). Give one file: " + path);
        if (!Files.isRegularFile(path)) throw new Problem("File not found: " + path);
        return path;
    }
    private Path output(Args args, Path input, String suffix) throws IOException {
        if (args.optional("output") != null) {
            Path output = options.allowed(args.text("output"));
            if (Files.exists(output, LinkOption.NOFOLLOW_LINKS)) throw new Problem("The output folder already exists; name a new one: " + output);
            Files.createDirectories(output.getParent()); return output;
        }
        Files.createDirectories(options.results());
        String name = input.getFileName().toString().replaceAll("(?i)\\.[a-z0-9]{1,5}$", "").replaceAll("[^A-Za-z0-9._-]", "_");
        synchronized (this) {
            Path output = options.results().resolve(name + "-" + suffix);
            for (int n = 2; Files.exists(output, LinkOption.NOFOLLOW_LINKS) || taken.contains(output); n++) output = options.results().resolve(name + "-" + suffix + "-" + n);
            taken.add(output); return output;
        }
    }
    private final Set<Path> taken = new HashSet<>();

    /** Target text on one line: control and format characters escaped, long lines cut. */
    static String clean(String text) {
        var out = new StringBuilder();
        for (int i = 0; i < text.length() && out.length() < 1000; i++) {
            char c = text.charAt(i);
            if (c == '\t') out.append(c); else if (Character.isISOControl(c) || Character.getType(c) == Character.FORMAT) out.append(String.format("\\u%04x", (int) c)); else out.append(c);
        }
        return out.length() >= 1000 ? out + " ... (line cut)" : out.toString();
    }
    private static String page(int shown, int offset, int total, String what) {
        return offset + shown < total ? "\n(" + what + " " + (offset + 1) + "-" + (offset + shown) + " of " + total + "; continue with offset " + (offset + shown) + ")" : "";
    }

    // ------------------------------------------------------------------ jobs

    private String identify(Args args, McpServer.Progress progress) throws IOException {
        Path path = input(args);
        var identification = InputIdentifier.identify(path);
        var out = new StringBuilder(); identification.text().lines().forEach(line -> out.append(clean(line)).append('\n'));
        out.append(identification.javaAvailable() ? "decompile can take this file.\n" : "There is no Java here that decompile can take.\n");
        if (InputIdentifier.direct(path)) {
            var check = ObfuscationCheck.analyze(path);
            out.append("Obfuscation: ").append(clean(check.summary())).append('\n');
            for (var technique : check.techniques()) out.append("  ").append(technique.label()).append(": ").append(technique.classes()).append(" classes\n");
        }
        return out.toString();
    }
    private String decompile(Args args, McpServer.Progress progress) throws IOException, InterruptedException {
        Path input = input(args); int wait = args.number("wait_seconds", DEFAULT_WAIT, 0, MAX_WAIT);
        var engines = EngineRegistry.parse(args.optional("engines") == null ? "cfr,vineflower" : args.text("engines").replace(" ", ""));
        var timeout = RequestLimits.timeoutSeconds(args.number("timeout_seconds", 120, RequestLimits.MIN_TIMEOUT_SECONDS, RequestLimits.MAX_TIMEOUT_SECONDS));
        var classpath = jars(args); Path output = output(args, input, "classrevive");
        var job = jobs.submit(new DecompileRequest(input, output, engines, timeout, classpath, null, true, args.optional("entry"), args.flag("deobfuscate", true), args.optional("infer_names")));
        Jobs.await(job, wait, progress);
        return report(job);
    }
    private String jobStatus(Args args, McpServer.Progress progress) throws IOException, InterruptedException {
        var job = jobs.get(args.text("job_id")); Jobs.await(job, args.number("wait_seconds", DEFAULT_WAIT, 0, MAX_WAIT), progress); return report(job);
    }
    private String cancelJob(Args args, McpServer.Progress progress) throws InterruptedException {
        var job = jobs.get(args.text("job_id")); if (job.ended()) return job.id + " had already ended: " + job.state;
        jobs.cancel(job); Jobs.await(job, 20, progress); return job.id + ": " + (job.ended() ? job.state : "stopping");
    }
    private String report(Jobs.Job job) throws IOException, InterruptedException {
        return switch (job.state) {
            case DONE -> job.id + " done in " + job.seconds() + " s.\n" + overview(results.get(job.output()));
            case FAILED -> throw new Problem(job.id + " failed: " + job.failure);
            case CANCELLED -> job.id + " was cancelled.";
            default -> job.id + " " + job.state + " for " + job.seconds() + " s: " + job.step + ".\nresult (when done): " + job.output() + "\nCall job_status with job_id \"" + job.id + "\" to wait for it.";
        };
    }

    // ------------------------------------------------------------------ results

    private String overview(Results.Result result) throws IOException, InterruptedException {
        var index = result.index; var summary = index.summary(); var out = new StringBuilder();
        out.append("result: ").append(result.folder()).append('\n');
        out.append("Compiles as a whole: ").append(summary.compilation().equals("COMPILED") ? "yes" : summary.compilation() + ", " + summary.errors() + " errors (compile_errors lists them)")
            .append("; signatures ").append(summary.matchedSymbols()).append('/').append(summary.expectedSymbols()).append("; behavior not verified by running it.\n");
        if (index.levelsAvailable()) {
            out.append("Classes: ").append(index.classes().size()); index.levelCounts().forEach((level, count) -> { if (count > 0) out.append(", ").append(level).append(' ').append(count); }); out.append('\n');
            int same = 0, different = 0; for (var entry : index.classes().values()) { same += entry.identical() + entry.equivalent(); different += entry.different(); }
            if (same + different > 0) out.append("Methods compared with the original bytecode: ").append(same).append(" of ").append(same + different).append(" do the same\n");
        }
        if (index.compiler() != null) out.append("Written in ").append(index.compiler().language()).append(index.compiler().javacAtLeast() > 0 ? ", compiled by javac " + index.compiler().javacAtLeast() + " or later" : "").append('\n');
        out.append("Engines: ").append(String.join(", ", index.engines().stream().map(engine -> engine.id() + " " + engine.status() + " (" + engine.sourceFiles() + " files)").toList())).append("; selected: ").append(summary.selectedCandidate()).append('\n');
        if (index.obfuscation() != null) {
            var found = index.obfuscation();
            out.append("Obfuscation: ").append(found.techniques().isEmpty() ? "none found" : clean(String.join(", ", found.techniques().stream().map(ResultIndex.Technique::label).toList()))
                + (found.top() == null ? "" : "; suggests " + found.top().obfuscator() + " (" + found.top().confidence() + ", " + found.top().score() + "/100)")).append('\n');
        }
        if (index.reversal() != null) out.append("Reversal: ").append(clean(index.reversal().summary())).append('\n');
        var references = result.references(); var entries = new ArrayList<String>();
        for (var type : references.classes().values()) for (var method : type.methods()) if (method.name().equals("main") && method.descriptor().equals("([Ljava/lang/String;)V") && method.isStatic()) entries.add(Results.dotted(type.name()));
        String manifest = mainClass(result.folder());
        if (manifest != null) out.append("Main-Class: ").append(clean(manifest)).append('\n');
        if (!entries.isEmpty()) out.append("Classes with main: ").append(clean(String.join(", ", entries.stream().limit(20).toList()))).append(entries.size() > 20 ? ", ..." : "").append('\n');
        var packages = new TreeMap<String,Integer>();
        for (String name : index.classes().keySet()) { int slash = name.lastIndexOf('/'); packages.merge(slash < 0 ? "(default)" : Results.dotted(name.substring(0, slash)), 1, Integer::sum); }
        out.append("Packages (").append(packages.size()).append("): ").append(clean(String.join(", ", packages.entrySet().stream().sorted(Map.Entry.<String,Integer>comparingByValue().reversed()).limit(25).map(e -> e.getKey() + " " + e.getValue()).toList()))).append(packages.size() > 25 ? ", ..." : "").append('\n');
        var missing = new TreeMap<String,Integer>();
        for (var target : references.targets()) if (target.isClass()) {
            String owner = target.owner(); if (owner.startsWith("[") || references.classes().containsKey(owner) || jdk(owner)) continue;
            int slash = owner.lastIndexOf('/'); missing.merge(slash < 0 ? owner : Results.dotted(owner.substring(0, slash)), 1, Integer::sum);
        }
        if (!missing.isEmpty()) out.append("Library packages it uses that are not in the file (pass their jars as classpath for better proof): ").append(clean(String.join(", ", missing.keySet().stream().limit(25).toList()))).append(missing.size() > 25 ? ", ..." : "").append('\n');
        for (var notice : index.notices().stream().limit(5).toList()) out.append("Notice: ").append(clean(notice.code() + " " + notice.entry() + ": " + notice.message())).append('\n');
        if (Files.isDirectory(result.revised())) out.append("Versions saved by check_source: revised/sources (engine \"revised\")\n");
        return out.toString();
    }
    private static boolean jdk(String owner) { return Stream.any(owner, "java/", "javax/", "jdk/", "sun/", "com/sun/", "org/w3c/dom/", "org/xml/sax/", "org/ietf/jgss/"); }
    private static final class Stream { static boolean any(String text, String... prefixes) { for (String prefix : prefixes) if (text.startsWith(prefix)) return true; return false; } }
    private static String mainClass(Path folder) {
        Path jar = folder.resolve("input.jar");
        if (!Files.isRegularFile(jar)) return null;
        try (var file = new java.util.jar.JarFile(jar.toFile(), false)) { return file.getManifest() == null ? null : file.getManifest().getMainAttributes().getValue("Main-Class"); }
        catch (IOException | RuntimeException unreadable) { return null; }
    }
    private static boolean inPackage(String name, String wanted) {
        if (wanted == null || wanted.isBlank()) return true;
        String path = wanted.strip().replace('.', '/').replaceAll("/+$", ""); return name.startsWith(path + "/");
    }
    private String listClasses(Args args, McpServer.Progress progress) throws IOException {
        var result = result(args); String query = args.optional("query"), wanted = args.optional("package"), level = args.optional("level");
        ResultIndex.Level only = null;
        if (level != null) try { only = ResultIndex.Level.valueOf(level.toUpperCase(Locale.ROOT)); } catch (IllegalArgumentException unknown) { throw new Problem("level is one of " + Arrays.toString(ResultIndex.Level.values())); }
        int offset = args.number("offset", 0, 0, Integer.MAX_VALUE), limit = args.number("limit", 200, 1, 1000);
        var matches = new ArrayList<ResultIndex.ClassEntry>();
        for (var entry : result.index.classes().values()) {
            if (only != null && entry.level() != only || !inPackage(entry.className(), wanted)) continue;
            if (query != null && !Results.dotted(entry.className()).toLowerCase(Locale.ROOT).contains(query.strip().replace('/', '.').toLowerCase(Locale.ROOT))) continue;
            matches.add(entry);
        }
        if (matches.isEmpty()) return "No class matches.";
        var out = new StringBuilder("class | trust | methods proved | source from\n"); int shown = 0;
        for (var entry : matches.stream().skip(offset).limit(limit).toList()) {
            String original = result.index.originalName(entry.className()); int bodies = entry.identical() + entry.equivalent() + entry.different();
            out.append(clean(Results.dotted(entry.className()))).append(original.equals(entry.className()) ? "" : " (in the file: " + clean(original) + ")").append(" | ").append(entry.level() == null ? "?" : entry.level())
                .append(" | ").append(bodies == 0 ? "-" : entry.identical() + entry.equivalent() + "/" + bodies).append(" | ").append(entry.origin()).append('\n'); shown++;
        }
        return out + page(shown, offset, matches.size(), "classes");
    }

    /** The version of a class's file a caller names: the job's selection, one engine's, or the one check_source saved. */
    private Path source(Results.Result result, String name, String engine) {
        if ("revised".equals(engine)) {
            Path file = result.revised().resolve(result.index.classes().get(name).file()).normalize();
            if (file.startsWith(result.revised()) && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return file;
            throw new Problem("No saved version of this class; check_source with save writes one.");
        }
        String candidate = engine == null ? ResultIndex.SELECTION : engine;
        if (!result.index.candidates().contains(candidate)) throw new Problem("No sources from " + candidate + ". This result has: " + String.join(", ", result.index.candidates()));
        return result.index.source(name, candidate).orElseThrow(() -> new Problem(candidate + " wrote no source for " + Results.dotted(name) + ". Try another engine (" + String.join(", ", result.index.candidates()) + ") or read_bytecode."));
    }
    private String readSource(Args args, McpServer.Progress progress) throws IOException {
        var result = result(args); String name = result.className(args.text("class")), engine = args.optional("engine"), method = args.optional("method");
        var entry = result.index.classes().get(name); Path file = source(result, name, engine);
        String text = Files.readString(file, StandardCharsets.UTF_8); var lines = text.split("\n", -1);
        var out = new StringBuilder("// ").append(clean(entry.file())).append(" | from ").append(engine == null ? entry.origin() : engine).append(" | ").append(lines.length).append(" lines");
        if (engine == null || engine.equals(ResultIndex.SELECTION)) {
            out.append(" | trust ").append(entry.level() == null ? "unknown" : entry.level()).append('\n');
            if (!entry.differentMethods().isEmpty()) out.append("// not proved to match the bytecode: ").append(clean(String.join(", ", entry.differentMethods().stream().limit(40).toList()))).append(entry.differentMethods().size() > 40 ? ", ..." : "").append('\n');
            var errors = result.index.diagnostics(entry.file());
            for (var error : errors.stream().limit(10).toList()) out.append("// compile error, line ").append(error.line()).append(": ").append(clean(error.message())).append('\n');
            if (errors.size() > 10) out.append("// ... ").append(errors.size() - 10).append(" more compile errors\n");
        } else out.append(" | trust levels are measured on the selected version; check_source measures this one\n");
        if (method != null) {
            String declared = method.contains("(") ? method.substring(0, method.indexOf('(')) : method;
            if (declared.equals("<init>")) { String simple = Results.simple(name); declared = simple.substring(simple.lastIndexOf('$') + 1); }
            var ranges = SourceMethods.find(text, declared);
            if (ranges.isEmpty()) throw new Problem("No method " + method + " with a body found in " + entry.file() + ". Read the whole class, or read_bytecode.");
            for (var range : ranges) { lines(out, lines, range.from(), range.to()); out.append('\n'); }
            return out.toString();
        }
        int from = args.number("start_line", 1, 1, Integer.MAX_VALUE), most = args.number("max_lines", 600, 1, 2000);
        if (from > lines.length) throw new Problem("The file has " + lines.length + " lines.");
        int last = lines(out, lines, from, Math.min(lines.length, from + most - 1));
        if (last < lines.length) out.append("(continue with start_line ").append(last + 1).append(")\n");
        return out.toString();
    }
    /** Numbered lines while they fit; the last one written. */
    private static int lines(StringBuilder out, String[] lines, int from, int to) {
        for (int i = from; i <= to; i++) { if (i > from && out.length() > MAX_CHARS) return i - 1; out.append(i).append('\t').append(clean(lines[i - 1].stripTrailing())).append('\n'); }
        return to;
    }
    private String readBytecode(Args args, McpServer.Progress progress) throws IOException {
        var result = result(args); String name = result.className(args.text("class")), method = args.optional("method"); byte[] bytes;
        try (var zip = new java.util.zip.ZipFile(result.folder().resolve("classes.jar").toFile())) {
            var entry = zip.getEntry(name + ".class"); if (entry == null) throw new Problem("classes.jar has no " + name);
            try (var in = zip.getInputStream(entry)) { bytes = in.readNBytes(16 * 1024 * 1024); }
        }
        String text = ClassText.disassemble(bytes, 8_000_000);
        if (method != null) {
            String wanted = method.contains("(") ? method : method + "("; var out = new StringBuilder();
            // TraceClassVisitor separates members with a blank line and indents their header by two.
            for (String block : text.split("\n\\s*\n")) if (block.lines().filter(line -> line.startsWith("  ") && !line.startsWith("   ") && !line.startsWith("  //") && !line.startsWith("  @")).anyMatch(line -> line.contains(" " + wanted) || line.startsWith("  " + wanted))) out.append(block).append("\n\n");
            if (out.isEmpty()) throw new Problem("No method " + method + " in " + Results.dotted(name) + ". outline lists them.");
            text = out.toString();
        }
        return text.length() <= MAX_CHARS ? text : text.substring(0, MAX_CHARS) + "\n(cut at " + MAX_CHARS + " characters; name a method)";
    }
    private String outline(Args args, McpServer.Progress progress) throws IOException, InterruptedException {
        var result = result(args); String name = result.className(args.text("class")); var entry = result.index.classes().get(name); var references = result.references();
        var type = references.declaration(name).orElseThrow(() -> new Problem("No bytecode for " + name));
        var out = new StringBuilder((java.lang.reflect.Modifier.toString(type.access() & 0x7611) + " ").stripLeading()).append(clean(Results.dotted(name))).append(" | trust ").append(entry.level() == null ? "unknown" : entry.level()).append('\n');
        if (type.superName() != null && !type.superName().equals("java/lang/Object")) out.append("extends ").append(clean(Results.dotted(type.superName()))).append('\n');
        if (!type.interfaces().isEmpty()) out.append("implements ").append(clean(String.join(", ", type.interfaces().stream().map(Results::dotted).toList()))).append('\n');
        var below = references.subtypes(name); if (!below.isEmpty()) out.append("subtypes (").append(below.size()).append("): ").append(clean(String.join(", ", below.stream().limit(20).map(Results::dotted).toList()))).append('\n');
        out.append("fields:\n"); for (var field : type.fields()) out.append("  ").append(member(field)).append('\n');
        out.append("methods:\n"); for (var method : type.methods()) { var outcome = entry.methods().get(method.name() + method.descriptor()); out.append("  ").append(member(method)).append(outcome == null ? "" : " | " + outcome).append('\n'); }
        return cut(out);
    }
    private static String member(ReferenceIndex.Member member) {
        int mask = member.descriptor().startsWith("(") ? java.lang.reflect.Modifier.methodModifiers() : java.lang.reflect.Modifier.fieldModifiers();
        String modifiers = java.lang.reflect.Modifier.toString(member.access() & mask); return (modifiers.isEmpty() ? "" : modifiers + " ") + clean(member.ref().key());
    }
    private static String cut(StringBuilder out) { return out.length() <= MAX_CHARS ? out.toString() : out.substring(0, MAX_CHARS) + "\n(cut)"; }

    private String search(Args args, McpServer.Progress progress) throws IOException, InterruptedException {
        var result = result(args); String query = args.text("query"), in = args.optional("in") == null ? "sources" : args.optional("in"), wanted = args.optional("package");
        int offset = args.number("offset", 0, 0, Integer.MAX_VALUE), limit = args.number("limit", 100, 1, 500), found = 0, shown = 0; var out = new StringBuilder();
        Pattern pattern;
        try { pattern = Pattern.compile(query, (args.flag("regex", false) ? 0 : Pattern.LITERAL) | (args.flag("case_sensitive", false) ? 0 : Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)); }
        catch (PatternSyntaxException invalid) { throw new Problem("Not a regular expression: " + invalid.getDescription()); }
        long until = System.nanoTime() + 30_000_000_000L;
        if (in.equals("names")) {
            for (var type : result.references().classes().values()) {
                if (!inPackage(type.name(), wanted)) continue;
                var names = new ArrayList<String>(); if (matches(pattern, Results.dotted(type.name()), until)) names.add("class " + Results.dotted(type.name()));
                for (var field : type.fields()) if (matches(pattern, field.name(), until)) names.add("field " + Results.dotted(type.name()) + "." + field.ref().key());
                for (var method : type.methods()) if (matches(pattern, method.name(), until)) names.add("method " + Results.dotted(type.name()) + "." + method.ref().key());
                for (String name : names) if (found++ >= offset && shown < limit) { out.append(clean(name)).append('\n'); shown++; }
            }
        } else if (in.equals("sources")) {
            Path root = result.folder().resolve(ResultIndex.SELECTION).resolve("sources");
            if (!Files.isDirectory(root)) throw new Problem("This result has no selected sources.");
            List<Path> files; try (var walk = Files.walk(root)) { files = walk.filter(file -> file.toString().endsWith(".java") && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)).sorted().toList(); }
            for (Path file : files) {
                if (Thread.interrupted()) throw new InterruptedException();
                String relative = root.relativize(file).toString().replace('\\', '/'); if (!inPackage(relative, wanted)) continue;
                int number = 0;
                for (String line : Files.readString(file, StandardCharsets.UTF_8).split("\n", -1)) { number++; if (matches(pattern, line, until) && found++ >= offset && shown < limit) { out.append(clean(relative)).append(':').append(number).append(": ").append(clean(line.strip())).append('\n'); shown++; } }
            }
        } else throw new Problem("in is sources or names");
        return found == 0 ? "No match." : cut(out) + page(shown, offset, found, "matches");
    }
    /** A match that gives up at {@code until}: a regular expression can take exponential time. */
    private static boolean matches(Pattern pattern, String text, long until) {
        return pattern.matcher(new Timed(text, until, new int[1])).find();
    }
    /** Counts reads, not positions: backtracking may read the same few characters for ever. */
    private record Timed(CharSequence text, long until, int[] reads) implements CharSequence {
        @Override public char charAt(int index) { if ((++reads[0] & 1023) == 0 && System.nanoTime() > until) throw new Problem("The search took too long; simplify the expression or narrow it with package."); return text.charAt(index); }
        @Override public int length() { return text.length(); }
        @Override public CharSequence subSequence(int start, int end) { return new Timed(text.subSequence(start, end), until, reads); }
        @Override public String toString() { return text.toString(); }
    }

    // ------------------------------------------------------------------ references

    private String usages(Args args, McpServer.Progress progress) throws IOException, InterruptedException {
        var result = result(args); var references = result.references(); String text = args.text("class"), member = args.optional("member"), descriptor = args.optional("descriptor"), owner;
        try { owner = result.className(text); } catch (Problem outside) { owner = text.strip().replace('.', '/'); String library = owner; if (references.targets().stream().noneMatch(target -> target.owner().equals(library))) throw new Problem(outside.getMessage() + " No library class of that name is used either."); }
        var targets = new LinkedHashSet<Ref>();
        if (member == null) targets.add(Ref.ofClass(owner));
        else {
            var declared = new ArrayList<>(references.declared(owner, member, true)); declared.addAll(references.declared(owner, member, false)); declared.forEach(found -> targets.add(found.ref()));
            for (var target : references.targets()) if (target.owner().equals(owner) && member.equals(target.name())) targets.add(target);
            if (descriptor != null) targets.removeIf(target -> !target.descriptor().equals(descriptor));
            if (targets.isEmpty()) throw new Problem("No use or declaration of " + text + "." + member + (descriptor == null ? "" : descriptor) + " found.");
        }
        var sites = new LinkedHashSet<ReferenceIndex.Usage>(); for (var target : targets) sites.addAll(references.usages(target));
        if (sites.isEmpty()) return "Not used by any class in the file (reflection and native code are not seen).";
        int offset = args.number("offset", 0, 0, Integer.MAX_VALUE), limit = args.number("limit", 100, 1, 500), shown = 0;
        var out = new StringBuilder("used by | how | line in the original source | what\n");
        for (var usage : sites.stream().skip(offset).limit(limit).toList()) {
            var site = usage.site(); out.append(clean(Results.dotted(site.from().owner()) + (site.from().isClass() ? "" : "." + site.from().key()))).append(" | ").append(site.kind()).append(" | ").append(site.line() < 0 ? "-" : site.line()).append(" | ").append(clean(String.valueOf(site.target()))).append(usage.via() == null ? "" : " (through " + clean(usage.via().toString()) + ")").append('\n'); shown++;
        }
        return cut(out) + page(shown, offset, sites.size(), "uses");
    }
    private String callers(Args args, McpServer.Progress progress) throws IOException, InterruptedException {
        var result = result(args); String owner = result.className(args.text("class")), method = args.text("method"), descriptor = args.optional("descriptor"); int depth = args.number("depth", 3, 1, 8);
        if (method.contains("(")) { descriptor = method.substring(method.indexOf('(')); method = method.substring(0, method.indexOf('(')); }
        var out = new StringBuilder();
        for (var declared : result.references().declared(owner, method, true)) if (descriptor == null || declared.descriptor().equals(descriptor)) tree(CallHierarchy.callers(result.references(), declared.ref(), depth, 400), 0, out);
        if (out.isEmpty()) throw new Problem("No method " + method + (descriptor == null ? "" : descriptor) + " in " + Results.dotted(owner) + ". outline lists them.");
        return cut(out);
    }
    private static void tree(CallHierarchy.Node node, int level, StringBuilder out) {
        out.append("  ".repeat(level)).append(level == 0 ? "" : "<- ").append(clean(Results.dotted(node.method().owner()) + "." + node.method().key())).append(node.cycle() ? " (cycle)" : node.cut() ? " (more callers not shown)" : level == 0 && node.callers().isEmpty() ? " (no caller in the file)" : "").append('\n');
        for (var caller : node.callers()) tree(caller, level + 1, out);
    }

    /** Purpose to owner prefixes, or {@code owner#member} for one member; the first purpose that matches counts. */
    private static final Map<String,List<String>> API = new LinkedHashMap<>();
    static {
        API.put("process", List.of("java/lang/Runtime#exec", "java/lang/ProcessBuilder", "java/lang/ProcessHandle"));
        API.put("class_loading", List.of("java/lang/ClassLoader#defineClass", "java/lang/ClassLoader#loadClass", "java/net/URLClassLoader", "java/lang/invoke/MethodHandles$Lookup#defineClass", "java/lang/invoke/MethodHandles$Lookup#defineHiddenClass", "dalvik/system/", "java/lang/instrument/", "javax/tools/", "javax/script/"));
        API.put("native", List.of("java/lang/System#load", "java/lang/System#loadLibrary", "java/lang/Runtime#load", "java/lang/Runtime#loadLibrary", "com/sun/jna/", "java/lang/foreign/", "sun/misc/Unsafe"));
        API.put("reflection", List.of("java/lang/reflect/", "java/lang/Class#forName", "java/lang/Class#getMethod", "java/lang/Class#getDeclaredMethod", "java/lang/Class#getDeclaredField", "java/lang/Class#getField", "java/lang/Class#newInstance", "java/lang/invoke/MethodHandles$Lookup"));
        API.put("network", List.of("java/net/", "javax/net/", "java/nio/channels/SocketChannel", "java/nio/channels/ServerSocketChannel", "java/nio/channels/DatagramChannel", "okhttp3/", "retrofit2/", "org/apache/http/", "org/apache/hc/", "io/netty/", "android/net/", "android/webkit/", "com/sun/net/httpserver/", "javax/mail/", "jakarta/mail/"));
        API.put("crypto", List.of("javax/crypto/", "java/security/", "org/bouncycastle/"));
        API.put("database", List.of("java/sql/", "javax/sql/", "android/database/", "javax/persistence/", "jakarta/persistence/", "org/hibernate/", "redis/clients/", "com/mongodb/"));
        API.put("serialization", List.of("java/io/ObjectInputStream", "java/io/ObjectOutputStream", "java/beans/XMLDecoder", "com/google/gson/", "com/fasterxml/jackson/", "org/yaml/snakeyaml/", "com/thoughtworks/xstream/"));
        API.put("files", List.of("java/io/File", "java/io/RandomAccessFile", "java/nio/file/", "java/nio/channels/FileChannel", "java/util/zip/", "java/util/jar/", "java/util/prefs/"));
        API.put("environment", List.of("java/lang/System#getenv", "java/lang/System#getProperty", "java/net/NetworkInterface", "java/awt/Robot", "java/awt/datatransfer/", "android/telephony/", "android/location/", "android/provider/"));
    }
    private static String purpose(Ref target) {
        for (var entry : API.entrySet()) for (String prefix : entry.getValue()) {
            int member = prefix.indexOf('#');
            if (member < 0 ? target.owner().startsWith(prefix) : target.owner().equals(prefix.substring(0, member)) && prefix.substring(member + 1).equals(target.name())) return entry.getKey();
        }
        return null;
    }
    private String apiCalls(Args args, McpServer.Progress progress) throws IOException, InterruptedException {
        var references = result(args).references(); String only = args.optional("category");
        if (only != null && !API.containsKey(only)) throw new Problem("category is one of " + String.join(", ", API.keySet()));
        var found = new TreeMap<String,Map<String,List<ReferenceIndex.Usage>>>();
        for (var target : references.targets()) {
            if (!target.isMethod() || references.classes().containsKey(target.owner())) continue;
            String purpose = purpose(target); if (purpose == null || only != null && !only.equals(purpose)) continue;
            var sites = references.usages(target).stream().filter(usage -> usage.site().target().equals(target)).toList();
            if (!sites.isEmpty()) found.computeIfAbsent(purpose, k -> new TreeMap<>()).computeIfAbsent(Results.dotted(target.owner()) + "." + target.name(), k -> new ArrayList<>()).addAll(sites);
        }
        if (found.isEmpty()) return "No call to a library of " + (only == null ? "these purposes" : "this purpose") + " found.";
        var out = new StringBuilder();
        for (String purpose : API.keySet()) {
            var members = found.get(purpose); if (members == null) continue;
            out.append(purpose).append(": ").append(members.values().stream().mapToInt(List::size).sum()).append(" calls\n");
            members.entrySet().stream().sorted(Comparator.comparingInt((Map.Entry<String,List<ReferenceIndex.Usage>> e) -> e.getValue().size()).reversed()).limit(only == null ? 8 : 200).forEach(entry -> {
                var from = new LinkedHashSet<String>(); entry.getValue().forEach(usage -> from.add(Results.dotted(usage.site().from().owner()) + (usage.site().from().isClass() ? "" : "." + usage.site().from().name())));
                int most = only == null ? 3 : 20;
                out.append("  ").append(clean(entry.getKey())).append(" x").append(entry.getValue().size()).append(" from ").append(clean(String.join(", ", from.stream().limit(most).toList()))).append(from.size() > most ? ", ... (" + from.size() + ")" : "").append('\n');
            });
            if (only == null && members.size() > 8) out.append("  ... ").append(members.size() - 8).append(" more members; pass category \"").append(purpose).append("\"\n");
        }
        return cut(out);
    }

    // ------------------------------------------------------------------ repair

    private String compileErrors(Args args, McpServer.Progress progress) throws IOException {
        var result = result(args); int limit = args.number("limit", 100, 1, 1000);
        var errors = args.optional("class") == null ? result.index.diagnostics() : result.index.diagnostics(result.index.classes().get(result.className(args.text("class"))).file());
        if (errors.isEmpty()) return result.index.summary().compilation().equals("COMPILED") ? "None: the selected sources compile." : "None recorded" + (args.optional("class") == null ? " (compilation: " + result.index.summary().compilation() + ")." : " for this class.");
        var out = new StringBuilder(); if (args.optional("class") == null) {
            var files = new LinkedHashMap<String,Integer>(); errors.forEach(error -> files.merge(error.file(), 1, Integer::sum));
            out.append(errors.size()).append(" errors in ").append(files.size()).append(" files; most in: ").append(clean(String.join(", ", files.entrySet().stream().sorted(Map.Entry.<String,Integer>comparingByValue().reversed()).limit(10).map(e -> e.getKey() + " " + e.getValue()).toList()))).append('\n');
        }
        for (var error : errors.stream().limit(limit).toList()) out.append(clean(error.file())).append(':').append(error.line()).append(": ").append(clean(error.message())).append('\n');
        return cut(out) + (errors.size() > limit ? "\n(" + (errors.size() - limit) + " more)" : "");
    }
    private String checkSource(Args args, McpServer.Progress progress) throws IOException {
        var result = result(args); String name = result.className(args.text("class")), source = args.optional("source"), engine = args.optional("engine"); var entry = result.index.classes().get(name);
        String file = entry.file(); Path saved = result.revised().resolve(file).normalize();
        if (!saved.startsWith(result.revised())) throw new Problem("Unsafe source path: " + file);
        if ((source == null) == (args.values().get("edits") == null)) throw new Problem("Give either source or edits.");
        if (source == null) {
            Path base = source(result, name, engine == null && Files.isRegularFile(saved, LinkOption.NOFOLLOW_LINKS) ? "revised" : engine); source = Files.readString(base, StandardCharsets.UTF_8).replace("\r\n", "\n");
            if (!(args.values().get("edits") instanceof List<?> edits)) throw new Problem("edits must be a list");
            int number = 0;
            for (Object item : edits) {
                number++;
                if (!(item instanceof Map<?,?> edit) || !(edit.get("old") instanceof String old) || !(edit.get("new") instanceof String now) || old.isEmpty()) throw new Problem("Edit " + number + " needs `old` and `new` text");
                int at = source.indexOf(old); if (at < 0) throw new Problem("Edit " + number + ": `old` does not occur in " + file + " (line numbers are not part of the text)");
                if (source.indexOf(old, at + 1) >= 0) throw new Problem("Edit " + number + ": `old` occurs more than once; include more of its surroundings");
                source = source.substring(0, at) + now + source.substring(at + old.length());
            }
        }
        progress.step("compiling " + file);
        var check = SourceCheck.run(result.folder(), file, source, jars(args), Duration.ofSeconds(120)); var verification = check.verification(); var out = new StringBuilder();
        if (!check.compiled()) {
            out.append("DOES NOT COMPILE: ").append(verification.errors()).append(" errors").append(verification.status().name().equals("COMPILE_FAILED") ? "" : " (" + verification.status() + ": " + verification.detail() + ")").append('\n');
            for (var error : verification.diagnostics().stream().limit(50).toList()) out.append(clean(error.file())).append(':').append(error.line()).append(": ").append(clean(error.message())).append('\n');
            if (verification.detail().contains("missing packages")) out.append("Libraries are missing: ").append(clean(verification.detail().substring(verification.detail().indexOf("missing packages")))).append('\n');
            return out.append("Not saved.\n").toString();
        }
        int members = verification.expectedSymbols() - verification.matchedSymbols();
        out.append(check.proved() ? "PROVED: compiles, and every method does what the original bytecode does.\n" : "COMPILES, NOT PROVED: " + check.different() + " of " + (check.same() + check.different()) + " methods differ" + (members > 0 ? "; " + members + " declared members of the original are missing or changed" : "") + ".\n");
        out.append("Before (selected version, whole result compiled together): ").append(entry.level()).append('\n');
        check.differences().forEach((method, detail) -> out.append("DIFFERENT ").append(clean(method)).append("\n    ").append(clean(ClassText.mnemonics(detail))).append('\n'));
        for (var coverage : verification.classCoverage()) if (coverage.matchedSymbols() < coverage.expectedSymbols()) out.append("Signatures of ").append(clean(Results.dotted(coverage.className()))).append(": ").append(coverage.matchedSymbols()).append('/').append(coverage.expectedSymbols()).append('\n');
        for (var type : check.classes()) out.append(clean(Results.dotted(type.className()))).append(": ").append(type.identical()).append(" IDENTICAL, ").append(type.equivalent()).append(" EQUIVALENT, ").append(type.different()).append(" DIFFERENT\n");
        if (args.flag("save", false)) { Files.createDirectories(saved.getParent()); Files.writeString(saved, source, StandardCharsets.UTF_8); out.append("Saved: ").append(saved).append('\n'); } else out.append("Not saved (pass save: true to keep it).\n");
        return cut(out);
    }
    private String rename(Args args, McpServer.Progress progress) throws IOException, InterruptedException {
        Path path = options.allowed(args.text("path")); if (Files.isRegularFile(path.resolve("report.json"))) path = path.resolve("classes.jar");
        if (!Files.isRegularFile(path)) throw new Problem("File not found: " + path);
        var rules = args.texts("rules"); if (rules.isEmpty()) throw new Problem("Give at least one rule.");
        for (String rule : rules) if (rule.indexOf('\n') >= 0 || rule.indexOf('\r') >= 0) throw new Problem("One rule per item.");
        Path output = output(args, path, "renamed"), mapping = Files.createTempFile("classrevive-rename", ".txt");
        try {
            Files.write(mapping, rules(path, rules), StandardCharsets.UTF_8);
            var renamed = new RenameJob().run(path, output, Duration.ofSeconds(120), mapping);
            if (!renamed.successful()) throw new Problem("Renaming failed (" + renamed.worker().status() + "): " + reason(output) + " Classes keep their package, only private members can be renamed, and new names must be free. Log: " + output);
            Path jar; try (var walk = Files.walk(output)) { jar = walk.filter(file -> file.toString().endsWith(".jar") && !file.getFileName().toString().equals("input.jar")).findFirst().orElseThrow(() -> new Problem("No renamed jar in " + output)); }
            return "Renamed " + renamed.renamed() + " classes and " + renamed.members() + " members; " + renamed.reflectionRewrites() + " reflective names updated.\nRenamed jar: " + jar + "\nDecompile it to get sources with these names.";
        } finally { Files.deleteIfExists(mapping); }
    }
    /** The rules as the mapping file writes them: owners with slashes, and a class's nested classes renamed with it. */
    private static List<String> rules(Path jar, List<String> rules) throws IOException {
        var given = new LinkedHashMap<String,String>(); var lines = new ArrayList<String>();
        for (String rule : rules) {
            String text = rule.strip(); int space = text.indexOf(' '), hash = text.indexOf('#'), equals = text.lastIndexOf('=');
            if (space < 0 || equals < space) throw new Problem("Not a rule: " + rule);
            if (text.startsWith("class ")) given.put(text.substring(6, equals).strip().replace('.', '/'), text.substring(equals + 1).strip().replace('.', '/'));
            else if (hash > space) lines.add(text.substring(0, hash).replace('.', '/') + text.substring(hash));
            else throw new Problem("A member rule needs owner#name: " + rule);
        }
        var classes = new LinkedHashMap<>(given);
        try (var zip = new java.util.zip.ZipFile(jar.toFile())) {
            for (var entry : zip.stream().map(java.util.zip.ZipEntry::getName).filter(name -> name.endsWith(".class") && name.contains("$")).map(name -> name.substring(0, name.length() - 6)).sorted().toList()) {
                for (int dollar = entry.lastIndexOf('$'); dollar > 0 && !classes.containsKey(entry); dollar = entry.lastIndexOf('$', dollar - 1)) {
                    String outer = classes.get(entry.substring(0, dollar)); if (outer != null) classes.put(entry, outer + entry.substring(dollar));
                }
            }
        }
        classes.forEach((from, to) -> lines.add("class " + from + "=" + to));
        return lines;
    }
    private static String reason(Path output) throws IOException {
        Path log = output.resolve("worker").resolve("engine.log");
        try (var walk = Files.walk(output)) { if (!Files.isRegularFile(log)) log = walk.filter(file -> file.toString().endsWith(".log")).findFirst().orElse(null); }
        if (log == null) return "";
        return Files.readAllLines(log, StandardCharsets.UTF_8).stream().filter(line -> line.contains("Exception")).findFirst().map(line -> clean(line.replaceAll("^.*Exception: ?", "")) + ".").orElse("");
    }
}
