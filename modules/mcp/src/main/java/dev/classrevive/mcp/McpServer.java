package dev.classrevive.mcp;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/**
 * An MCP server over standard streams: one JSON-RPC message per line. It serves both eras of the protocol: requests that
 * carry their version in {@code _meta} (2026-07-28, no handshake, {@code server/discover}) and clients that open with
 * {@code initialize} (2025-11-25 and earlier). Nothing depends on the connection: results are named by their folder and
 * running jobs by the id a tool returned.
 *
 * <p>Tool calls run on their own threads, so a client can cancel one or read a result while a job runs. Nothing but
 * protocol messages is written to the output.
 */
public final class McpServer {
    static final String MODERN = "2026-07-28";
    static final List<String> LEGACY = List.of("2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05");
    private static final String META = "io.modelcontextprotocol/";
    static final int MAX_LINE = 32 * 1024 * 1024;
    static final int PARSE = -32700, REQUEST = -32600, METHOD = -32601, PARAMS = -32602, INTERNAL = -32603, VERSION = -32022;

    static final class ProtocolError extends RuntimeException {
        final int code; final transient Object data;
        ProtocolError(int code, String message, Object data) { super(message); this.code = code; this.data = data; }
    }
    /** What a running tool may tell the client. */
    interface Progress { void step(String message); }

    private final Tools tools; private final String version; private final PrintStream log;
    private final Map<Object,Future<?>> running = new ConcurrentHashMap<>();
    private Writer out;

    public McpServer(ServerOptions options, String version, PrintStream log) { this.tools = new Tools(options); this.version = version; this.log = log; }

    /** Serves until the input ends, then stops the jobs it started. */
    public void serve(InputStream input, OutputStream output) throws IOException {
        out = new OutputStreamWriter(output, StandardCharsets.UTF_8);
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        try (var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
            for (String line; (line = line(reader)) != null; ) if (!line.isBlank()) receive(line, executor);
        } finally {
            running.values().forEach(task -> task.cancel(true));
            tools.close();
            executor.shutdownNow();
        }
    }
    private static String line(BufferedReader reader) throws IOException {
        var line = new StringBuilder();
        for (int c; (c = reader.read()) != -1; ) {
            if (c == '\n') return line.toString();
            if (line.length() >= MAX_LINE) throw new IOException("Message exceeds " + (MAX_LINE >> 20) + " MiB");
            line.append((char) c);
        }
        return line.isEmpty() ? null : line.toString();
    }

    private void receive(String line, ExecutorService executor) {
        Object id = null;
        try {
            Object message;
            try { message = Wire.read(line); } catch (IllegalArgumentException invalid) { throw new ProtocolError(PARSE, invalid.getMessage(), null); }
            if (!(message instanceof Map<?,?> request) || !"2.0".equals(request.get("jsonrpc"))) throw new ProtocolError(REQUEST, "Expected a JSON-RPC 2.0 object", null);
            id = request.get("id");
            if (!(request.get("method") instanceof String method)) { if (id == null || !request.containsKey("result") && !request.containsKey("error")) throw new ProtocolError(REQUEST, "Missing method", null); return; }
            var params = request.get("params") instanceof Map<?,?> map ? strings(map) : Map.<String,Object>of();
            if (id == null) {
                if (method.equals("notifications/cancelled") && params.get("requestId") != null) { var task = running.remove(params.get("requestId")); if (task != null) task.cancel(true); }
                return;
            }
            if (!(id instanceof String) && !(id instanceof Number)) { id = null; throw new ProtocolError(REQUEST, "The id must be a string or a number", null); }
            boolean modern = modern(method, params);
            if (method.equals("tools/call")) { call(id, params, modern, executor); return; }
            reply(id, result(method, params, modern));
        } catch (ProtocolError error) { fail(id, error); }
        catch (RuntimeException error) { log.println("classrevive mcp: " + error); fail(id, new ProtocolError(INTERNAL, "Internal error", null)); }
    }

    /** Whether the request states its version itself; a version this server does not speak is refused with the ones it does. */
    private static boolean modern(String method, Map<String,Object> params) {
        var meta = params.get("_meta") instanceof Map<?,?> map ? map : Map.of();
        Object requested = meta.get(META + "protocolVersion");
        if (requested == null) {
            if (method.equals("server/discover")) throw new ProtocolError(PARAMS, "Missing _meta " + META + "protocolVersion", null);
            return false;
        }
        if (!requested.equals(MODERN)) {
            var data = new LinkedHashMap<String,Object>(); data.put("supported", List.of(MODERN)); data.put("requested", requested);
            throw new ProtocolError(VERSION, "Unsupported protocol version", data);
        }
        if (!(meta.get(META + "clientCapabilities") instanceof Map)) throw new ProtocolError(PARAMS, "Missing _meta " + META + "clientCapabilities", null);
        return true;
    }

    private Map<String,Object> result(String method, Map<String,Object> params, boolean modern) {
        var result = new LinkedHashMap<String,Object>();
        switch (method) {
            case "server/discover" -> { result.put("supportedVersions", List.of(MODERN)); describe(result); }
            case "initialize" -> {
                Object asked = params.get("protocolVersion");
                result.put("protocolVersion", asked instanceof String text && LEGACY.contains(text) ? text : LEGACY.getFirst());
                describe(result); result.put("serverInfo", identity());
            }
            case "ping" -> { }
            case "tools/list" -> result.put("tools", tools.list());
            case "prompts/list" -> result.put("prompts", Prompts.list());
            case "prompts/get" -> {
                try { result.putAll(Prompts.get(String.valueOf(params.get("name")), params.get("arguments") instanceof Map<?,?> map ? strings(map) : Map.of())); }
                catch (IllegalArgumentException invalid) { throw new ProtocolError(PARAMS, invalid.getMessage(), null); }
            }
            default -> throw new ProtocolError(METHOD, "Method not found: " + method, null);
        }
        if (modern) {
            if (!method.equals("prompts/get")) { result.put("ttlMs", 3_600_000); result.put("cacheScope", "public"); }
            complete(result);
        }
        return result;
    }
    private void describe(Map<String,Object> result) {
        result.put("capabilities", Map.of("tools", Map.of(), "prompts", Map.of()));
        result.put("instructions", Prompts.INSTRUCTIONS);
    }
    private Map<String,Object> identity() {
        var identity = new LinkedHashMap<String,Object>(); identity.put("name", "classrevive"); identity.put("title", "ClassRevive"); identity.put("version", version); return identity;
    }
    private void complete(Map<String,Object> result) { result.put("resultType", "complete"); result.put("_meta", Map.of(META + "serverInfo", identity())); }

    private void call(Object id, Map<String,Object> params, boolean modern, ExecutorService executor) {
        if (!(params.get("name") instanceof String name) || !tools.has(name)) throw new ProtocolError(PARAMS, "Unknown tool: " + params.get("name"), null);
        var arguments = params.get("arguments") instanceof Map<?,?> map ? strings(map) : Map.<String,Object>of();
        Object token = params.get("_meta") instanceof Map<?,?> meta ? meta.get("progressToken") : null;
        if (running.containsKey(id)) throw new ProtocolError(REQUEST, "The id is in use by a running request", null);
        var task = new FutureTask<Void>(() -> {
            int[] steps = {0};
            Progress progress = message -> { if (token != null && running.containsKey(id)) progress(token, ++steps[0], message); };
            String text; boolean error = false;
            try { text = tools.call(name, arguments, progress); }
            catch (Tools.Problem problem) { text = problem.getMessage(); error = true; }
            catch (InterruptedException cancelled) { running.remove(id); return null; }
            catch (IOException | RuntimeException | StackOverflowError failure) {
                log.println("classrevive mcp: " + name + ": " + failure);
                text = "Failed: " + (failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage()); error = true;
            }
            // A cancelled request gets no answer.
            if (running.remove(id) == null) return null;
            var result = new LinkedHashMap<String,Object>();
            result.put("content", List.of(Map.of("type", "text", "text", text))); result.put("isError", error);
            if (modern) complete(result);
            reply(id, result);
            return null;
        });
        running.put(id, task);
        executor.execute(task);
    }

    private void progress(Object token, int step, String message) {
        var params = new LinkedHashMap<String,Object>(); params.put("progressToken", token); params.put("progress", step); params.put("message", message);
        var notification = new LinkedHashMap<String,Object>(); notification.put("jsonrpc", "2.0"); notification.put("method", "notifications/progress"); notification.put("params", params);
        send(notification);
    }
    private void reply(Object id, Object result) {
        var message = new LinkedHashMap<String,Object>(); message.put("jsonrpc", "2.0"); message.put("id", id); message.put("result", result); send(message);
    }
    private void fail(Object id, ProtocolError error) {
        var detail = new LinkedHashMap<String,Object>(); detail.put("code", error.code); detail.put("message", error.getMessage()); if (error.data != null) detail.put("data", error.data);
        var message = new LinkedHashMap<String,Object>(); message.put("jsonrpc", "2.0"); message.put("id", id); message.put("error", detail); send(message);
    }
    private synchronized void send(Map<String,Object> message) {
        try { out.write(Wire.write(message)); out.write('\n'); out.flush(); }
        catch (IOException closed) { log.println("classrevive mcp: the client closed the output"); }
    }
    static Map<String,Object> strings(Map<?,?> map) {
        var result = new LinkedHashMap<String,Object>(); map.forEach((key, value) -> result.put((String) key, value)); return result;
    }
}
