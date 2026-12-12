# Third-party components bundled in IntegratedTerminal.jar

The delivered JAR was assembled from the files in `libs/` (checksums in `libs/SHA256SUMS.txt`). **None of these were downloaded from Maven Central** (unreachable from the build environment). Treat this as a supply-chain caveat and re-verify before distribution.

| Component | Version / origin | Licence | How obtained |
|---|---|---|---|
| pty4j | 0.14.0 (`VERSION` file), GitHub JetBrains/pty4j `master`, commit `77314d8459911ac52dcce5388235f02a4546afe2` | Eclipse Public License 1.0 | Compiled from source tarball (sha256 `7f24befd…d35`) with kotlinc + javac. **Native libraries inside (libpty.so/.dylib, conpty.dll, winpty, OpenConsole.exe, ...) are the prebuilt binaries committed in that repository; they were NOT rebuilt or verified.** |
| JediTerm core + ui | 3.76 (`VERSION` file), GitHub JetBrains/jediterm `master`, commit `1b354a63f9845aee3474b0749af0a62e406f0076` | Apache-2.0 OR LGPL-3.0 (we rely on Apache-2.0) | Compiled from source tarball (sha256 `29eba4b4…549`) |
| JNA + jna-platform | 5.19.1, `dist/` of GitHub java-native-access/jna `master` | Apache-2.0 OR LGPL-2.1 | Prebuilt jars copied from the repository (bundle native stubs for Windows/macOS/Linux) |
| Kotlin stdlib | 2.5.0 | Apache-2.0 | From the `kotlin-compiler` npm package used to compile pty4j/JediTerm |
| SLF4J API | 1.7.32 | MIT | Ubuntu package `libslf4j-java` |
| Montoya API | 2026.7, GitHub PortSwigger/burp-extensions-montoya-api, commit `daccdcaafb47025eb9c6c6d61f7700e95059a719` | see upstream | Compiled from source for **compile-time only**; NOT bundled (Burp supplies it) |

Recommended hardening before wide distribution: rebuild with Maven from released artifacts, compare `jna-*.jar` and the pty4j native binaries against the Maven Central releases, and run an OWASP dependency-check.
