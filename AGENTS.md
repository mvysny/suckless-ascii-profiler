# Suckless ASCII Profiler — AGENTS.md

## What this is

An embedded JVM profiler which you start and stop at will from your code, and it will dump the profiling info into
the console:
* Identifies longest-running methods in your code. Just follow the largest percentage trail.
* Uses thread stacktrace sampling, so the overhead is negligible. The accuracy
is not that great, but it definitely can identify the bottleneck in your code.

## Promises

- **Embedded: started and stopped by the profiled code itself.** No Java agent, no attaching, no remote JVM — `start()`/`stop()` or `profile {}` around the suspect code is the whole setup.
- **Sampling, never tracing.** Thread stacktraces on a timer, no bytecode instrumentation, so the overhead stays negligible.
- **Plain text on stdout.** The dump reads in any console or log: a tree, colours optional, every frame an IDE-clickable `at …` line; or folded stacks, a line per stack for grep, scripts and flame-graph tools.
- **No runtime dependency beyond the Kotlin stdlib, 2.2 or newer.** Dropping it into an app adds nothing to that app's classpath.

## Design docs

| File | Owns | Loaded |
|---|---|---|
| `README.md` | the pitch, usage, the tuning tips, how stacktrace sampling works and how far to trust it | — |
| `CONTRIBUTING.md` | the release flow | — |
| `AGENTS.md` (this) | promises, invariants, the module map, conventions, commands | every turn |
| KDoc in `src/main/kotlin/` | what one symbol does — each `SucklessProfiler` setting's meaning and default | at the symbol |

Every fact lives in exactly one of these; the others link to it.

## Invariants

- **The sampler thread only appends to a concurrent queue; `stop()` cancels it without waiting and builds the tree from a copy.** A sample may still be in flight after the cancel, so anything the sampler shares must be thread-safe.
- **A dump is built in full, then printed with one `println`.** The profiled app prints too, and line-by-line output interleaves with it.

## Module map

One package, `com.github.mvysny.sucklessprofiler`, no nested `AGENTS.md`. One line per file:

- `SucklessProfiler.kt` — the public entry point: the settings, `start`/`stop`/`profile`, the dump; the sampler and its shared daemon executor.
- `CallTree.kt` — the immutable result: cutting the shared frames, re-rooting, collapsing, sorting, group totals, the pretty-printed tree and the folded stacks.
- `Utils.kt` — class-name globbing and the ASCII tree drawer.
- `Demo.kt` — the `main` behind `./gradlew run`.

## Conventions

- **Kotlin 2.2 API and language level, kotlin-stdlib 2.2.21 in the POM**, whatever the Kotlin compiler; `build.gradle.kts` says why. Raising the floor means bumping all three together.
- **Kotlin/JVM, Java 17 bytecode, no Gradle toolchain.** `-Xjdk-release=17` / `options.release` keep calls on Java 17's API whatever JDK runs Gradle; raising the target means updating CI's matrix too.
- **Java callers are first-class.** The README shows Java usage first; a defaulted parameter of a public function carries `@JvmOverloads`.
- **Diagnostics go to stdout too** (`println`, `printStackTrace`); no logging framework.
- **Tests: JUnit 6 with `kotlin.test` asserts** — backticked `@Test` names, a `@Nested inner class` per group, `expect(…) { … }`; build call trees by hand with `tree {}` from `CallTreeTest.kt`.
- **Pretty-print tests compare the whole rendered text** in a `trimIndent()` raw string; the padding is part of the output.
- **No linter and no formatter** are configured; match the file you are in.

## Commands

- `./gradlew` — `defaultTasks = clean build`: compiles, runs the tests, builds the jars (Dokka HTML fills the javadoc jar), runs `designTripwires`.
- `./gradlew test --tests 'com.github.mvysny.sucklessprofiler.CallTreeTest$Collapse'` — one nested class. Failed-test stack traces already print (`exceptionFormat = FULL`); no need for `--info` / `--stacktrace`.
- `./gradlew test koverHtmlReport koverLog` — test coverage (Kover): the line coverage on the console, the per-line report in `build/reports/kover/html/index.html`; `Demo.kt` is excluded.
- `./gradlew run` — the demo; it profiles a fetch of `https://aedict-online.eu`, so it needs the network.
- `design/verify_design_tripwires.sh` — the doc layer alone; also part of `./gradlew check`.
- CI (`.github/workflows/gradle.yml`) runs `./gradlew clean build` on JDK 17/21/25, and the tripwire in a job of its own.
- Releasing: the steps in `CONTRIBUTING.md`.

## Skills this project follows

- **KDoc states each fact once, at the level it belongs** — one summary sentence, an example over prose, `@throws` for every `check`/`require`; the `writing-kdoc` skill has the rules.

## Maintenance of this file

Loaded every turn; cap 34 KB. Over it, in this order:
delete what has no home — status, history, class lists, what the code already says; trim
each line to its fact plus one clause and send the explanation home — why →
`design/decisions.md`, how across symbols → `design/architecture.md`, how in one symbol →
its doc comment, what upstream does → `design/research.md`; only then a module's own
`AGENTS.md`, peripheral modules first, never the core. Never paraphrase a lazy entry into a
line here. `design/verify_design_tripwires.sh` checks the cap and the cites.
