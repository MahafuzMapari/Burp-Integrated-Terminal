# MEMORY.md – context for future AI sessions

## Objective
Secure multi-tab PTY terminal inside Burp Suite ("Integrated Terminal"), Java 21, Montoya API 2026.7, pty4j + JediTerm, Swing.

## Status (end of first implementation pass)
* **Implemented and compiled:** all modules (see ARCHITECTURE.md). `bash build.sh` → `IntegratedTerminal.jar` (~8.3 MB, shaded).
* **Auto-tested (Linux, Xvfb):** 65 pass / 0 fail / 1 info (`bash run-tests.sh`; reference `docs/test-output-linux.txt`).
* **NEVER verified:** loading in real Burp; Windows; macOS; real `sudo` elevation (sandbox was root without sudo); UAC; Burp look-and-feel; copy shortcut, search bar, export, settings dialog, session options, rename/context menu (not exercised); screen-reader accessibility; CVE scan.

## Field report
Real Burp on macOS (Apple Silicon, Burp's JVM is Java 25 Corretto): extension loads, UI fine. Build 1 failed to start shells with `UnsatisfiedLinkError: Unable to locate JNA native support library`. Root cause: Burp's JVM sets `jna.boot.library.path` (its own native dir) and `jna.noclasspath=true`; our JNA copy cannot load Burp's file in a second class loader and is forbidden to unpack its own. Fix: `utils/JnaBootstrap` (override props during one-time init, then restore) called from `ProcessManager.start` and the Windows branch of `PrivilegeManager`. Reproduced and verified by `BurpJnaScenarioTest` on Linux. **Next:** user retries on macOS; possible follow-ups are macOS code-signing/library-validation rejecting the unpacked JNA/pty4j libraries, and Java 25 native-access warnings. Diagnostics (tab banner, Errors tab, Copy details) show the root cause plus JNA origin and property values.

## Field report 2
User: macOS and Linux work in real Burp. Reported (1) elevation dialog not proportionate to the screen -> fixed with `utils/Dialogs` (font/window-relative sizing, used by every dialog with long text); (2) Windows elevation opened an external window -> added embedded route via Microsoft `sudo --inline` when Windows 11 24H2+ has Inline mode enabled (`PrivilegeManager.planWindows`, registry `HKLM\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Sudo\\Enabled`==3 and policy cap), else external window with instructions. **Windows is untested.** A custom elevated helper/IPC broker was deliberately NOT built (untestable privileged code, user-writable JAR launch, listener/IPC surface).

## Performance + security pass (latest)
Done: hidden terminals' repaint timers paused (reflection on JediTerm `myRepaintTimer`, fails safe), 30 fps cap, adaptive status polling, Linux `/proc` children fast path, shared scrollback budget (`ScrollbackBudget`, 300,000 lines), font prefetch, elevation trust rules (`SecurityPolicy.validateForElevation*`), `SafeFiles` export, focus restore after paste dialog, 83 tests (`run-tests.sh` uses openbox). Docs: PERFORMANCE.md, SECURITY.md §11. Still open: dependency CVE scan, Windows/macOS measurements, real-Burp measurements.

## Review round (latest)
Done: native settings panel (`SettingsForm`/`TerminalSettingsPanel`, fallback dialog), `awaitExit` can't fail (+ poller guarded), `Unloader` steps, paste check without stack inspection (Paste enabled-state overridden in `SafePanel.getActions`), and **`OutputGuard`** (JediTerm has unbounded OSC/DCS buffers: memory DoS + blind display). 101 checks. See REVIEW_RESPONSE.md. Open: verify in real Burp (settings panel placement, everything else in TESTING.md §4), dependency CVE scan.

## Review round 2 (latest)
Done: no-shell error UI (`ShellDetector.describeRequirement/lastRejections`, `TerminalPanel.updateShellDependentUi`), export off the EDT (`ExportTask`, `TerminalSession.exportTextSupplier`), volatile `pollTick`, throttled ERROR logging for poll failures, kill-wait back-off, and **PTY-close-first kill + zombie-aware liveness** (interactive shells ignore SIGTERM). 110 checks; run in sections because the full run exceeds 5 minutes on one core (`run-tests.sh pre | A B C P | D | E`). macOS/Windows kill timing unmeasured.

## Key decisions
SecurityPolicy (not SecurityManager); IntegratedTerminalExtension (not BurpExtension); no command-input API besides keystrokes/paste/Interrupt; argv-only launches; default tab waits for Start; Windows elevation = `sudo --inline` embedded when enabled, else external UAC window; Linux/macOS elevation = `sudo -- <shell>` in the PTY, never `-S`, no passwords handled; env default INHERIT_FILTERED; JediTerm default shortcuts rebound off plain Ctrl keys; no hyperlinks, no title handling, no OSC 52 (JediTerm has none); paste confirmation is in the handler's `getContents`; the Paste action's enabled-state is overridden so the handler only sees real pastes.

## Build facts
Maven Central unreachable in the original sandbox. `libs/` holds everything: pty4j/JediTerm compiled from GitHub commits 77314d8 / 1b354a6 with kotlinc (npm `kotlin-compiler`), JNA 5.19.1 from the JNA repo, Kotlin stdlib 2.5.0, SLF4J 1.7.32, Montoya compile-only jar compiled from commit daccdca. pty4j natives live under `resources/com/pty4j/native/` inside the pty4j jar. `pom.xml` is unverified.

## Known bugs / limitations
Detached (setsid) processes survive Kill (test B4). Windows embedded elevation only with Windows 11 24H2+ Inline sudo (untested); else external window. Live cwd only on Linux (/proc). Scrollback/env mode apply to new sessions. Burp-side behaviour unknown.

## Next steps (priority order)
1. User loads the JAR in Burp and runs TESTING.md §4; fix classloader/JNA issues if any.
2. Test Windows (ConPTY, UAC hand-off) and macOS.
3. Test real sudo elevation and root-child cleanup.
4. Rebuild from verified Maven Central artifacts; verify JNA and pty4j native binaries; run OWASP dependency-check; pin versions.
5. Exercise untested UI paths; add tests for settings/search/export.
6. Choose a licence; add a disclosure contact in SECURITY.md.

## Rules for future changes
Never add an API that writes to a PTY except via the widget/paste/Interrupt. Keep launches argv-only. Never log terminal content or environment. Re-audit JediTerm escape handling (SECURITY.md §5) on any upgrade and re-run `run-tests.sh`. Update this file and TESTING.md with every significant change; never mark a feature "tested" without running it.
