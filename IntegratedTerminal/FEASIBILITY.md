# FEASIBILITY.md

(Phase 1 findings, updated with outcomes after implementation.)

## Verdict
A genuine PTY terminal embedded in a Burp tab is feasible, and on Linux it was built and tested (74 automated checks). Embedded elevation is feasible on Linux/macOS (sudo in the PTY). On Windows a non-elevated process cannot host an elevated console by itself, but Windows 11 24H2+'s built-in `sudo --inline` can provide it (OS-supplied broker; untested here); otherwise a separate window is used. Burp loading, Windows and macOS remain **unverified**.

## Verified facts (sources, 2026-12)
Montoya API 2026.7 is the latest on Maven Central; Burp extensions must be Java 21 or lower; JediTerm is Apache-2.0 OR LGPL-3.0; pty4j is EPL-1.0.

## Feature feasibility
| Feature | Windows | Linux | macOS |
|---|---|---|---|
| PTY terminal, interactive apps | expected (ConPTY) – untested | **tested** | expected – untested |
| Shell detection | implemented – untested | **tested** | implemented – untested |
| Multi-tab isolation | **tested** (platform-independent logic) | **tested** | untested |
| Embedded elevation | via Windows `sudo --inline` (24H2+) – untested; else not possible | **works per user report** | **works per user report** |
| External elevated window | implemented – untested | n/a | n/a |

## Technology decision
Rejected: ProcessBuilder (no PTY), JLine (not an emulator), Lanterna (TUI toolkit), custom parser (risk), xterm.js/JCEF (no guaranteed browser engine). Selected: **pty4j + JediTerm**. Note that JediTerm no longer ships a pty glue module, so `GuardedPtyConnector` (extends `ProcessTtyConnector`) is our own.

## Build environment findings
Maven Central, Gradle plugin portal, JitPack and JetBrains repositories were unreachable from the build sandbox; GitHub, npm, PyPI and Ubuntu apt were reachable. Outcome: pty4j and JediTerm were compiled from GitHub source with a Kotlin compiler obtained from npm; JNA jars came from the JNA repository; SLF4J from apt. This is why the JAR's provenance caveats exist (THIRD_PARTY_NOTICES.md).

## Risks that remain
Burp classloader/JNA interaction; Burp L&F interaction; unrebuilt native binaries; no CVE scan; no sandbox between extensions in Burp's JVM.
