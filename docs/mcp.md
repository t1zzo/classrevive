# ClassRevive for AI agents (MCP)

`classrevive mcp` is a [Model Context Protocol](https://modelcontextprotocol.io) server. It gives an AI agent the whole tool: decompile a file, find its way through the result, read source and bytecode side by side, and **prove a repair** by having it recompiled and compared with the original bytecode.

Everything runs on your computer. The server opens no network connection, and the analyzed program is never executed. What the agent reads does go to the AI service your client uses, as with any file you show it.

## Set it up

You need Java 21 and a ClassRevive release (or a build: `./gradlew :cli:installDist`). Use the full path of the launcher: `bin/classrevive`, or `bin\classrevive.bat` on Windows.

**Claude Code**

```
claude mcp add classrevive -- /path/to/classrevive/bin/classrevive mcp
```

**Claude Desktop, Cursor, VS Code and other clients** take a JSON entry like this one (VS Code names the outer key `servers`):

```json
{
  "mcpServers": {
    "classrevive": {
      "command": "/path/to/classrevive/bin/classrevive",
      "args": ["mcp", "--root", "/path/to/my/samples"]
    }
  }
}
```

On Windows, write the path with doubled backslashes: `"C:\\Tools\\classrevive\\bin\\classrevive.bat"`.

| Option | Meaning |
|---|---|
| `--root <folder>` | The tools read and write only inside this folder. Repeat it for more folders. Without it, they reach whatever your user can. |
| `--results <folder>` | Where new results go when the agent names no folder. Default: `ClassRevive` in your home folder. |

Then ask in plain words: *"Decompile C:\samples\app.jar and tell me what it sends over the network"*.

## Tools

| Tool | What it does |
|---|---|
| `identify` | Says what a file, or a folder of class files, is and whether it holds Java; names obfuscation in a `.jar` or `.class` |
| `decompile` | Runs the engines, undoes recognized obfuscation, recompiles and compares. A long job returns a job id |
| `job_status`, `cancel_job` | Follow or stop a job |
| `overview` | Trust levels, engines, obfuscation, entry points, packages, missing libraries |
| `list_classes` | Classes with their trust level, by name, package or level |
| `read_source` | Source with line numbers, compile errors and unproved methods; one method only; any engine's version |
| `read_bytecode` | The class's bytecode as text: the truth when a decompiled method is in doubt |
| `outline` | Supertypes, subtypes, fields and methods, with how each method was measured |
| `search` | Text or a regular expression in the sources, or in class and member names |
| `usages`, `callers` | Where something is used, and the tree of who calls a method, read from the bytecode |
| `api_calls` | What the program reaches outside itself: network, processes, files, reflection, crypto... |
| `compile_errors` | What still does not compile, by file |
| `check_source` | Compiles a repaired class and compares every method with the original |
| `rename` | Writes a copy of a jar with readable names |

Results are folders on disk, the same ones the command line and the desktop application write. An agent can open one made earlier, and you can open the agent's results in the application.

Three ready-made tasks (MCP prompts) cover the usual work: `analyze`, `repair` and `rename`.

## Proving a repair

Language models rewrite decompiled code well, and are sometimes wrong in ways that read well. `check_source` settles it. The agent sends a new version of a class (or edits to the current one); ClassRevive compiles it against the program's other original classes and compares each method's bytecode with the original:

```
COMPILES, NOT PROVED: 1 of 5 methods differ.
DIFFERENT demo.Greeter.twice(I)I
    first difference at normalized instruction 1; original: [iload 1, int 2, imul, ireturn]; recompiled: [iload 1, int 3, imul, ireturn]
```

`PROVED` means that the file compiles, declares every member of the original, and each method body is the same or equivalent under the same rules as the rest of ClassRevive ([how it compares](reports.md)). `NOT PROVED` does not mean wrong: a correct method can compile to different instructions.

With `save`, the version is kept in `revised/sources` inside the result. The job's own files and trust levels are never changed.

## Safety

- **The analyzed file may talk to the agent.** Names, strings and comments in a decompiled program are written by its author, who may be hostile. The server tells the model to treat them as data and escapes control and invisible characters, but no server can guarantee what a model does. Do not give an agent that reads unknown programs unattended access to things that matter.
- Use `--root` to keep the tools inside one folder. Links that lead outside it are refused.
- Tools never overwrite: each job and each rename writes a new folder.
- One decompile job runs at a time; the others wait. Jobs stop when the client disconnects.

## Protocol

Standard input and output, one JSON-RPC message per line. The server speaks the stateless 2026-07-28 version (`server/discover`, version in each request) and the earlier ones that open with `initialize` (2025-11-25, 2025-06-18, 2025-03-26, 2024-11-05). It supports progress notifications and cancellation. Logs go to the error stream.
