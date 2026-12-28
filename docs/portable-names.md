# Names Java cannot write

The JVM accepts almost any name in a class file. Java source does not, so a program can run well and still have no Java source that compiles, whatever the decompiler. Obfuscators cause this on purpose or by picking short names; Kotlin does it for its own reasons. `decompile` renames such things before any engine runs, in the whole program at once, and checks the result under the new names.

| What | Example | Becomes |
|---|---|---|
| Classes of the unnamed package used from a named one. Java has no way to refer to them. Obfuscators that move every class to the root (ProGuard's `-repackageclasses ''`) cause it | `bew` used by `app.Main` | `unnamed.bew`; the whole unnamed package moves together |
| Reserved words as class, package or nested class names | `p.if`, `p.A$do` | `p.if_`, `p.A$do_` |
| A class with the full name of a package | `p.a` beside `p.a.b` | `p.a_cr2` |
| Classes whose names differ only in letter case | `p.A` and `p.a` | `p.a_cr2` |
| Characters no Java name has | `a-b.1st` | `a_b._1st` |
| Fields and methods with such names, private or not | `do()`, Kotlin's `constructor-impl` | `do_()`, `constructor_impl` |

A member that is not private is renamed by its name, the same way everywhere, so what it overrides and what overloads it stay as they were. New names never meet an existing one.

## Access Java cannot express

Two more things the JVM allows and Java source does not are handled in the same step:

- **Private members across files.** Since Java 11, nested classes use each other's private members directly. When an obfuscator gives nested classes unrelated names, each one gets a source file of its own and that access no longer compiles. Such members become package-private. A method stays private when a class above or below it in the hierarchy has the same signature, since one would then override the other.
- **Synthetic members.** The compiler does not see members a class file marks as synthetic, such as Kotlin's `startsWith$default` or its constructors with default arguments, even when the program calls them. The compiler gets copies of the class files where the members the program calls lose that mark. The classes the sources are compared with keep it.

## Libraries

Sources that call `Box.constructor_impl(...)` need a library that has it. When a library given with `--classpath` declares a renamed class or member, or a synthetic one the program calls, the compiler gets a copy of the library with the same new names, in `portable-names/libraries/`. Your file is only read. Missing libraries are inferred from the renamed classes, so they agree by themselves.

This means the recovered project compiles against those copies, not against the original library: Java cannot call the original name.

## Where it is recorded

`portable-names/mapping.txt` has every rename, in the format `classrevive rename --mapping` reads. `portable_names` in `report.json` lists them too; `everywhere` holds the unnamed package's new name, the member names and the copied libraries.

The mapping file has a few lines of its own for this:

```text
option names = portable
option unnamed-package = unnamed
option nest-access = package
method *#constructor-impl = constructor_impl
```

## What stays as it was

- **Android inputs** keep their unnamed package, reserved words and members that are not private. JADX reads their original dex files, which would no longer match.
- **Names used as data.** A member of an annotation type or a record, and a name a bootstrap method of the program receives, are left alone.
- **Text.** A class or member named in a string, such as an argument of `Class.forName`, is rewritten only where [`rename`](cli-reference.md) rewrites it.
- If the wider renames cannot be applied, the job goes on with only the ones the file system needs.
