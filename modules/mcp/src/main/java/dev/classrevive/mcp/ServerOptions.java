package dev.classrevive.mcp;

import java.io.IOException;
import java.nio.file.*;
import java.util.List;

/**
 * {@code roots}: folders the tools may read inputs from and write results to, or empty for no limit beyond the user's own
 * permissions; {@code results}: where new results go when a call names no output folder.
 */
public record ServerOptions(List<Path> roots, Path results) {
    public ServerOptions { roots = List.copyOf(roots); }

    /** The path a client named, absolute; refused when it, or what its links lead to, is outside every root. */
    Path allowed(String text) throws IOException {
        Path path;
        try { path = Path.of(text); } catch (InvalidPathException invalid) { throw new Tools.Problem("Not a path: " + text); }
        if (!path.isAbsolute()) throw new Tools.Problem("Give an absolute path; the server's working folder is not the agent's: " + text);
        path = path.normalize();
        if (roots.isEmpty()) return path;
        Path real = real(path);
        if (real.startsWith(real(results))) return path;
        for (Path root : roots) if (real.startsWith(real(root))) return path;
        throw new Tools.Problem("Outside the folders this server was started with (--root): " + text);
    }
    /** The real path of the part that exists, with the rest appended. */
    private static Path real(Path path) throws IOException {
        path = path.toAbsolutePath().normalize();
        Path existing = path;
        while (existing != null && !Files.exists(existing)) existing = existing.getParent();
        return existing == null ? path : existing.toRealPath().resolve(existing.relativize(path));
    }
}
