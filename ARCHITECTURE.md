# ARCHITECTURE.md (as built)

## Stack
Java 21 (`--release 21`), Montoya API 2026.7 (compile-only), Swing, pty4j 0.14.0 snapshot, JediTerm 3.76 snapshot, JNA 5.19.1, Kotlin stdlib 2.5.0, SLF4J 1.7.32. Build: `build.sh` (javac + jar, offline, shaded fat JAR). Entry: `com.integratedterminal.IntegratedTerminalExtension` (also listed in `META-INF/services/burp.api.montoya.BurpExtension`; how Burp discovers it is **unverified**).

## Differences from the Phase 2 plan
| Plan | As built | Reason |
|---|---|---|
| `BurpExtension.java` | `IntegratedTerminalExtension` | name clash with the Montoya interface |
| `SecurityManager` | `SecurityPolicy` | avoid confusion with `java.lang.SecurityManager` |
| Env allowlist default | Default `INHERIT_FILTERED` (denylist of JVM/preload/BURP_ vars); `ALLOWLIST_ONLY` optional | A strict allowlist breaks proxy/token variables that testers rely on |
| Default tab starts | Default tab waits for "Start session" | Brief forbids launches during initialisation |
| Change-directory control | Not provided; start directory per session; `cd` in the shell | A "cd" button would type into the shell programmatically |
| F2 rename | Ctrl+Shift+R | F2 is used by htop, mc, etc. |
| Command input box | None | Incompatible with a real terminal |
| JediTerm default shortcuts | Rebound to Ctrl+Shift / Cmd | Plain Ctrl+L/F/Up/Down must reach the shell (test D23) |
| Windows elevation | `sudo --inline` embedded when Windows 11 sudo is in Inline mode; otherwise external UAC window | OS-provided broker instead of custom privileged code |
| Added classes | `SessionServices`, `GuardedPtyConnector`, `ConfirmingCopyPasteHandler`, `SessionOptionsDialog`, `SettingsDialog`, `TerminalTabComponent`, `PrivilegeLevel`, `ShellKind/ShellInfo`, `TerminalSettings` | structure |

## Packages
`utils` (OsUtil, LoggingManager, Diagnostics, JnaBootstrap, Dialogs) · `config` (TerminalSettings, ConfigurationManager) · `theme` (ThemeManager) · `shell` (ShellDetector, ShellInfo, ShellKind) · `security` (SecurityPolicy) · `privilege` (PrivilegeManager, PrivilegeLevel) · `process` (ProcessManager) · `terminal` (TerminalSession, TerminalTabManager, TerminalEmulator, GuardedPtyConnector, ConfirmingCopyPasteHandler, SessionServices) · `ui` (TerminalPanel, TerminalTabComponent, SettingsForm, TerminalSettingsPanel, SettingsDialog [fallback only], SessionOptionsDialog). Also: `terminal.OutputGuard` + `GuardingTtyConnector` (bounded control strings), `utils.Unloader`, `utils.SafeFiles`, `utils.Dialogs`, `utils.JnaBootstrap`, `utils.Diagnostics`.

## Threads
EDT: all Swing and all session state changes. Per-session JediTerm emulator thread reads the PTY. `IT-scheduler-*` (2 daemon threads): session start, 1 s status polling (child processes, Linux cwd, root-descendant check), interrupt delivery. `IT-process-*` (daemon cached pool): waitFor, process-tree kills, UAC launcher. A JVM shutdown hook kills remaining trees. Unload: panel disposes key dispatcher → manager closes sessions → `ProcessManager.shutdown()` kills in parallel, waits ≤6 s for queued kills, stops pools.

## Session lifecycle
NEW → STARTING → RUNNING → EXITED | TERMINATED | FAILED → (restart → STARTING …) → CLOSED. Kill during STARTING is honoured when the process arrives (test D22).

## Data flow and boundaries
Keystroke/paste → JediTerm → `GuardedPtyConnector` → PTY. PTY output → JediTerm parser → screen buffer (untrusted data, never interpreted by our code). Our code reads the buffer only for Export. See SECURITY.md for the threat model.

## Dependency provenance
See THIRD_PARTY_NOTICES.md. pom.xml is unverified documentation only.

## Settings integration
`SettingsForm` is registered with Burp via `registerSettingsPanel` (`TerminalSettingsPanel.uiComponent()`); the toolbar Settings button calls `openSettingsWindow()`. If registration or opening fails, the same form is shown in `SettingsDialog`. Saves go through `ConfigurationManager` (Burp preferences) and notify listeners, so `TerminalPanel` re-applies theme/font/shortcuts to open sessions.

## Paste path
Keystroke/menu paste -> JediTerm Paste action. Its enabled-state is overridden to `clipboardHasText()` (no content read, no dialog). The action reads the clipboard through `ConfirmingCopyPasteHandler.getContents`, which sanitises the text and, for newlines or more than 2,000 characters, shows the confirmation. No flags, no stack inspection.
