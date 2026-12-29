# Changelog

All notable changes to ClassRevive are listed here. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and versions follow [Semantic Versioning](https://semver.org/). From 1.0.0 on, command names and options, the layout of result folders and `schema_version` 1 of the reports change only in ways that keep existing scripts working until 2.0.0. The pass API, the sandbox, the behavior protocol and the failure lab are experimental and may change in any version.

## [Unreleased]

## [1.1.0] - 2026-12-29

The desktop application, redone where it was slow or crowded. How programs are decompiled does not change, apart from the fix at the end of this list.

### Desktop application

- **Find anything** (Ctrl+K, or the box in the toolbar): classes, every command and recent files in one list. `>` shows only commands and `@` the fields and methods of the open class (also Ctrl+F12).
- **Go to class no longer freezes the window.** Each letter used to lay out the whole list again: 6 to 14 seconds with 684 classes on one machine, now a few hundredths of a second.
- A cleaner window: a shorter toolbar, the bottom panel only while it has something to show, fewer lines and boxes, lists that keep their rhythm.
- **Preview tabs.** A single click in the explorer shows a class in one reusable tab; a double click keeps it. Ctrl+Shift+T reopens the tab just closed.
- **Settings in five pages**, with a preview of each theme. New: soft dark and high contrast themes, five accent colors, text size, spacing, code font, line wrap, line numbers, current line, marked occurrences, folding, packages as a tree, how many tabs stay open, reopening the last file and its tabs, a taskbar notice when a decompile ends, the memory in use (now hidden unless asked for), and back to defaults.
- Automatic reversal of recognized obfuscation can be turned on and off in the settings; a notice already pointed to that option, which did not exist.
- Search in code runs while you type, on several threads, with whole words and regular expressions.
- Alt+1, Alt+2 and Alt+3 show or hide the panels, F11 leaves only the code, Alt+Z wraps long lines. The window's size and its panels' sizes are remembered.
- A folder of class files opens as one program, as on the command line, and the file chooser lists every format the application reads.

### Fixed

- On Windows, an engine that deletes its own temporary folders while it runs, as JADX does, could occasionally be stopped and reported as failed (`WORKER_RUNTIME_FAILURE`, `AccessDeniedException`). A folder caught in the middle of being deleted is now skipped.

## [1.0.0] - 2026-12-28

The first stable release.

### AI agents

- `classrevive mcp` serves AI agents over the Model Context Protocol: 16 tools to identify, decompile, search and read a program, follow its calls, and rename its classes, plus three ready-made tasks. It speaks the stateless 2026-07-28 version of the protocol and the earlier ones, works on the same result folders as the command line and the desktop application, and can be limited to given folders with `--root`. Setup in `docs/mcp.md`.
- `check_source`, one of those tools, proves a repair: a new version of a class is compiled against the program's other original classes and each method is compared with the original bytecode.

### Deobfuscation

- Generic reversal (`transform --passes generic`), independent of any obfuscator: string and number decoders applied to constants, tables a class initializer decodes, and `invokedynamic` sites linked by a bootstrap method of the jar are evaluated by a new bounded static interpreter and replaced by the constant, call or field access they give. Decoders keyed by the calling class and method are covered. The jar's code is never loaded or run. `decompile` applies it by itself when the diagnosis counts encrypted values or hidden calls and no dedicated reversal fits; before, those jars were only diagnosed. See `docs/generic-deobfuscation.md`.

### Inputs

- A folder of class files, such as a build's `build/classes` or `target/classes`, is decompiled as one program: classes are placed by their own names, and jars found below it join the class path. A folder of jars or of loose classes is still taken file by file.
- New formats: `.ear` (the classes of its modules together, their libraries on the class path), `.aar`, `.tar`, `.tar.gz` and gzipped files, and the `lib/modules` file of a runtime image made by jlink or jpackage (the program's own modules, read without loading anything from the image).
- A zip whose classes sit below a folder that is not their package, such as a zipped build folder, is read by the classes' own names.
- A jar that carries its libraries as nested jars (Fabric and Forge mods, Eclipse's "jar in jar") gives them to the verifier, so its sources are checked against the real libraries.
- `.jar` files that hold other jars are identified before they are decompiled, so their results now have an `input-origin` folder.

### Recovery

- Names Java source cannot write no longer keep a program from compiling: classes of the unnamed package used from a named one move to a package, reserved words used as class or package names get a suffix, a class named like a package moves aside, and members that are not private (Kotlin's `constructor-impl`) are renamed everywhere at once. Libraries given with `--classpath` are copied with the same names for the compiler. See `docs/portable-names.md`.
- Private members used across nested classes that an obfuscator split into separate files, and synthetic members the compiler hides (Kotlin's default arguments), no longer keep files from compiling.
- Two known gaps in engine output are closed when the class file proves what is missing: Kotlin 1.9 enums, whose entry list named an array the engines drop, and JADX lambdas that capture `this`. The corrected copies are in `engine-fixes/`; the engines' own output stays as written.
- A jar with a `package-info` class and class names that differ only in letter case is decompiled; before, the job stopped.

### Performance

- The per-file swap compiles the engines' versions at once, within the job's worker limit, instead of one engine after the other. It chooses the same versions; the step is shorter when the machine has processors free.

### Documentation

- The README is rewritten in all five languages, with the benchmark measured again on this version.

## [0.5.0] - 2026-12-26

### Inputs

- Spring Boot jars, `.war` and `.jmod` files are taken directly by `decompile` and `diagnose`: the classes and resources of their class folder (`BOOT-INF/classes`, `WEB-INF/classes`, `classes`) become the program. A Spring Boot jar failed before with "class entry identity mismatch", and the others were only named. `decompile` also gives the libraries they carry to the compiler, merged into one jar with the first definition of each class, so the sources are checked against the real libraries without `--classpath`.
- Android app bundles (`.aab`) and split APK sets (`.apks`, `.xapk`, `.apkm`) are converted like an APK: the dex files of the base and of every module or split that has code, the base first. An app bundle's protobuf manifest is not decoded.
- A folder given to `decompile` also contributes these files, and the desktop opens them.
- Known limit: the JDK's own modules (a jmod such as `java.logging`) are decompiled but do not recompile, because javac refuses packages the JDK already has.

### Verification

- Classes built for Java 22 and later are recompiled and round-tripped when a newer JDK is installed; before, they always reported `UNSUPPORTED_RELEASE`. ClassRevive itself still runs on Java 21. The JDK is found through `-Dclassrevive.jdk`, `CLASSREVIVE_JDK`, `JAVA_HOME` or the usual install folders (`none` turns the lookup off), and nothing is downloaded. Without one, the message says what to install. Preview class files are still unsupported.

### Engines and selection

- Per-file swap: when the selected sources do not compile as a whole, each file is measured on its own in every other engine's version, and a version is taken when it is no worse on both measures (classes that compile, method bodies that round-trip) and better on one. The swapped result is kept only when no measure of the whole gets worse. The decision is in `per-file-swap/swap.txt`, `selection.txt`, `report.json` (`per_file_swap`) and `report.html`.
- The step that fills in missing classes prefers versions javac did not stop on while parsing, and never replaces a mix that parses with one that does not.
- Larger heaps for very large inputs: up to 2 GiB for class jars over 8 MiB and 3 GiB over 16 MiB, bounded by the machine's memory shared among the workers. Vineflower and Procyon spent their whole time limit collecting garbage on a large Android app in 1 GiB.
- The source files an engine had written when it reached its time limit are counted in its result.

## [0.4.0] - 2026-11-20

### Engines and selection

- JD-Core can be added as an optional fifth engine, from a jar you supply through `CLASSREVIVE_JDCORE_JAR` (GPL-3.0: never bundled, downloaded or compiled against; it runs by reflection in its own JVM) and named with `--engines ...,jd-core`. With other engines, the job selects with and without it and keeps the result with it only when it is no worse on every measure (complete, compiled, signatures, classes compiling on their own, bodies) and better on one; the decision is in `guard/guard.txt`, `selection.txt` and `report.txt`, and the other run stays in `guard/`. The worker writes one file per class JD-Core prints on its own (read from `InnerClasses` with JD-Core's rule), gives each class 30 s, escapes half surrogate pairs, and leaves out the nameless `MethodParameters` entries javac 21 writes, which JD-Core 1.1.3 fails on. `classrevive engines` shows its status. See `docs/jd-core.md`.
- The engine cache (`--engine-cache`) also keeps runs the engine itself ended with a nonzero exit code, with the sources they wrote and their `engine.log`: JADX exits 1 on most real jars and Procyon on some, and those runs repeated in every variant of every benchmark. A reused failure keeps its status (`FAILED`), exit code and log. Timeouts, output-budget refusals, cancellations and workers that could not start still run again.
- Inferred stand-ins for missing libraries never give a type a supertype that reaches one of its own member types. Converted Android code could lead there (`Drawable` placed below `AdaptiveIconDrawable`, which implements `Drawable.Callback`), and javac's "cyclic inheritance" then stopped every file naming the type, so the per-file round trip of a large APK compiled nothing.
- Hybrid selection no longer keeps a replacement that fixes its own file but breaks the files that use it (a decompiler declaring a `throws` clause the bytecode does not, so every caller fails): when both mixes parse, the errors that grew in other files are charged to the replacements whose class they name (by simple name in the same package, by qualified name from another), and a replacement whose charge outweighs what it fixed is reverted. javac now reports up to 100,000 errors per compilation instead of 1,000, so per-file counts on large inputs are no longer cut short; the compiler log still prints the first 1,000.

### Deobfuscation

- BlackObfuscator (Android dex control-flow flattening): `decompile` applies the control-flow pass on a HIGH diagnosis. Its dispatchers, `switch (s.hashCode() ^ k)` on a state string kept in locals, are now threaded: a constant string's `hashCode()` and `length()` count as side-effect free, and a store inside a dispatcher is skipped when only the dispatcher reads that local and nothing jumps into its middle.
- Zelix KlassMaster 27 for Java 7 and later targets: the `zkm` pass now also reverses the `invokedynamic` shape, and `decompile` applies it when the diagnosis names `Zelix KlassMaster` with HIGH confidence. Each class's key comes from the obfuscator's own key generator, interpreted statically by a new bounded interpreter (`ZkmRuntime`: objects of jar classes, modelled JDK collections, DES on constants, super classes initialized first as the JVM does). String and number sites become their values, and the bootstraps, resolvers, decryptors and decrypting initializers go. A class whose key fails DES's padding check anywhere is left as it is. Classes whose initializer is native code keep their sites. See `docs/zelix-klassmaster.md`.
- Exception obfuscation: `catch (RuntimeException e) { throw a(e); }` through a helper returning its argument loses the helper, then the handler that only rethrows (also in javac's `astore; aload; athrow` shape).
- `decompile`'s own reversal accepts archives whose class names differ only in letter case; they are made portable right after it, as before.

### Detection

- New rules for native-obfuscator (radioegor146) and its forks such as native-obfuscator-plus, j2cc, BytecodeVM and the alpheratz obfuscator, from shapes that survive their configurable names: native-obfuscator's `registerNativesForClass(int, Class)` loader and registering initializers; j2cc's `bootstrap`/`initClass`/`doInit` loader, `j2cc/natives.bin` resources and `j2$mh` method-handle calls; BytecodeVM's `execute(code id, receiver, Object[] args)` stubs and `$CodePool`; alpheratz's table-keyed numbers and booleans, goto traps, trash predicates and trash `throws`. The generic native-layer hypothesis is no longer reported beside a recognized transpiler. See `docs/obfuscation-detection.md`.
- Branchlock 4 (loerting/branchlock_obf): its watermark and demo markers, leftover annotations, its hash-keyed reference lookup class, its per-class string tables decrypted in `<clinit>` with a stack-trace check, and its crasher classes.
- BlackObfuscator (CodingGay/BlackObfuscator): methods flattened behind `switch (state.hashCode() ^ k)` dispatchers.
- Ambien (iiiiiiiris/Ambien): its archive comment, red herring class, string decryptor, reference hider and crashers. The detector now also reads the archive comment and directory entries (a class hidden as `X.class/`).

### Desktop

- A redesigned desktop with the same layout and identity. Both themes are built on one set of colors (the light theme gets its own warm palette and syntax colors), headings use semibold type, and selections, menus and popups are rounded.
- Start screen: cards for opening a program or a saved result, a drop zone that lights up while a file is dragged over the window, recent files tagged *result* or *not found* with *Clear list*, and a three-step "How it works" on the first run.
- Explorer: a confidence filter (one level, or the classes that need attention), class counts per package, resources shown by name with their folder, and a message with *Clear filters* when nothing matches.
- Editor: the views are buttons (*Selected*, *CFR*, *Vineflower*, *Procyon*, *JADX*, *Bytecode*); before a decompile a strip explains that the text is bytecode and offers *Decompile*.
- Overview: a verdict in plain words (never a "recovery %", never a behavior claim) with a link to the classes that need attention, tiles that wrap instead of cutting, a confidence legend whose rows filter the explorer, and the engines as a table.
- Toolbar: *Decompile* carries its options in an attached arrow, *Cancel* shows only while a decompile runs, and a button switches between light and dark. The status bar shows the result's state and the memory in use. Tabs close with a middle click and offer *Close other tabs* and *Close all tabs*.
- Activity as a timeline, search hits with the match highlighted, a color legend in the engine comparison, redesigned decompile options, settings, shortcuts (F1, drawn as keys) and about dialogs, and error dialogs whose technical details fold behind *Show details*.
- Fixed: opening another input kept the previous decompile's stage times; "open at line" (search hits, javac errors) could land on line 1; centering the caret of a tab not yet on screen threw an exception; the inspector listed every level at zero for results without levels; the disabled main button looked brown.
- Faster: the code font is looked up once instead of on every repaint of code lists, method evidence and javac errors are located off the event thread, very large files (over 1.5 million characters or 30,000 lines) open without code folding, and the Windows theme lookup no longer delays the window.
- macOS: shortcuts use the Command key and the menu bar is the system one.
- The Skidfuscator question and the obfuscation details are dialogs of cards saying what each answer does; "Which one?" (several members match a name) has a filter; the Usages panel explains how to start before the first search.
- Accessibility: every toolbar button has a name a screen reader can say, painted cards and the Decompile button speak as buttons, and recent files and the overview's legend rows are reached with Tab and run with Enter.
- Fixed: in a narrow editor the header cut the class name (showing only its package) and dropped the level chip; the class name now comes first and the chip stays.
- `decompile` names a missing input (not found, a folder, a symbolic link) with its path before preparing anything; the exit code is unchanged.

### Reports

- `report.html` uses the desktop application's level colors (*close* was green and *per-file* blue there; now blue and yellow, as in the desktop), its black and orange look in both light and dark color schemes, and opens with one sentence saying what the result means. Statuses and the selected candidate read as words ("Compiles", "Methods combined"), the legend gives each level's share, and buttons under it show only one level or the classes that need attention. The page still runs no script and loads nothing from the network: the filter is plain CSS.
- The dependency jar copies that every compile stage makes in its `*-dependencies/` folder are removed once the job is done. Each stage reads them only while it compiles, and on a large obfuscated jar with a dozen dependencies they were about four fifths of the output (1706 MB down to 346 MB, identical results). `dependencies.txt`, with every jar's SHA-256 and class count, stays in each folder; `report.txt` and `report.json` (`dependency_copies_removed`) record what was removed. A job that fails before its reports keeps its copies.

### Benchmark

- `benchmark --variants combined` runs only the combined selection of each sample, without one row per engine. A change to the selection leaves the single-engine rows as they were, and they took a third to a half of a run's time in our measurements. It needs at least two engines; `benchmark.json` records `variants_run` and lists `single_engine_variants` as not measured, and a run in one mode never resumes the other. The default, `all`, is unchanged.

### Documentation

- The README in Spanish, Italian and French, full translations of the English one, and an updated Portuguese README; every README links the others.
- `docs/jd-core.md`: installing the optional JD-Core engine, its license, and the never-worse guard.

### Build

- The GitHub Actions used by CI were updated to their current versions.

## [0.3.0] - 2026-11-11

### Deobfuscation

- Zelix KlassMaster 27 support: detection and a static reversal pass (`zkm`), applied automatically by `decompile` on a HIGH diagnosis. Method keys are propagated across the jar, strings and numbers decrypted, reflective accesses written back as direct instructions, parameters packed in `Object[]` restored without their keys, opaque flags folded under a proof and decrypting initializers removed. Protected methods nothing calls have no key in the jar and stay as they are. See `docs/zelix-klassmaster.md`.

### Engines and selection

- A new source repair puts back the cast a decompiler drops after a raw `toArray(T[])`.

## [0.2.0] - 2026-11-10

### Deobfuscation

- General control-flow simplification (`transform --passes control-flow`), independent of any obfuscator: opaque predicates proved constant (constants, proved `static final` fields, intervals, parity, value numbers, pure calls), dispatcher unflattening, throw-to-goto rewriting, dead and unreachable code removal. Every change is audited and the JVM verifier links the result. See `docs/control-flow.md`.
- Radon 2 support: detection rules and a static reversal pass (`radon`) for its number and string encryption, `invokedynamic` references and flow shapes, applied automatically by `decompile` on a HIGH diagnosis. Measured on a synthetic jar that reproduces Radon's documented shapes; runs of the real tool on the corpus are still pending. See `docs/radon-yguard.md`.
- yGuard support: detection of its renaming, and `rename --yguard-log <yguardlog.xml[.gz]>` restores original names from its log where that is safe.

### Renaming

- Inferred names (`decompile --infer-names off|high|medium|low`, off by default): readable names for obfuscated classes, private fields, private methods and locals, guessed from bytecode evidence (`toString` and message labels, parameter names, property keys, types, getters and setters). Every name carries its rule, evidence and confidence and is listed in `inferred-names/`. See `docs/inferred-names.md`.

### Desktop application

- A Deobfuscation panel in the result overview: what was identified, what was reversed (with counts), what could not be recovered, and warnings, read from the reports.
- Tidier overview, inspector and activity panels: clearer hierarchy, spacing, warnings and per-step progress.

### Engines and selection

- Inferred stand-ins for missing libraries are typed from the original bytecode: supertypes between missing types and to JDK types (from values passed, stored, returned or cast where another type is expected), element types of collections, `Iterable` for types used in for-each loops, `throws` clauses of overridden methods, nested annotation kinds and functional interfaces used as lambda targets. Uncertain choices are reported. On a mod jar decompiled without its game libraries, whole-tree javac errors dropped from over 1,000 to 190 and per-file recovered method bodies rose from 5,274 to 8,576.

## [0.1.0] - 2026-10-31

First public release. Requires a Java 21 JDK.

ClassRevive is released under its own permissive license, the ClassRevive License 1.0 (`LICENSE`): commercial use, modification and redistribution with credit; the name and visual identity stay with the project. Bundled libraries keep their own licenses (`third-party-licenses/`).

### Engines and selection

- CFR 0.152, Vineflower 1.11.1, Procyon 0.6.0 and JADX 1.5.3, each in its own worker JVM with time, heap, log and output budgets and stable outcome codes; `--engines` picks any subset, and engine outputs can be cached (`--engine-cache`).
- Every candidate is recompiled by javac in a worker and measured: structural signature coverage per class, and a per-method round trip of each recompiled body against the original bytecode, with normalizations for javac variations and decompiler rewritings that keep JVM semantics.
- Deterministic ranking, bounded hybrids guided by javac's per-file errors, filling of classes an engine left empty or missing, compiler-guided source repairs, swaps after repair, and per-method composition that takes a body from another engine only when it compiles and its round trip is identical or equivalent.
- Inferred stand-ins for types no input or `--classpath` jar supplies, on the compiler's class path only; such results are marked stub-backed.
- Readable ASM fallback of the original instructions when recovery is partial.
- Compiler idioms undone in the selected sources, guided by the original bytecode and kept only when the file still compiles and its round trip does not get worse: enum switches lowered to switch maps or `ordinal()`, synthetic `access$` accessors and similar lowered forms.

### Inputs

- `.class` and `.jar` inputs, multi-release jars (decompiled at their base version, variants listed), several inputs or a folder per run.
- Portable names for classes that collide by letter case or are no Java identifiers, and for private members with non-identifier names, applied before the engines with the mapping kept.
- `identify`: executables, installers, native images and archives recognized from their bytes; a jar embedded in an executable, or the main jar of a bundle of jars, is extracted as data and decompiled.
- Android APK and dex inputs converted by dex2jar in a worker and normalized for Java decompilers; JADX can read the original dex; a local Android SDK is used when present; `AndroidManifest.xml` decoded and summarized.

### Deobfuscation

- Static obfuscation profile and obfuscator hypotheses with scores and reasons (Zelix KlassMaster, Allatori, Stringer, DashO, ProGuard/R8, native layers, Skidfuscator, Aidsfuscator), documented in `docs/obfuscation-detection.md`.
- Skidfuscator and Aidsfuscator reversals as whole-jar passes, checked by the JVM verifier without initializing classes; `decompile` applies them automatically on a `HIGH` diagnosis (`--deobfuscate auto|off`).
- ZKM opaque-predicate flags proved constant over the whole jar are folded before the engines.
- Opt-in bounded passes: integer constant, unary and branch folding, adjacent string operations, and a static decoder for pure `(String)String` methods.

### Renaming

- `rename`: deterministic aliases, explicit mapping files or an imported ProGuard/R8 mapping, applied to class sets, private members, manifests, `META-INF/services` and literal reflection calls, with forward and inverse maps and per-reason skip evidence.

### Diagnostics

- `diagnose`: static invokedynamic, reflection, class-loading and crypto references as clues, compiler fingerprint (javac with a version lower bound, ecj, Kotlin, Scala, Groovy) and embedded library recognition.
- Optional `--native` triage of bundled native libraries, with an external Ghidra when the user has one.

### Reports

- `report.txt`, `report.json` (schema v1), a self-contained `report.html` confidence map per class, and an IDE project export (`project/`).
- `compare-reference` scores a decompile against an original jar, for answer-key corpora.

### Desktop application

- `classrevive-gui` (or `classrevive gui`): open or drop a file, browse packages, classes, resources and bytecode, decompile with progress and cancellation, read the selected source or any engine's version, per-class confidence and per-method round-trip marks, javac errors underlined, side-by-side engine comparison, obfuscator banner with reversal, find usages and call hierarchy, go to class, code search, export as a project or a zip, dark and light themes, English and Portuguese.

### Measurement

- `benchmark` with per-engine and combined variants, separate compilation, structural and round-trip metrics, and per-file partial credit reported apart.
- Scoreboard on hash-checked Maven Central libraries (`./gradlew :cli:scoreboard`, sets `dev`, `holdout`, `holdout2`).
- Failure lab: capture, ASM minimization under the JVM verifier, promotion to permanent regression cases checked by `./gradlew test`.

### Documentation

- README in English and Brazilian Portuguese, a getting-started guide in both languages, a command-line reference, a benchmarks page with the measured scoreboard and how to reproduce it, a security policy and a disclaimer on responsible use.

### Platforms

- Builds and tests pass on Linux, macOS and Windows in CI. Paths through system symbolic links (such as macOS temporary folders) are accepted; links inside inputs and outputs are still refused.

### Safety

- Target code is never run: no target class is initialized and no target method is invoked. Rewritten classes are only linked, in a worker JVM, so the JVM verifier can check them. Worker JVMs drop injected JVM options. Worker isolation is fault containment, not an operating-system sandbox.
- Bounded intake (256 MiB input, 16 MiB per entry, 512 MiB expanded, 20,000 entries); dependencies are never downloaded.
