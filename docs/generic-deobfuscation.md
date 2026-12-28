# Generic deobfuscation (`generic`)

**Goal:** give back the strings, numbers and calls an obfuscator hid, without knowing which obfuscator it was.

The dedicated reversals (`skidfuscator`, `aidsfuscator`, `radon`, `zkm`) model one tool each. Every other tool still has
to leave the same thing in the bytecode: a decoder, applied to constants. This pass finds that shape, works out what the
decoder gives, and writes the result in its place.

```bat
classrevive transform app.jar --output app-clear --passes generic
```

`decompile` runs it by itself (`--deobfuscate auto`, the default) when the [diagnosis](obfuscation-detection.md) counts
encrypted strings, encrypted constants or hidden calls and no dedicated reversal applies.

## What it undoes

| Shape | Becomes |
| --- | --- |
| A static decoder called with constants: `a.a("…")`, `b(1234, -77)` | the string or number |
| The same, keyed by the calling class and method through a stack trace | the string, answered from the call's own position |
| A `String[]` the class initializer decodes, read with constant indexes | the string |
| A number kept as an XOR of two literals, or with a table entry | the number |
| An `invokedynamic` whose bootstrap is a method of the jar | the call, field access or constant it links to |

Decoders and bootstraps that lose their last use are removed.

## How a value is proved

`Machine` interprets bytecode on values of its own. It never defines, loads or initializes a class of the jar.

- **Closed JDK subset.** Only an allowlist of pure JDK classes is reached (strings, wrappers, arrays, digests, ciphers in
  decrypt mode, Base64, a few collections). Files, network, environment, time and random seeds are refused.
- **Static fields.** A field counts only when every write to it was followed, and when nothing else in the jar can change
  the array or object it holds.
- **Twice.** Each evaluation runs twice and must agree, so a decoder's cache does not matter and one with state is refused.
- **Bounded.** Steps, call depth, array sizes and objects have limits. Past them the site is left as it was.
- **Checked.** A changed method must pass ASM's verifier or it is restored, and the JVM verifier then links the output
  (linking runs no code of the jar).

## How ordinary code is left alone

Ordinary code also calls static methods on constants, and some of them XOR. A decoder is accepted only when all of this
holds: it XORs or uses a cipher; it is used in three places or more, or on text no one types; its results are readable;
and they are not its inputs again. On 18 library jars (Guava, Commons, Ant, ASM, Gson and others) and on about a thousand
JDK classes the pass changes nothing.

## Limits

- A key that arrives at run time (a file, the network, a native library, the caller's own arguments) cannot be proved.
- Text encrypted twice, with the second key passed by the caller, is left as it is.
- Call sites that link themselves lazily, on the first call, are not resolved; Zelix KlassMaster's are the `zkm` pass's work.
- Names are not restored, and control flow is the [control-flow pass](control-flow.md)'s work.
- The committed tests use shapes written for this project, not the output of each tool. Coverage of a given obfuscator is
  only as good as its likeness to those shapes.

The report (`jar-passes.txt`) lists what was decoded and, by reason, what was left.
