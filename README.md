<div align="center">

# Integrated Terminal for Burp Suite

**A real terminal inside a Burp Suite tab.** Multiple shells, interactive programs, light/dark themes and optional elevated sessions, with no window switching and nothing running until you start it.

![Java 21](https://img.shields.io/badge/Java-21-orange)
![Burp Montoya API](https://img.shields.io/badge/Burp%20Montoya%20API-2026.7-blue)
![Platforms](https://img.shields.io/badge/platforms-Linux%20%7C%20macOS%20%7C%20Windows-lightgrey)
![Status](https://img.shields.io/badge/Windows-untested-yellow)

<img src="docs/screenshots/dark-theme.png" alt="Integrated Terminal, dark theme" width="820">

</div>

---

## Why

Pentesting in Burp usually means alt-tabbing to a separate terminal for `curl`, `sqlmap`, `ssh`, `nmap` or a quick script. **Integrated Terminal** puts a genuine PTY-backed terminal in its own Burp tab, so your commands live next to your requests.

It is a *real* terminal (a pseudo-terminal plus an xterm-compatible emulator), not a command box. `vim`, `ssh`, `python`, `htop`, password prompts, colours and window resizing all work.

> ⚠️ **This gives you a shell with Burp's privileges on the machine running Burp.** Use it only on systems you are authorised to operate. See [Security](#security).

## Features

- **Real terminal emulation:** interactive programs, 256-colour and true colour, mouse reporting, resizing, search, copy/paste, configurable scrollback (1,000 to 200,000 lines)
- **Multiple independent tabs:** each tab has its own shell, working directory, environment variables and process tree, with a live status dot (idle, running a command, failed, ended)
- **Shell selection:** cmd, Windows PowerShell and PowerShell 7+ (Windows); bash, zsh and the system default (Linux/macOS); optional custom shell
- **Elevated sessions:** "Run as Administrator / Root" through the operating system's own authorisation, with a red badge and a confirmation every time
- **Themes:** dark, light, or follow Burp, plus custom colours, font and cursor
- **Safe paste:** multi-line or very large pastes show a preview first, and control characters are stripped
- **Hardened output handling:** terminal output cannot rename tabs, write to your clipboard or create clickable links
- **Clean shutdown:** closing a tab or unloading the extension ends the shell *and* its child processes
- **Private by design:** nothing runs at load, no network listener, terminal content is never logged or saved

## Platform status

| Platform | Status |
|---|---|
| **Linux** | ✅ Confirmed working in real Burp (tester report), plus 110 automated checks |
| **macOS (Apple Silicon)** | ✅ Confirmed working in real Burp (tester report) |
| **Windows 10/11** | ⚠️ **Untested.** Built to work (ConPTY via pty4j) but never run on Windows |
| **Elevated sessions** | Linux/macOS via `sudo` in the tab; Windows 11 24H2+ via Inline `sudo` (untested); otherwise a separate UAC window |

Screenshots were taken with the default Java look-and-feel, not inside Burp, so Burp's own styling will differ slightly.

## Install

1. Download `IntegratedTerminal.jar` from the [Releases](../../releases) page, or [build it yourself](#build-from-source).
2. In Burp Suite: **Extensions → Installed → Add**.
3. Set **Extension type** to **Java**, choose the JAR and click **Next**.
4. Open the new **Integrated Terminal** tab and press **Start session**.

Nothing is executed until you press **Start session** or **New terminal**.

**Requirements:** Burp Suite with Montoya API support (built against Montoya 2026.7) and a user account that can run the shells you choose. Burp provides the Java runtime.

## Usage

Type straight into the terminal area. There is no separate command box, because a real terminal has to receive your keystrokes directly.

### Toolbar

| Button | What it does |
|---|---|
| **New terminal** | Opens a new tab with the shell chosen in the dropdown |
| **Shell dropdown** | Chooses the shell for new tabs (cmd, PowerShell, bash, zsh and so on) |
| **Run as Administrator / Root** | Opens an elevated session after a confirmation |
| **Clear** | Clears the screen and scrollback locally; nothing is sent to the shell |
| **Restart** | Kills the tab's shell and starts a fresh one |
| **Interrupt** | Sends Ctrl+C to the running program |
| **Kill** | Force-ends the shell and all its child processes, after a confirmation |
| **Search** | Opens the find bar for the tab's output |
| **Export…** | Saves the output to a text file after warning you it may contain secrets |
| **Settings** | Opens Burp's settings window. The Integrated Terminal panel there holds theme, font, colours, cursor, scrollback, default shell and folder, environment mode, custom shell and shortcuts (search "terminal"). Press **Apply** to save; open terminals update immediately |

### Tabs

- **+ tab** opens a new terminal. **×** or middle-click closes a tab, and asks first if something is still running.
- **Double-click** a tab name to rename it. **Right-click** for *Rename*, *Session options* (start folder and environment variables, applied on next start), *Restart* and *Close*.
- Status dot: grey is not started or ended, amber is starting, green is idle, blue is running a command, red is failed. A red **ELEVATED** badge marks elevated tabs.
- To change directory inside a running shell, use `cd`. The extension never types into your shell for you.

### Keyboard shortcuts

| Action | Keys |
|---|---|
| New / close tab | `Ctrl+Shift+T` / `Ctrl+Shift+W` |
| Next / previous tab | `Ctrl+PageDown` / `Ctrl+PageUp` |
| Rename tab | `Ctrl+Shift+R` |
| Clear | `Ctrl+Shift+K` (macOS `Cmd+K`) |
| Search | `Ctrl+Shift+F` (macOS `Cmd+F`) |
| Copy / paste | `Ctrl+Shift+C` / `Ctrl+Shift+V` (macOS `Cmd+C` / `Cmd+V`) |

Plain `Ctrl+C`, `Ctrl+L`, `Ctrl+F` and friends always go to your shell. Shortcuts are editable in the Integrated Terminal settings panel (Shortcuts tab).

### Elevated sessions

Every elevated session needs an explicit confirmation (Cancel is the default).

- **Linux / macOS:** a new tab runs `sudo -- <shell>`. Enter your password **in the terminal**; the extension never sees or stores it.
- **Windows 11 24H2+ with sudo in Inline mode:** the elevated shell opens **inside the tab** through Microsoft's built-in `sudo --inline`. Enable it under *Settings → System → For developers → Enable sudo → Inline*. Microsoft warns that in this mode other programs running as your user may be able to send input to the elevated shell. Burp never changes this setting for you.
- **Windows otherwise:** a separate elevated window opens after the UAC prompt. Windows does not let a non-elevated process host an elevated console, so it cannot be embedded or closed from Burp.
- If Burp itself runs elevated, every tab is elevated and a red banner says so. Prefer running Burp normally.

## Security

A terminal in a security tool is security-sensitive, so the design is defensive:

- Input reaches a shell only from your keystrokes, a confirmed paste, or the **Interrupt** button. There is no API to run a command from Burp traffic, other extensions or the network.
- Shells are launched from an argument array (no `sh -c "<string>"`), using validated absolute executable paths.
- Elevated sessions only start shells that ordinary users cannot modify (system locations), and export never overwrites silently or follows symlinks.
- Child shells do not inherit JVM and preload variables (`JAVA_TOOL_OPTIONS`, `LD_PRELOAD` and similar). An allowlist-only environment mode is available.
- Terminal output is treated as untrusted: no clipboard writes (OSC 52), no title changes, no hyperlinks, fixed-string terminal replies, and control strings are length-capped so hostile output cannot exhaust Burp's memory or blind a tab.
- No listener is created, no remote shell, and no terminal content is logged or persisted. Exports are explicit and written owner-only on Linux and macOS.

**Residual risks** (full detail in [SECURITY.md](SECURITY.md)): other Burp extensions share Burp's JVM and are not isolated from this one; a process that detaches itself (`setsid`) before a Kill survives it; bundled dependencies are GitHub snapshots, not Maven Central releases, and no vulnerability scan has been run.

## Performance

Measured on a small 1-vCPU Linux machine (not inside Burp, not on Windows/macOS; see [PERFORMANCE.md](PERFORMANCE.md)):

- **Not in use costs almost nothing:** 16 open idle tabs while you are on another Burp tab use about **0.3 %** of one core. Hidden terminals pause their repaint timers.
- **Heavy output** keeps the UI responsive (UI-thread delays of about 1 to 6 ms at the 99th percentile while four tabs flood output).
- **Memory is bounded:** about 0.7 MB per 1,000 scrollback lines per tab, and all tabs share a 300,000-line budget (about 210 MB worst case).
- No leaks after 40 open/close cycles; shutdown takes about 90 ms and leaves no processes behind.

## Troubleshooting

- **"No supported shell found"** (shown in the terminal area and in Burp's Extensions > Errors): the machine has no usable shell. Install bash or zsh (Linux/macOS) or make sure cmd.exe / Windows PowerShell exists (Windows), or set a custom shell in the Integrated Terminal settings, then press **Detect shells again**. The message also lists programs that exist but were refused (for example a shell that other users can modify).
- **"Could not start ..." banner:** press **Copy details** and include the text in a bug report; the same details are in Burp's Errors output.

## Known limitations

- **Windows has never been run**, including Windows 11 Inline-sudo elevation.
- Live working directory shows on Linux only; macOS and Windows show the start directory.
- Hyperlinks and terminal-set titles are intentionally ignored.
- Scrollback size and environment mode apply to new sessions.
- Dependencies are built from source snapshots (see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)).

## Build from source

Needs only a **JDK 21** (`javac` and `jar`). No network or Maven is required, because dependencies are in `libs/`.

```bash
bash build.sh          # produces IntegratedTerminal.jar
```

`build.bat` is an untested Windows translation. `pom.xml` documents a Maven build but is unverified and was not used to build the released JAR.

## Run the tests

Linux, with a full (non-headless) JDK 21 and `xvfb`:

```bash
bash run-tests.sh
```

110 automated checks cover security policy, real PTY processes and process-tree cleanup, a stubbed-API load simulation, live GUI sessions with real key events, malicious-output handling, paste protection, dialog sizing and the Burp JNA scenario. A reference run is in [`docs/test-output-linux.txt`](docs/test-output-linux.txt). What is *not* covered, and a manual checklist for Windows and Burp, is in [TESTING.md](TESTING.md).

## Project layout

```
src/main/java/com/integratedterminal/
├── IntegratedTerminalExtension.java   Burp entry point
├── ui/          TerminalPanel, tab header, settings and session dialogs
├── terminal/    TerminalSession, TerminalTabManager, TerminalEmulator, paste guard
├── process/     ProcessManager (PTY launch, process-tree cleanup)
├── shell/       ShellDetector
├── privilege/   PrivilegeManager (sudo / UAC / Windows sudo Inline planning)
├── security/    SecurityPolicy (paths, environment, paste, limits)
├── config/ theme/ utils/
src/test/java/   self-contained test suite
libs/            bundled dependencies with SHA-256 checksums
docs/            screenshots and reference test output
```

## Documentation

| Document | Contents |
|---|---|
| [ARCHITECTURE.md](ARCHITECTURE.md) | Design and decisions |
| [SECURITY.md](SECURITY.md) | Threat model, controls, security review log, residual risks |
| [REVIEW_RESPONSE.md](REVIEW_RESPONSE.md) | Response to review requests and what was found |
| [PERFORMANCE.md](PERFORMANCE.md) | CPU, memory, UI-responsiveness and leak measurements |
| [TESTING.md](TESTING.md) | Results, failures found, what is unverified |
| [DESIGN.md](DESIGN.md) | UI/UX decisions |
| [FEASIBILITY.md](FEASIBILITY.md) | Technology evaluation |
| [MEMORY.md](MEMORY.md) | Project context for future contributors |
| [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) | Dependencies, versions, licences |

## Contributing

Issues and pull requests are welcome, especially **Windows and macOS test reports**.

Please keep these rules, which exist for security reasons:

1. Never add an API that writes to a PTY other than keystrokes, confirmed paste and Interrupt.
2. Launch processes from argument arrays only.
3. Never log terminal content, input or environment.
4. Re-audit terminal escape handling when upgrading JediTerm, and run `bash run-tests.sh` before opening a pull request.
5. Do not mark a feature as tested unless you ran it.

## Acknowledgements

Built on [JediTerm](https://github.com/JetBrains/jediterm) (terminal emulator), [pty4j](https://github.com/JetBrains/pty4j) (pseudo-terminals), [JNA](https://github.com/java-native-access/jna) and the PortSwigger [Montoya API](https://github.com/PortSwigger/burp-extensions-montoya-api).

## License

**No licence has been chosen yet.** Add a `LICENSE` file before publishing; until then the default is all rights reserved. Bundled third-party licences (EPL-1.0, Apache-2.0, MIT and others) are listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
