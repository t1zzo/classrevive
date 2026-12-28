package dev.classrevive.cli;

import dev.classrevive.mcp.*;
import java.io.*;
import java.nio.file.*;
import java.util.ArrayList;

/** {@code classrevive mcp}: serves AI agents over standard streams until the input ends. */
final class McpCommand {
    private McpCommand() {}
    static int run(String[] args, InputStream in, PrintStream out, PrintStream err) {
        var roots = new ArrayList<Path>(); Path results = null;
        try {
            for (int i = 1; i < args.length; i += 2) {
                if (i + 1 == args.length) throw new IllegalArgumentException("Missing value for " + args[i]);
                Path folder = Path.of(args[i + 1]).toAbsolutePath().normalize();
                switch (args[i]) {
                    case "--root" -> { if (!Files.isDirectory(folder)) throw new IllegalArgumentException("Not a folder: " + folder); roots.add(folder); }
                    case "--results" -> { if (results != null) throw new IllegalArgumentException("Duplicate option: --results"); results = folder; }
                    default -> throw new IllegalArgumentException("Unknown option: " + args[i]);
                }
            }
        } catch (IllegalArgumentException error) { err.println("Invalid command arguments: " + Main.safe(String.valueOf(error.getMessage()))); return 2; }
        if (results == null) results = Path.of(System.getProperty("user.home"), "ClassRevive");
        // Only protocol messages may reach the output: anything a library prints goes to the error stream.
        PrintStream before = System.out; System.setOut(err);
        try { new McpServer(new ServerOptions(roots, results), Help.VERSION, err).serve(in, out); return 0; }
        catch (IOException error) { err.println("MCP server stopped: " + Main.safe(String.valueOf(error.getMessage()))); return 1; }
        finally { System.setOut(before); }
    }
}
