# SECURITY.md – Integrated Terminal

This extension gives the person at the keyboard a real shell on the machine running Burp Suite. That is its purpose and also its risk. Nothing here is a certification; it is a description of the design, the evidence gathered, and what remains unverified. No formal security assessment has been performed.

## 1. Security architecture in one page
* **Input path:** bytes reach a PTY only from (a) keystrokes in the focused terminal widget, (b) a user paste that passed `SecurityPolicy.sanitizePaste` (and a confirmation dialog when multi-line/large), (c) the explicit *Interrupt* button (one `0x03` byte). No class exposes a "run this command" API, and nothing reads Burp traffic, the network or other extensions.
* **Launch path:** `ProcessManager.start` takes an argument array. The executable comes from `ShellDetector` (absolute, normalised, regular file, executable, not group/other-writable, parent not other-writable) or a custom shell the user explicitly confirmed. There is no `sh -c "<string>"` anywhere. Shell interpretation happens only inside the user's own interactive shell, which is the intended boundary.
* **Load path:** `initialize()` registers a tab and an unloading handler. It starts no process, opens no socket and reads no project data (tests C3, C5).
* **Lifecycle:** every session owns one PTY; closing/unloading kills the shell *and its descendants*, escalating from SIGTERM-style to forced kill; unload waits (≤6 s) for queued kills.

## 2. Assets and trust boundaries
Assets: host integrity; secrets that pass through terminals (passwords, tokens, keys); Burp project data; the user's privilege level; the clipboard.
Boundaries: (1) user ⇄ UI (trusted). (2) emulator ⇄ PTY child (**child output is untrusted**). (3) extension ⇄ rest of Burp's JVM (**no isolation**). (4) extension ⇄ OS authorisation (sudo/UAC; never bypassed). (5) build/supply chain (see §9).

## 3. Threat model and status
| ID | Threat | Control | Evidence | Residual risk |
|---|---|---|---|---|
| T1 | Command runs without user action | No launch in `initialize()`; default tab needs "Start session"; no input API | C3, C4, D0, D15 | None known |
| T2 | Shell/argument injection at launch | argv arrays; validated executable | B8, A1–A5 | A user-chosen custom shell is trusted |
| T3 | Paste-jacking / bracketed-paste break-out | ESC and control chars stripped; multi-line/large paste needs confirmation with preview; 1 M char cap | A11, P1–P5 | User can approve a malicious paste |
| T4 | Clipboard write from output (OSC 52) | JediTerm has no OSC 52 handler (source-audited); middle-click paste and copy-on-select disabled | D3 | Depends on pinned JediTerm; re-audit on upgrade |
| T5 | Tab/title spoofing, fake "ELEVATED" text | Titles ignored (no listener); tab names only from the user; badges drawn outside the emulator | D4 | Text *inside* the terminal can still look like anything |
| T6 | Hyperlink spoofing | No hyperlink filter installed, so OSC 8 / URLs are inert | source audit | Users cannot click links (by design) |
| T7 | Reply-sequence injection (terminal answers written back to the shell) | Source audit: replies are fixed strings or palette colours; no title/text echo | D5 | Re-audit on upgrade |
| T8 | Output flooding / memory exhaustion | Scrollback cap (1 000–200 000 lines), refresh-rate limit, session cap 16 | D7 (60 MB in ~7 s, bounded), D19 | Very heavy output slows the UI |
| T9 | Credential/output leakage | In-memory only; nothing persisted by default; no content in logs; export is explicit with warning and 0600 permissions (POSIX) | C7, D10 | JVM memory is not zeroised; screen contents are readable by any code in Burp's JVM |
| T10 | Environment exposure | Default `INHERIT_FILTERED` drops JAVA_TOOL_OPTIONS, _JAVA_OPTIONS, JDK_JAVA_OPTIONS, CLASSPATH, LD_*, DYLD_*, BURP_*; optional `ALLOWLIST_ONLY`; env never logged | A8–A10, B9 | Filtered mode still passes your other variables (proxy settings, tokens) to every shell |
| T11 | Unintended privilege inheritance | Sessions are normal unless explicitly elevated; if Burp itself is elevated a red banner and ELEVATED badge show on every tab | design; D13 (root sandbox) | If Burp runs as admin/root, *all* tabs are elevated |
| T12 | Cross-session interference | One PTY/emulator/state object per session; process tracking keyed by session id | B1, B3, D17 | None known |
| T13 | Orphaned processes | Tree kill on close/restart/unload; JVM shutdown hook | B2, D12, D14, D20, D22 | **Processes that detach (`setsid`/double-fork) before the kill survive (B4). Root-owned children of an elevated session may not be killable by a non-root Burp (untested).** |
| T14 | Native library extraction tampering | pty4j extracts to a fresh owner-only temp dir with owner-only file modes (observed `drwx------`); JNA uses its own extraction | observation on Linux | Stale temp dirs after a JVM crash; JNA extraction path/permissions **not audited**; natives not rebuilt (see §9) |
| T15 | Dependency vulnerabilities | Versions pinned by checksum in `libs/SHA256SUMS.txt` | — | **No CVE scan was possible** |
| T18 | JNA bootstrap changes JVM-wide system properties | `JnaBootstrap` temporarily sets/clears `jna.boot.library.path`, `jna.boot.library.name`, `jna.noclasspath`, `jna.nounpack`, `jna.nosys` during the one-time JNA initialisation, then restores the exact previous values (test J2) | J1, J2 | Another extension initialising JNA in that instant could see the temporary values. JNA then unpacks its library to the Java temp directory (unique file name); extraction hardening on macOS/Windows not audited |
| T19 | Windows Inline sudo can be driven by same-user processes (Microsoft's documented risk) | Opt-in only (the machine owner must enable Inline mode); warning shown in the confirmation dialog; Cancel is the default; fallback to a separate window when not Inline | planning tests A21–A24 | **Untested on Windows.** Any code in Burp's JVM or running as you could inject input into an elevated tab in this mode |
| T16 | Another extension in the same JVM abusing our classes | Classes are not exported by any API, but Java has no per-extension sandbox | — | A malicious extension can call our code by reflection and can read terminal buffers. Only install extensions you trust |
| T17 | Exceptions leaking data | Logs contain class name and a truncated message only; no stack traces, input, output or env | code review | Exception messages from the OS can contain file paths |

## 4. Privilege elevation design
* **Linux/macOS:** `sudo -- <shell>` is started *inside the session's PTY*. sudo prompts for the password on the terminal; the extension never reads, stores, forwards or logs it, and never uses `sudo -S`. Elevation is subject to your sudoers policy. sudo is located only in `/usr/bin`, `/bin`, `/usr/local/bin`, `/usr/sbin` (never via PATH).
* **Windows, preferred: Microsoft's built-in `sudo` in Inline mode (Windows 11 24H2+).** If `sudo.exe` exists in System32 *and* both the machine setting (`HKLM\SOFTWARE\Microsoft\Windows\CurrentVersion\Sudo\Enabled` = 3) and any policy cap (`HKLM\SOFTWARE\Policies\Microsoft\Windows\Sudo\Enabled`) allow Inline, the tab runs `sudo.exe --inline <shell>`. Microsoft's elevated helper attaches to the tab's pseudo-console after the normal UAC prompt. No privileged code of our own exists; Burp never changes the sudo setting. **Microsoft's own warning applies:** in Inline mode, other processes running as the same user may be able to drive the elevated process through the connection between the two sudo.exe instances. The confirmation dialog repeats this warning (threat T19).
* **Windows fallback:** if sudo is missing, off, or not Inline, or on Windows 10, a separate window is opened with PowerShell `Start-Process -Verb RunAs`. The path and arguments are quoted by doubling single quotes (test A16) and come only from detected shells. That window is not embedded, tracked or closable from Burp, and the dialog explains how to enable Inline sudo.
* *Rejected on purpose:* an elevated helper process of our own with a pipe/socket back to Burp. It would be privileged, security-critical code that cannot be tested here, started from a user-writable JAR (a classic UAC-bypass pattern), and it conflicts with the "no listener, no remote shell" requirement.
* Every elevation requires a confirmation dialog whose default button is *Cancel*. Elevated tabs carry a persistent red badge; the badge reads `ELEVATED?` until a root-owned descendant of the session process is observed (`ProcessHandle`), then `ELEVATED`. Verification is best-effort; `id -u` is authoritative.
* **Not tested by me:** the real sudo path (sandbox runs as root, no sudo), Windows sudo Inline and UAC. The user reports macOS and Linux working (no detail on elevation). See TESTING.md §4.

## 5. Terminal rendering security (JediTerm, pinned snapshot 3.76 @ 1b354a6)
Source-audited behaviours: no OSC 52; OSC 8 only acts when a hyperlink filter is installed (none is); OSC 1341 custom commands only when a listener is registered (none is); titles are delivered to listeners only (none registered); DA/DA2/DSR/OSC 10/11 replies are fixed strings or palette colours; window-title report is not implemented. Behavioural tests: D3–D8. These properties belong to the pinned version and **must be re-audited when JediTerm is upgraded.**

## 6. Sensitive information handling
No terminal content, input or environment is logged, persisted or sent anywhere. Persisted preferences (via Burp's preference store) are: theme, font, colours, cursor, scrollback, default shell id, default directory, environment mode, custom shell path, shortcuts, debug flag. Export writes only when the user confirms the warning and picks a file; permissions are set to 0600 where POSIX is available (not verified on Windows, where ACLs apply).

## 7. Known limitations / vulnerabilities
1. Detached daemons survive session kill (B4).
2. Embedded elevated sessions on Windows depend on Microsoft's Inline sudo (Windows 11 24H2+, enabled by the machine owner); otherwise a separate window is used. Windows behaviour is untested.
3. Any code in Burp's JVM can reach terminal buffers and call our classes (T16).
4. The paste-probe distinction in `ConfirmingCopyPasteHandler` relies on a JediTerm method name (`getClipboardString`). If it changes, the safe failure mode is *more* confirmation prompts, not fewer.
5. Elevated-session cleanup and sudo behaviour untested.
6. Burp's own handling of unusual JARs (class conflicts with its bundled Kotlin/SLF4J/JNA) untested.

## 8. Recommendations for users
Do not run Burp as root/Administrator just for this extension. Use `ALLOWLIST_ONLY` environment mode if shells do not need your proxy/token variables. Treat exported output as secret. Install only trusted Burp extensions. Rebuild from verified dependencies for anything beyond personal use (§9).

## 9. Supply chain
The delivered JAR bundles pty4j (EPL-1.0), JediTerm (Apache-2.0), JNA, Kotlin stdlib and SLF4J built or copied from GitHub snapshots, **not** from Maven Central releases (see THIRD_PARTY_NOTICES.md, with commits and checksums). pty4j's native binaries and JNA's jars are prebuilt upstream artifacts that were not independently rebuilt or verified.

## 10. Responsible disclosure
[Maintainer: add a contact address and policy here before publishing. None has been defined.]
