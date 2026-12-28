package dev.classrevive.mcp;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.*;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** The server as a client sees it: lines in, lines out. */
@Timeout(value = 300, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class McpServerTest {
    @TempDir Path directory;
    private PipedOutputStream input; private Thread server; private final BlockingQueue<Map<String,Object>> messages = new LinkedBlockingQueue<>(); private int next = 1;

    private void start(List<Path> roots) throws Exception {
        input = new PipedOutputStream(); var in = new PipedInputStream(input, 1 << 20);
        var out = new OutputStream() {
            private final ByteArrayOutputStream line = new ByteArrayOutputStream();
            @Override public synchronized void write(int b) {
                if (b != '\n') { line.write(b); return; }
                messages.add(McpServer.strings((Map<?,?>) Wire.read(line.toString(StandardCharsets.UTF_8)))); line.reset();
            }
        };
        server = new Thread(() -> { try { new McpServer(new ServerOptions(roots, directory.resolve("results")), "test", System.err).serve(in, out); } catch (IOException failure) { throw new UncheckedIOException(failure); } });
        server.start();
    }
    @AfterEach void stop() throws Exception { if (server == null) return; input.close(); server.join(30_000); assertFalse(server.isAlive(), "the server ends with its input"); }

    private void send(String line) throws IOException { input.write((line + "\n").getBytes(StandardCharsets.UTF_8)); input.flush(); }
    private Map<String,Object> answer() throws InterruptedException { var message = messages.poll(180, TimeUnit.SECONDS); assertNotNull(message, "no answer"); return message; }
    private Map<String,Object> request(String method, Map<String,Object> params) throws Exception {
        send(Wire.write(Map.of("jsonrpc", "2.0", "id", next++, "method", method, "params", params))); return answer();
    }
    private static Map<String,Object> meta() { return Map.of("io.modelcontextprotocol/protocolVersion", "2026-07-28", "io.modelcontextprotocol/clientCapabilities", Map.of()); }
    private static Map<String,Object> map(Object value) { return McpServer.strings((Map<?,?>) value); }
    private static Object code(Map<String,Object> answer) { return map(answer.get("error")).get("code"); }
    /** A tool's text; {@code error}: whether it must be marked as one. */
    private String tool(boolean error, String name, Object... arguments) throws Exception {
        var values = new LinkedHashMap<String,Object>(); for (int i = 0; i < arguments.length; i += 2) values.put((String) arguments[i], arguments[i + 1]);
        var result = map(request("tools/call", Map.of("name", name, "arguments", values)).get("result"));
        String text = (String) map(((List<?>) result.get("content")).getFirst()).get("text");
        assertEquals(error, result.get("isError"), text); return text;
    }
    private String tool(String name, Object... arguments) throws Exception { return tool(false, name, arguments); }
    private static void has(String text, String... parts) { for (String part : parts) assertTrue(text.contains(part), "missing <" + part + "> in:\n" + text); }

    @Test void speaksTheStatelessProtocol() throws Exception {
        start(List.of());
        var discover = map(request("server/discover", Map.of("_meta", meta())).get("result"));
        assertEquals(List.of("2026-07-28"), discover.get("supportedVersions")); assertEquals("complete", discover.get("resultType"));
        assertTrue(discover.containsKey("ttlMs") && discover.containsKey("cacheScope") && discover.containsKey("instructions"));
        assertEquals("classrevive", map(map(discover.get("_meta")).get("io.modelcontextprotocol/serverInfo")).get("name"));
        var listed = map(request("tools/list", Map.of("_meta", meta())).get("result"));
        assertEquals("complete", listed.get("resultType"));
        for (Object item : (List<?>) listed.get("tools")) {
            var tool = map(item); var schema = map(tool.get("inputSchema")); assertEquals("object", schema.get("type"));
            assertTrue(((String) tool.get("name")).matches("[a-z_]{1,64}")); assertTrue(map(schema.get("properties")).keySet().containsAll((List<?>) schema.get("required")));
        }
        var other = new LinkedHashMap<>(meta()); other.put("io.modelcontextprotocol/protocolVersion", "2099-01-01");
        var refused = request("tools/list", Map.of("_meta", other));
        assertEquals(-32022L, code(refused)); assertEquals(Map.of("supported", List.of("2026-07-28"), "requested", "2099-01-01"), map(refused.get("error")).get("data"));
        assertEquals(-32602L, code(request("tools/list", Map.of("_meta", Map.of("io.modelcontextprotocol/protocolVersion", "2026-07-28")))));
        assertEquals(-32602L, code(request("server/discover", Map.of())));
    }
    @Test void speaksToClientsThatInitialize() throws Exception {
        start(List.of());
        var hello = map(request("initialize", Map.of("protocolVersion", "2025-06-18", "capabilities", Map.of(), "clientInfo", Map.of("name", "t", "version", "1"))).get("result"));
        assertEquals("2025-06-18", hello.get("protocolVersion")); assertEquals("test", map(hello.get("serverInfo")).get("version")); assertFalse(hello.containsKey("resultType"));
        send("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
        assertEquals("2025-11-25", map(request("initialize", Map.of("protocolVersion", "1900-01-01")).get("result")).get("protocolVersion"));
        assertEquals(Map.of(), request("ping", Map.of()).get("result"));
        assertEquals(-32601L, code(request("resources/list", Map.of()))); assertEquals(-32602L, code(request("tools/call", Map.of("name", "nothing"))));
        send("not json"); var broken = answer(); assertEquals(-32700L, code(broken)); assertTrue(broken.containsKey("id") && broken.get("id") == null);
        send("[]"); assertEquals(-32600L, code(answer()));
        assertEquals(3, ((List<?>) map(request("prompts/list", Map.of()).get("result")).get("prompts")).size());
        String text = Wire.write(request("prompts/get", Map.of("name", "analyze", "arguments", Map.of("path", "C:/x.jar"))).get("result"));
        has(text, "C:/x.jar"); assertFalse(text.contains("{question}"));
        assertEquals(-32602L, code(request("prompts/get", Map.of("name", "repair", "arguments", Map.of()))));
    }

    private Path jar() throws Exception {
        Path source = directory.resolve("src/demo"), classes = Files.createDirectories(directory.resolve("classes")); Files.createDirectories(source);
        Files.writeString(source.resolve("Main.java"), """
            package demo;
            public class Main {
                static int total;
                public static void main(String[] args) throws Exception { total = new Greeter("hi").twice(21); new java.net.URL("http://example.invalid/").openStream(); }
            }
            """);
        Files.writeString(source.resolve("Greeter.java"), """
            package demo;
            public class Greeter {
                private final String text;
                public Greeter(String text) { this.text = text; }
                public int twice(int x) { return x * 2; }
                public String say() { return text + "!"; }
                static class Part { int size() { return 3; } }
            }
            """);
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "--release", "17", "-g:none", "-d", classes.toString(), source.resolve("Main.java").toString(), source.resolve("Greeter.java").toString()));
        Path jar = directory.resolve("app.jar");
        try (var zip = new ZipOutputStream(Files.newOutputStream(jar)); var walk = Files.walk(classes)) {
            for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) { zip.putNextEntry(new ZipEntry(classes.relativize(file).toString().replace('\\', '/'))); zip.write(Files.readAllBytes(file)); zip.closeEntry(); }
        }
        return jar;
    }

    @Test void anAgentDecompilesReadsAndProvesARepair() throws Exception {
        Path jar = jar(); start(List.of(directory));
        has(tool("identify", "path", jar.toString()), "decompile can take this file", "Obfuscation:");
        has(tool("identify", "path", directory.resolve("classes").toString()), "folder of class files", "decompile can take this file"); has(tool(true, "identify", "path", directory.toString()), "not one program");
        String done = tool("decompile", "path", jar.toString(), "engines", "cfr", "wait_seconds", 150);
        has(done, "job-1 done", "Compiles as a whole: yes", "Classes with main: demo.Main", "demo 3");
        String result = done.lines().filter(line -> line.startsWith("result: ")).findFirst().orElseThrow().substring(8);
        assertTrue(Path.of(result).startsWith(directory.resolve("results")));
        has(tool("list_classes", "result", result), "demo.Greeter | EXACT"); assertEquals("No class matches.", tool("list_classes", "result", result, "package", "dem"));
        String source = tool("read_source", "result", result, "class", "Greeter"); has(source, "trust EXACT", "twice(int");
        String method = tool("read_source", "result", result, "class", "demo.Greeter", "method", "twice"); has(method, "* 2"); assertFalse(method.contains("say("), method);
        has(tool("read_source", "result", result, "class", "demo.Greeter.Part"), "size()");
        String code = tool("read_bytecode", "result", result, "class", "demo.Greeter", "method", "twice"); has(code, "IMUL"); assertFalse(code.contains("say()"), code);
        has(tool("outline", "result", result, "class", "demo.Greeter"), "twice(I)I | IDENTICAL", "private final text");
        has(tool("search", "result", result, "query", "EXAMPLE.invalid"), "demo/Main.java:"); has(tool("search", "result", result, "query", "^tw.*e$", "regex", true, "in", "names"), "demo.Greeter.twice(I)I");
        has(tool("usages", "result", result, "class", "demo.Greeter", "member", "twice"), "demo.Main.main"); has(tool("usages", "result", result, "class", "java.net.URL", "member", "openStream"), "demo.Main.main");
        has(tool("callers", "result", result, "class", "demo.Greeter", "method", "twice"), "<- demo.Main.main"); has(tool("api_calls", "result", result), "network", "java.net.URL.openStream");
        has(tool("compile_errors", "result", result), "None");

        var edit = Map.of("old", "* 2", "new", "* 3");
        has(tool("check_source", "result", result, "class", "demo.Greeter", "edits", List.of(edit)), "NOT PROVED: 1 of", "DIFFERENT demo.Greeter.twice(I)I", "imul", "Not saved");
        has(tool("check_source", "result", result, "class", "demo.Greeter", "source", "package demo; public class Greeter { int x = ; }"), "DOES NOT COMPILE", "demo/Greeter.java:1");
        // Dropping a method is not a proof either.
        has(tool("check_source", "result", result, "class", "demo.Greeter", "source", "package demo; public class Greeter { public Greeter(String t) { } public int twice(int x) { return x * 2; } static class Part { int size() { return 3; } } }"), "NOT PROVED");
        has(tool("check_source", "result", result, "class", "demo.Greeter", "edits", List.of(Map.of("old", "* 2", "new", "* (1 + 1)")), "save", true), "PROVED: compiles", "Saved: ");
        has(tool("read_source", "result", result, "class", "demo.Greeter", "engine", "revised"), "(1 + 1)"); assertFalse(tool("read_source", "result", result, "class", "demo.Greeter").contains("(1 + 1)"));
        has(tool(true, "check_source", "result", result, "class", "demo.Greeter", "edits", List.of(Map.of("old", "return", "new", "x"))), "more than once");
        has(tool("check_source", "result", result, "class", "demo.Main", "edits", List.of(Map.of("old", "21", "new", "21"))), "PROVED: compiles");

        String renamed = tool("rename", "path", result, "rules", List.of("class demo.Greeter=demo.Doubler", "field demo.Greeter#text=greeting")); has(renamed, "Renamed 2 classes and 1 members");
        has(tool(true, "rename", "path", result, "rules", List.of("class demo.Greeter=com.acme.Doubler")), "cross-package");
        String second = renamed.lines().filter(line -> line.startsWith("Renamed jar: ")).findFirst().orElseThrow().substring(13);
        has(tool("decompile", "path", second, "engines", "cfr", "wait_seconds", 150), "Compiles as a whole: yes");

        has(tool(true, "read_source", "result", result, "class", "Gree"), "No class Gree"); has(tool(true, "read_source", "result", result, "class", "demo.Greeter", "lines", 3), "Unknown argument: lines");
        has(tool(true, "overview", "result", directory.toString()), "Not a ClassRevive result folder"); has(tool(true, "identify", "path", "app.jar"), "absolute path");
        has(tool(true, "list_classes", "result", result, "level", "GOOD"), "level is one of");
        has(tool(true, "identify", "path", directory.resolve("../outside.jar").toString()), "Outside the folders");
        has(tool(true, "decompile", "path", jar.toString(), "output", directory.getParent().resolve("elsewhere").toString()), "Outside the folders");
        has(tool(true, "decompile", "path", jar.toString(), "output", result), "already exists");
    }

    @Test void aLongJobReturnsAnIdReportsProgressAndCanBeCancelled() throws Exception {
        Path jar = jar(); start(List.of());
        String started = tool("decompile", "path", jar.toString(), "wait_seconds", 0); has(started, "job-1", "Call job_status");
        // A request waiting on the job is cancelled: it gets no answer, and the job goes on.
        send("{\"jsonrpc\":\"2.0\",\"id\":\"w\",\"method\":\"tools/call\",\"params\":{\"_meta\":{\"progressToken\":\"p\"},\"name\":\"job_status\",\"arguments\":{\"job_id\":\"job-1\",\"wait_seconds\":600}}}");
        var progress = answer(); assertEquals("notifications/progress", progress.get("method")); assertEquals("p", map(progress.get("params")).get("progressToken"));
        send("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":\"w\"}}");
        send("{\"jsonrpc\":\"2.0\",\"id\":\"c\",\"method\":\"tools/call\",\"params\":{\"name\":\"cancel_job\",\"arguments\":{\"job_id\":\"job-1\"}}}");
        Map<String,Object> answer; do answer = answer(); while (answer.containsKey("method"));
        assertEquals("c", answer.get("id")); has(Wire.write(answer), "CANCELLED");
        has(tool("job_status", "job_id", "job-1"), "was cancelled"); has(tool(true, "job_status", "job_id", "job-9"), "Unknown job");
    }

    @Test void aSlowExpressionIsStopped() throws Exception {
        var evil = java.util.regex.Pattern.compile("(a|a)*\\1b"); long before = System.nanoTime();
        var method = Tools.class.getDeclaredMethod("matches", java.util.regex.Pattern.class, String.class, long.class); method.setAccessible(true);
        var stopped = assertThrows(java.lang.reflect.InvocationTargetException.class, () -> method.invoke(null, evil, "a".repeat(60) + "!", System.nanoTime() + 200_000_000L));
        assertInstanceOf(Tools.Problem.class, stopped.getCause()); assertTrue(System.nanoTime() - before < 20_000_000_000L);
    }
}
