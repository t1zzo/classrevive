# ClassRevive documentation

The root [README](../README.md) gives an overview and a quick start. [ARCHITECTURE.md](../ARCHITECTURE.md) explains how the pieces fit together, and [CHANGELOG.md](../CHANGELOG.md) lists what each release contains.

## Using ClassRevive

- [Getting started](getting-started.md): install, decompile and read the result, step by step
- [Guia para iniciantes (português)](guia-iniciante.md): the same guide in Portuguese
- [Command-line reference](cli-reference.md): every command, option, output and limit
- [ClassRevive for AI agents (MCP)](mcp.md): set up the server, its tools, and how a repair is proved
- [Status: what works and what remains](status.md)
- [Benchmarks](benchmarks.md): the scoreboard, how to run it and the latest numbers
- [Report format](reports.md): `report.json`, `benchmark.json` and the failure-lab files
- [Static obfuscation detection](obfuscation-detection.md): techniques, rules, scores and thresholds
- Undoing obfuscation: [generic reversal](generic-deobfuscation.md), [control flow](control-flow.md), [Radon and yGuard](radon-yguard.md), [Zelix KlassMaster 27](zelix-klassmaster.md), [inferred names](inferred-names.md)
- [Names Java cannot write](portable-names.md): what is renamed so that the sources can compile
- [JD-Core as an optional fifth engine](jd-core.md): install, license, and the never-worse guard
- [Static dynamic-linkage diagnostics](dynamic-diagnostics.md)

## Policies

- [Security policy](../SECURITY.md) and [disclaimer](../DISCLAIMER.md)

## Experimental

- [Pass API and ordering contract](pass-sdk.md)
- [Sandbox status and limits](sandbox.md)
- [Behavior evidence protocol](behavior-protocol.md)

## Maintainers

- [Release checklist](releasing.md)
- [Third-party notices](../THIRD_PARTY_NOTICES.md) and [NOTICE](../NOTICE)
