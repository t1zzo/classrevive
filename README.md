# ClassRevive

**Recover readable Java from compiled code, and know how much of it is right.**

English | [Português (Brasil)](README.pt-BR.md) | [Español](README.es.md) | [Italiano](README.it.md) | [Français](README.fr.md)

[Download](https://github.com/t1zzo/classrevive/releases/latest) · [Getting started](docs/getting-started.md) · [For AI agents](docs/mcp.md) · [Command line](docs/cli-reference.md) · [Changelog](CHANGELOG.md)

![The ClassRevive desktop application showing a decompiled Gson class: package tree on the left, the selected source with a green round-trip dot next to each method in the middle, and the class's confidence level and evidence on the right](docs/images/desktop-class-dark.png)

A decompiler gives you Java that looks right. ClassRevive checks it. It runs four decompilers (CFR, Vineflower, Procyon and JADX), recompiles what they wrote, compares every method with the original bytecode, and keeps the version the evidence supports. Each class comes with a trust level:

| Level | Meaning |
|---|---|
| `EXACT` | Recompiles with every signature, and every method body is identical or equivalent to the original |
| `CLOSE` | Every signature matches, but some method bodies differ after recompiling |
| `PER_FILE` | The result as a whole does not compile; this class's file does, against the original classes |
| `PARTIAL` | Signatures are missing, or method bodies were not recompiled |
| `UNVERIFIED` | Not recompiled: its file has compiler errors, or no source |

Use it from a desktop application, the command line, or an AI agent. It runs on your computer and **never runs the code it analyzes**.

## Quick start

You need a Java 21 **JDK** (not only a JRE), because ClassRevive uses javac to check its results. [Eclipse Temurin 21](https://adoptium.net) works on Windows, Linux and macOS.

Download the zip of the [latest release](https://github.com/t1zzo/classrevive/releases/latest), unzip it anywhere, and pick one:

**Desktop.** Open `bin/classrevive-gui` (on Windows, double-click `bin\classrevive-gui.bat`), drop a file on the window and press **F5**.

**Command line.**

```bash
bin/classrevive decompile app.jar --engines all
```

This writes a new `app-classrevive/` folder with the sources (`selection/sources/`), an IDE project (`project/`) and a trust map to open in a browser (`report.html`). Existing folders are never overwritten.

**AI agent.** With Claude Code, for example:

```bash
claude mcp add classrevive -- /path/to/classrevive/bin/classrevive mcp
```

Then ask: *"Decompile C:\samples\app.jar and tell me what it sends over the network."* Other clients: [ClassRevive for AI agents](docs/mcp.md).

To build from source, run `./gradlew :cli:installDist` with JDK 21; the launchers land in `modules/cli/build/install/classrevive/bin/`.

## For AI agents

`classrevive mcp` is a [Model Context Protocol](https://modelcontextprotocol.io) server with 16 tools: decompile, search, read source and bytecode side by side, find usages and callers, see what a program reaches outside itself, rename classes.

One of them settles the problem with letting a model rewrite decompiled code, which is that wrong code can read well. `check_source` takes the model's version of a class, compiles it against the program's other original classes and compares each method with the original bytecode:

```text
COMPILES, NOT PROVED: 1 of 5 methods differ.
DIFFERENT demo.Greeter.twice(I)I
    first difference at normalized instruction 1; original: [iload 1, int 2, imul, ireturn]; recompiled: [iload 1, int 3, imul, ireturn]
```

The agent fixes the method and tries again until the answer is `PROVED`. Setup, tools and safety notes: [docs/mcp.md](docs/mcp.md).

## What it opens

| Input | Notes |
|---|---|
| `.class`, `.jar` | Multi-release jars, jars with libraries inside, class names that differ only by letter case |
| A folder of class files | `build/classes`, `target/classes`, an unpacked jar: one program |
| `.war`, `.ear`, Spring Boot jars | The application's own classes, checked against the libraries it carries |
| `.jmod`, jlink and jpackage images | The program's modules, from the image's `lib/modules` file |
| `.apk`, `.dex`, `.aab`, `.apks`, `.xapk`, `.apkm`, `.aar` | Dalvik code is converted with dex2jar |
| `.zip`, `.tar`, `.tar.gz` | With jars or classes inside |
| `.exe` and other executables | When a jar is inside (Launch4j, exe4j, JSmooth) |

`classrevive identify <file>` says what any file is and whether it holds Java. Details: [inputs](docs/cli-reference.md#executables-bundles-and-android-inputs).

## Obfuscated code

ClassRevive names the techniques it sees and the obfuscator they point to, with a score and the reasons, and undoes what it can before decompiling:

- **By name:** Skidfuscator, Aidsfuscator, Radon 2 and Zelix KlassMaster 27, when the diagnosis is certain enough.
- **By behavior, whatever the tool:** encrypted strings, hidden numbers, and method calls hidden behind `invokedynamic`. The decoder is found in the program and evaluated by a small bounded interpreter, never by the JVM. [How it works and its limits](docs/generic-deobfuscation.md).
- **Control flow:** flattened methods, constant conditions and dead code. [Details](docs/control-flow.md).
- **Names Java cannot write:** classes hidden in the unnamed package, classes called `if` or `do`, methods such as `constructor-impl`. They are renamed in the whole program at once, so that its sources can compile. [Details](docs/portable-names.md).
- **Names:** restored from a ProGuard, R8 or yGuard mapping if you have one; otherwise guessed with `--infer-names` and marked as guesses.

Every rewritten class is checked by the JVM verifier without being initialized. The four named reversals are the best tested; the generic one refuses to act without clear evidence, so some inputs stay as they were.

## Everything else

| Area | What you get |
|---|---|
| Desktop application | One box that finds classes, commands and members, class explorer with a trust filter, live progress, per-method marks, side-by-side engine comparison, find usages, call hierarchy, search as you type, four themes, English and Portuguese ([guide](docs/getting-started.md#4-the-desktop-application)) |
| Better than one engine | Files and methods from different engines combined, compiler errors repaired inside method bodies, each change kept only when the evidence improves ([how](ARCHITECTURE.md#selection-and-composition)) |
| Missing libraries | Pass your own with `--classpath`; otherwise stand-ins are inferred and the result says so ([limits](docs/cli-reference.md#selection-evidence-and-limits)) |
| Diagnostics | Reflection, class loading and crypto clues, compiler fingerprint, known libraries, optional Ghidra triage of native code ([diagnose](docs/cli-reference.md#diagnose)) |
| Reports | Text, JSON with a stable schema, and a self-contained HTML map ([format](docs/reports.md)) |
| Fifth engine | JD-Core, from a jar you supply; used only when it is no worse ([JD-Core](docs/jd-core.md)) |

## Benchmarks

The scoreboard decompiles real open-source libraries downloaded from Maven Central and checked by SHA-256. No rule in ClassRevive was tuned on the two holdout sets. Measured on 2026-12-28 with ClassRevive 1.0.0, all four engines plus combined selection, on Windows with JDK 21:

| Set | Libraries | Compile as a whole | Signatures | Bodies, whole library | Bodies, with per-file credit |
|---|---:|---:|---:|---:|---:|
| `holdout` | 3 | 3/3 | 2,372/2,375 (99.8%) | 1,752/1,765 (99.2%) | 1,752/1,765 (99.2%) |
| `holdout2` | 13 | 5/13 | 21,583/52,080 (41.4%) | 8,774/38,445 (22.8%) | 35,972/38,445 (93.5%) |

- **Compile as a whole**: the selected sources of the whole library compile with javac against its declared dependencies. On `holdout2`, 8 of 13 libraries are still left with 1 to 33 javac errors.
- **Signatures**: classes, fields and methods whose structure matches the original, counted on the classes javac emitted; a library that does not compile contributes little here.
- **Bodies, whole library**: method bodies identical or equivalent to the original after recompilation, counted only for libraries that compile as a whole. The denominator is every method body of the original.
- **Bodies, with per-file credit**: the same, but each file of a library that does not compile is also compiled on its own against the original classes, and its bodies count when that file compiles. It measures how much of the code is right file by file, not a program you can rebuild.

The best single engine, Vineflower, reaches 31,408/38,445 (81.6%) by the last measure on `holdout2`.

None of these numbers measures behavior, and they say nothing certain about other inputs, especially obfuscated ones.

Reproduce them with a JDK 21 checkout:

```bash
./gradlew :cli:scoreboard -PscoreboardSet=holdout
./gradlew :cli:scoreboard -PscoreboardSet=holdout2
```

Each run writes `build/scoreboard/<set>-<timestamp>/benchmark.md`. Per-library numbers, the `dev` set and how to read every column are in [docs/benchmarks.md](docs/benchmarks.md).

## What it does not do

- **It does not prove behavior.** Matching bytecode is strong evidence, not a proof that the program behaves the same everywhere. Results always say `NOT_VERIFIED` for behavior.
- **It cannot bring back what compilation threw away:** comments, formatting, often local variable names, and names an obfuscator removed.
- **It is not a malware scanner or a sandbox.** Its worker processes contain crashes, not hostile code.
- **It does not turn native code into Java.** Programs compiled ahead of time (GraalVM native-image) hold no bytecode to recover.
- Class files built for Java 22 or newer are verified only when a JDK of that version is installed too ([how it is found](docs/getting-started.md#java-22-and-newer)).

## How it works

```text
input ── read as data, never executed
  │
  ▼
normalize ── dex2jar for Android · class folders and libraries of archives · portable names
  │
  ▼
diagnose ── name the obfuscation; reverse what is recognized or proved
  │
  ▼
CFR · Vineflower · Procyon · JADX ── each in its own process
  │
  ▼
javac ── signatures per class · round trip per method
  │
  ▼
select ── rank · mix files · repair · combine methods · keep only what is no worse
  │
  ▼
sources + report.html / report.json + IDE project
```

Each step, and what it refuses to do, is described in [ARCHITECTURE.md](ARCHITECTURE.md).

## Security and responsible use

ClassRevive never runs the code it analyzes: no target class is initialized and no target method is invoked. Bytecode is read as data, and some passes evaluate pure constant code in a bounded static interpreter. After bytecode is rewritten (for example by an obfuscator reversal), the rewritten classes are linked, never initialized, in a separate worker JVM so that the JVM verifier can check them. Decompilers, javac and the other heavy steps run in separate worker JVMs with time, memory and output limits. That is fault isolation, **not an operating-system sandbox**: analyze deliberately hostile files inside a virtual machine.

Only analyze software you have the right to analyze: your own code, open-source code, or cases your license or the law allows. Read the [disclaimer](DISCLAIMER.md) before using ClassRevive on third-party software, and see [SECURITY.md](SECURITY.md) to report a vulnerability. Please do not attach private or proprietary binaries to public issues.

Obfuscator and product names (Zelix KlassMaster, Allatori, DashO, Stringer, ProGuard, R8, Skidfuscator, Aidsfuscator and others) belong to their owners. ClassRevive is not affiliated with any of them, and its detection is heuristic.

## Documentation

- **Use it:** [Getting started](docs/getting-started.md) · [Guia para iniciantes (português)](docs/guia-iniciante.md) · [Command line](docs/cli-reference.md) · [AI agents](docs/mcp.md) · [Reports](docs/reports.md)
- **Obfuscation:** [Detection](docs/obfuscation-detection.md) · [Generic reversal](docs/generic-deobfuscation.md) · [Control flow](docs/control-flow.md) · [Radon and yGuard](docs/radon-yguard.md) · [Zelix KlassMaster 27](docs/zelix-klassmaster.md) · [Inferred names](docs/inferred-names.md)
- **The project:** [Architecture](ARCHITECTURE.md) · [Status](docs/status.md) · [Benchmarks](docs/benchmarks.md) · [Changelog](CHANGELOG.md)
- **Experimental:** [Pass API](docs/pass-sdk.md) · [Sandbox](docs/sandbox.md) · [Behavior protocol](docs/behavior-protocol.md)

## Contributing

Bug reports, fixtures and pull requests are welcome; see [CONTRIBUTING.md](CONTRIBUTING.md). The full check is `./gradlew test :cli:installDist :cli:distZip`. The most useful bug report is a failure reduced from your own or openly licensed code with the [failure lab](docs/cli-reference.md#failure-lab).

## License

ClassRevive is licensed under the [ClassRevive License 1.0](LICENSE): free to use, including commercially, modify and redistribute with credit; forks may not use the ClassRevive name or visual identity. The distribution bundles CFR (MIT), Vineflower, Procyon and JADX (Apache-2.0), ASM (BSD-3-Clause), FlatLaf (Apache-2.0), RSyntaxTextArea (BSD-3-Clause), dex2jar (Apache-2.0) and other libraries under their own licenses; see [NOTICE](NOTICE), [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) and [third-party-licenses/](third-party-licenses/). The optional JD-Core engine is not part of the distribution: you supply its jar (GPL-3.0) and it runs in its own JVM; see [docs/jd-core.md](docs/jd-core.md).
