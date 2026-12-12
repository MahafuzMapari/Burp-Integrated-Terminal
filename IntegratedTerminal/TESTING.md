# TESTING.md

Status legend used throughout this project: **Implemented** (code exists) · **Compiled** (builds) · **Auto-tested** (passed in `run-tests.sh`) · **Manually verified** (a human looked at it) · **Not tested** · **Known limitation**.

## 1. Environment actually used

| Item | Value |
|---|---|
| OS | Ubuntu 24.04 (Linux x86-64) container, user **root**, no `sudo` installed |
| Java | OpenJDK 21.0.13 (full JDK, headful AWT) |
| Display | Xvfb 1600x1000x24, no window manager; real keystrokes injected with `java.awt.Robot` |
| Burp Suite | **NOT AVAILABLE. The extension has never been loaded into a real Burp Suite.** |
| Windows / macOS | **NOT AVAILABLE. Nothing was run on either.** |
| Build | `build.sh` (javac + jar) from `libs/`; Maven/Gradle not usable (Maven Central unreachable) |

Reproduce: `bash build.sh && bash run-tests.sh` (Linux, JDK 21, xvfb). A reference run is stored in `docs/test-output-linux.txt`.

## 2. Automated results (Linux, headful JDK under Xvfb)

**SUMMARY: 72 passed, 0 failed, 1 informational** (`SelfTest`), plus **2 passed** in `BurpJnaScenarioTest` (J1, J2) = 74 checks

Sections: **A** pure logic and policy · **B** real PTY processes · **C** extension-load simulation with a stubbed Montoya API (a Java dynamic proxy, *not* Burp) · **D** live GUI sessions with real key events · **P** paste protection with real clipboard and dialogs.

| ID | Test | Result | Detail |
|---|---|---|---|
| A1 | Relative executable path rejected | PASS |  |
| A2 | Non-normalised executable path (/bin/../bin/bash) rejected | PASS |  |
| A3 | /bin/bash accepted | PASS |  |
| A4 | World-writable executable rejected | PASS | Executable is writable by group or others. |
| A5 | Directory rejected as executable | PASS |  |
| A5b | Missing file rejected as executable | PASS |  |
| A6 | Malformed environment lines are rejected (name syntax, missing '=', NUL) | PASS | [Line 1: invalid variable name., Line 2: invalid variable name., Line 3: expected NAME=VALUE., Line 4: invalid variable name., Line 5: invalid value.] |
| A7 | Valid environment lines parsed, comments ignored | PASS | {FOO=bar baz, HTTP_PROXY=http://127.0.0.1:8080} |
| A8 | Inherit-filtered environment drops JVM/preload/BURP_ variables, keeps others, sets TERM | PASS | [PATH, COLORTERM, FOO, TERM] |
| A9 | Allowlist-only environment drops unknown variables but keeps PATH | PASS | [PATH, COLORTERM, TERM] |
| A10 | Per-session variables validated (invalid names ignored) | PASS |  |
| A11 | Paste sanitiser removes ESC so text cannot terminate bracketed paste | PASS | ls[201~; rm -rf /\n |
| A12 | Single short line needs no paste confirmation | PASS |  |
| A13 | Tab names sanitised (control chars removed, length capped, fallback used) | PASS |  |
| A14 | Scrollback clamped to [1000, 200000] | PASS |  |
| A15 | Settings sanitised (font size clamp, bad colour cleared, scrollback clamp) | PASS |  |
| A16 | PowerShell quoting doubles single quotes (no break-out) | PASS | 'a''; Start-Process calc; ''' |
| A17 | Shell detection returns only absolute, validated shells | PASS | [Bash, System default (sh)] |
| A18 | Invalid custom shell is not offered | PASS |  |
| A20 | Failure diagnostics expose the root cause behind a wrapper exception (single line, no control chars) | PASS | java.lang.RuntimeException: Cannot load implementation of interface X  <-  java.lang.UnsatisfiedLinkError: Unable to load library 'System' second line |
| A21 | Windows: sudo Inline mode enabled -> embedded plan `sudo --inline <shell> <args>` | PASS | [C:\Windows\System32\sudo.exe, --inline, /opt/pwsh, -NoLogo] |
| A22 | Windows: sudo in new-window mode -> external UAC window plus instructions to enable Inline | PASS | [ps, -NoProfile, -NonInteractive, -WindowStyle, Hidden, -Command, Start-Process -FilePath '/opt/pwsh' -ArgumentList '-NoLogo' -Verb RunAs] |
| A23 | Windows: policy cap below Inline, sudo missing or sudo disabled -> never embedded | PASS |  |
| A24 | Windows: with neither sudo nor PowerShell available elevation is reported unavailable | PASS |  |
| A19 | Theme palettes differ for dark and light; AUTO follows Burp | PASS |  |
| B1 | Two concurrent sessions run independently (no cross-talk) | PASS |  |
| B2 | Terminating a session kills the shell and ALL descendants | PASS | descendants=4 survivors=0 |
| B3 | Terminating one session leaves another untouched and responsive | PASS |  |
| B4 | Double-forked setsid daemon after session kill | INFO | SURVIVED (known limitation: a process that detaches from the tree before termination cannot be found) |
| B5 | Terminating an unknown/finished session is safe | PASS |  |
| B6 | Invalid working directory rejected before launch | PASS |  |
| B7 | Empty command rejected | PASS |  |
| B8 | Shell metacharacters in an argument are NOT interpreted (argv launch) | PASS | a; touch /tmp/it_injected && echo "$(id)" `id` \| cat |
| B9 | Child shell does not see JAVA_TOOL_OPTIONS / LD_PRELOAD and gets TERM=xterm-256color | PASS |  |
| B10 | ProcessManager.shutdown() leaves no live PTY processes | PASS |  |
| C1 | initialize() registers the 'Integrated Terminal' suite tab and extension name | PASS | Integrated Terminal |
| C2 | An unloading handler is registered | PASS |  |
| C3 | NO process is launched during initialisation (JVM child count unchanged) | PASS | children=0 |
| C4 | Default tab is present but waits for an explicit 'Start session' | PASS |  |
| C5 | No listening network socket is created by the extension | PASS | [] |
| C6 | Unloading releases all extension threads | PASS | [] |
| C7 | Initialisation logged no secrets and no errors | PASS | [[IntegratedTerminal] Loaded. No shell is started until you press Start session or New terminal.] |
| D0 | Session created but not running until started | PASS | NEW |
| D1 | Session starts a real PTY shell | PASS | RUNNING pid=827 |
| D2 | Real keystrokes reach the shell; output is rendered by the emulator | PASS |  |
| D3 | OSC 52 clipboard-write sequence from output does NOT change the clipboard | PASS | SENTINEL |
| D4 | OSC title sequences do not rename the tab or the window | PASS | test-tab / EXPECTED_FRAME_TITLE |
| D5 | Terminal replies to query sequences contain no attacker-controlled text (title is never echoed back) | PASS | replies=033 [ ? 6 c 033 [ > 0 ; 1 0 ; 0 c 033 [ 0 n 033 [ 8 ; 1 R 033 ] 1 0 ; r g b : d 4 d 4 / d 4 d 4 / d 4 d 4 \a |
| D6 | Screen-clearing / cursor-movement / conceal sequences are handled without error | PASS |  |
| D7 | 60 MB output flood: UI/session stay responsive and scrollback stays bounded (limit 1000) | PASS | time=8206ms lines=1035 heapDelta=-6MB |
| D8 | 300 KB of random binary output does not break the emulator | PASS |  |
| D9 | Busy indicator tracks a foreground command; Interrupt (Ctrl+C) stops it | PASS | busy=true |
| D23 | Plain Ctrl+L and Ctrl+F are delivered to the running program (^L ^F), not captured by the terminal UI | PASS |  |
| D10 | Exported text contains the session output and no control characters | PASS | len=4305 |
| D11 | Live theme + font change applies without error and the session keeps working | PASS |  |
| D12 | Restart replaces the shell with a new process and kills the old one | PASS | old=827 new=857 |
| D13 | Non-elevated session reports NORMAL privilege (sandbox user is root, so 'verified' is expected here) | PASS | ELEVATED_VERIFIED |
| D14 | Closing a session terminates its process | PASS |  |
| D15 | Panel shows default tab without starting any process | PASS | sessions=1 |
| D16 | Start session button launches the shell | PASS |  |
| D17 | 'New terminal' toolbar button opens and starts a second independent tab | PASS | sessions=2 |
| D18 | Keyboard shortcut Ctrl+Shift+T opens a new tab | PASS | sessions=3 |
| D19 | Session count is capped at 16 | PASS | sessions=16 |
| D20 | Unloading (manager shutdown) terminates every session process | PASS | pids=[864, 870, 875] |
| D21 | Unloading releases worker threads | PASS | [] |
| D22 | Kill requested while the shell is still STARTING does not leave a running shell | PASS | state=TERMINATED live=0 |
| D24 | Dialog text width follows the font size (36-62 character widths) and stays inside the window; text is fully shown | PASS | widths=[532, 532, 792] heights=[82, 153, 231] |
| D25 | In a small window the dialog never exceeds 90% of the window width | PASS | wide=532 small=396 |
| P1 | Single-line paste has ESC/control characters stripped (bracketed-paste break-out) | PASS | ls -la[201~; id |
| P2 | Multi-line paste shows a confirmation; Cancel pastes nothing | PASS | returned null |
| P3 | Multi-line paste is delivered only after Paste is chosen | PASS | echo one echo two |
| P4 | Oversized clipboard (>1,000,000 chars) is refused | PASS | returned null=true |
| P5 | Bidi override and BEL characters are removed from pasted text | PASS | abc |

### Notes on specific results
* **B4 (INFO):** a process that double-forks and calls `setsid` *before* the session is killed survives session termination. It is no longer a descendant of the shell and has no controlling terminal, so it cannot be found or hung up. Known limitation (see SECURITY.md, T13).
* **D13:** the sandbox user is root, so a *normal* session correctly reports ELEVATED_VERIFIED. This test therefore proves only that the field is populated, not that unprivileged sessions report NORMAL.
* **D5:** reply sequences observed from the emulator for DA/DSR/cursor-position/colour queries were fixed protocol strings. A window-title report query (CSI 21 t) produced no reply, so an attacker-set title cannot be echoed into the shell.

## 2b. Field report (real Burp Suite on macOS, Apple Silicon, reported by the user)
* **Confirmed working:** the JAR loads in Burp; the tab, toolbar, tab bar, status bar and Burp-themed UI render correctly; the default tab waits for "Start session".
* **Environment reported:** macOS (aarch64), **Java 25.0.5.1 (Amazon Corretto)** inside Burp, `jna.boot.library.path=/Applications/Burp Suite.app/Contents/Resources/app/./native`.
* **Failure (build 1):** *Start session* failed with `UnsatisfiedLinkError: Unable to locate JNA native support library` (`Native.loadNativeDispatchLibrary`, line 1085), wrapped by pty4j as "Cannot load implementation of interface …PtyHelpers$OSFacade".
* **Root cause (established from JNA's source and reproduced on Linux):** Burp's JVM points JNA at Burp's own native folder and, as the error path proves, runs with `jna.noclasspath=true`. The extension's JNA copy tried that folder first; the JVM refuses to load the same native file in a second class loader (Burp's own JNA already has it), JNA swallowed that failure, and `noclasspath` then forbade falling back to the library bundled in our JAR.
* **Fix (build 3):** `JnaBootstrap` overrides those properties only for the one-time JNA initialisation so JNA unpacks its bundled library to a unique temp file, then restores Burp's values. Automated scenario test `BurpJnaScenarioTest` (J1/J2) fails on build 1 and passes now.
* **STILL UNVERIFIED on the real machine:** whether macOS accepts the unpacked `libjnidispatch.jnilib` and pty4j's `libpty.dylib` (code-signing/library-validation could block them), and everything after (zsh startup, resize, vim, ssh). The simulation proves the class-loader logic only.

## 2c. Second field report (user, after the JNA fix)
* **Confirmed by the user on real Burp: macOS and Linux both work.** (First real-world verification; details of what was exercised were not itemised, so the §4 checklist still applies for untouched features.)
* **Issue 1: elevation pop-up not proportionate to the screen.** Cause: HTML with a hard-coded `width:380px`, which ignores font scale/HiDPI. Fixed with `utils/Dialogs` (width = 38 % of the Burp window, kept between 36 and 62 character widths and never over 90 % of the window); applied to the elevation, confirm, export, paste-preview, settings and session-options dialogs. Tests D24, D25; screenshots in `docs/screenshots/elevation-dialog-*.png`. Not re-verified in real Burp.
* **Issue 2: on Windows the elevated cmd/PowerShell opened as a separate window, not in the tab.** That was the documented design limit (a non-elevated process cannot host an elevated console). Added an embedded route through Windows 11 24H2+ built-in `sudo --inline` (details in SECURITY.md §4). Pure planning logic is tested (A21–A24); **the real Windows behaviour is untested.**

## 3. Defects found during testing (all fixed before this report)
1. **Rendering bug (found by screenshot review):** text cells were drawn black-on-white in the dark theme because JediTerm's deprecated `getDefaultStyle()` was not following the theme. Fixed; re-checked visually in both themes (`docs/screenshots/`). *No automated test covers colours.*
2. **Unload race (found by code review):** `ProcessManager.shutdown()` could interrupt kills already queued by `session.close()`. Fixed (waits for pending kills, max 6 s). Covered indirectly by D20.
3. **Start/kill race (found by code review):** pressing Kill while a shell was still starting left the shell running. Fixed; regression test D22.
4. **Key capture (found while checking JediTerm defaults):** on Linux/Windows JediTerm binds plain Ctrl+L, Ctrl+F and Ctrl+Up/Down, so the shell, vim and readline never received them. Rebound to Ctrl+Shift variants (Cmd on macOS); regression test D23 (not verified to fail on the old build).
5. **Hidden failure cause (found by the macOS field report):** start failures showed only pty4j's wrapper message and `Error`s (e.g. `UnsatisfiedLinkError`) were not caught, which would leave a tab stuck on "starting". Fixed: root cause shown, full chain + platform facts logged to Burp's Errors tab, Copy details button; test A20.
6. **JNA vs Burp's JVM settings (found by the macOS field report, root-caused from JNA source):** see §2b; tests J1, J2.
7. Two *test* bugs (D10 expected output that had legitimately scrolled out of a 1000-line scrollback; P-section used `null` as its "not finished" marker). Tests corrected; the product was not at fault.

## 4. NOT verified (you must test these)
| Area | Why not tested | What to check |
|---|---|---|
| Loading the JAR in Burp Suite | **Confirmed by the user on macOS** (loads, UI works) | Windows/Linux Burp still to confirm |
| JNA / pty4j native loading inside Burp's extension classloader | Needs Burp | Start a session; watch the Extensions > Errors output for `UnsatisfiedLinkError` / `NoClassDefFoundError` / class-conflict messages |
| Interaction with Burp's look-and-feel and `applyThemeToComponent` | Needs Burp | Toggle Burp light/dark and Settings > Theme; check colours/contrast |
| Windows: cmd, Windows PowerShell, PowerShell 7, ConPTY rendering, resize, vim/ssh | No Windows | Open each shell; run `dir`, `vim`, `ssh`; resize window |
| Windows embedded elevation via `sudo --inline` | No Windows | Windows 11 24H2+: enable sudo in **Inline** mode (Settings > System > For developers), choose "Run as Administrator / Root": dialog mentions Inline mode and Microsoft's warning, UAC prompt appears, the elevated shell appears **in the tab**; `whoami /groups` shows *High Mandatory Level*; interactive programs work; closing the tab ends the elevated shell (check Task Manager); cancelling UAC ends the session cleanly. Paths with spaces (PowerShell 7) must work |
| Windows external-window fallback | No Windows | With sudo off / Windows 10: confirm -> UAC -> separate elevated window; cancelling UAC shows "not completed"; dialog explains how to enable Inline sudo |
| Dialog proportions in Burp at your DPI / font setting | Only Swing default look-and-feel tested | Open the elevation dialog, paste preview, Settings; text should wrap to roughly a third to two thirds of the Burp window |
| macOS: zsh/bash login shells, `sudo` in PTY, Touch ID | No macOS | Same checks as Linux; verify the Burp-launched shell sees your normal PATH (login shell) |
| Linux `sudo` embedded elevation | Sandbox has no sudo and runs as root | Elevated session: tab shows `ELEVATED?` then `ELEVATED` after authenticating; `id -u` prints 0; wrong password is handled by sudo itself; closing the tab ends the root shell (check `ps`) |
| Killing root-owned children from non-root Burp | No sudo | Run `sleep 999` in an elevated tab, close the tab, check `ps aux | grep sleep` |
| Multi-line paste dialog in Burp's L&F | Only tested in the default Swing L&F | Paste two lines; the preview dialog should appear |
| Copy shortcuts (Ctrl+Shift+C/V; Cmd+C/V on macOS) | JediTerm defaults; only the paste *handler* was tested | Copy/paste in a live tab |
| Terminal search bar (Search button, Ctrl+Shift+F) | Not exercised | Search for text; highlights and next/previous work |
| Export to file | Not exercised | Export; check file contents and that permissions are 600 on Linux/macOS |
| Settings dialog (all fields, shortcut editing, custom shell confirmation) | Not exercised | Change values, save, reopen |
| Session options dialog (start directory, env vars) | Not exercised | Set `FOO=bar`, restart, run `echo $FOO` |
| Tab rename / context menu / middle-click close | Not exercised | Double-click a tab name; right-click; middle-click |
| Accessibility (screen reader, keyboard-only use) | Not exercised | Tab through toolbar; verify names/tooltips |
| Dependency vulnerability scan | No access to NVD/Maven Central | Run OWASP dependency-check on the rebuilt JAR |
| Large-scale endurance (hours-long sessions, many tabs with heavy output) | Not run | Watch Burp memory over time |

## 5. Test-to-requirement map (security)
| Requirement (brief §7.2) | Evidence |
|---|---|
| Command injection / argument parsing | B8, A16, A6, A10 |
| Malicious terminal output / ANSI abuse | D3, D4, D5, D6, D8 (+ source audit, SECURITY.md §5) |
| Unauthorized elevation | **Not testable here**; design review only (SECURITY.md §4) |
| Process isolation between tabs | B1, B3, D17 |
| Child process termination | B2, D12, D14, D20, D22 |
| Extension unloading during execution | D20, D21, C6 |
| Sensitive information leakage | C7 (logs), D10 (export is explicit), design review of LoggingManager |
| Unexpected command execution | C3, C4, D0, D15 |
| Resource exhaustion | D7 (60 MB flood), D19 (session cap) |
| Malformed input | A6, D8 (random bytes) |
| Environment variable handling | A8, A9, A10, B9 |
| Invalid executable paths | A1, A2, A4, A5, A5b, A18, B6, B7 |
| Dependency vulnerability checks | **Not performed** |
