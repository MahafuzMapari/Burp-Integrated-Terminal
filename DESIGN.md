# DESIGN.md – Integrated Terminal (as built)

## Principles
Minimal, consistent with Burp, keyboard-first, never ambiguous about privilege, safe by default. Screenshots: `docs/screenshots/dark-theme.png`, `light-theme.png` (Swing default look-and-feel under Xvfb; inside Burp the controls take Burp's look-and-feel, **unverified**).

## Layout
```
[red banner only when Burp itself is elevated]
[New terminal][Shell ▾][Run as Administrator / Root] | [Clear][Restart][Interrupt][Kill] | [Search][Export…][Settings]
[ ● name  shell-badge  ELEVATED  × ][ ● … ][ + ]
|                      terminal (JediTerm widget)                         |
 shell · directory · state (pid)                               [ELEVATED]
```
There is **no separate command box**. A real terminal must receive keystrokes directly (vim, ssh, password prompts); the terminal area is the input area. This replaces the brief's "command input area".

## Tabs
Dot: grey = not started/ended, amber = starting, green = idle, blue = running a command, red = failed. A text tooltip and accessible name repeat the state (not colour alone). Red `ELEVATED?` (requested) / `ELEVATED` (observed) badge. Close button, middle-click close, double-click rename, right-click menu. The **+** tab opens a new session with the toolbar shell.

## Start behaviour
The default tab shows *Start session*. Rationale: the brief wants a default session *and* forbids process launches during initialisation; the tab exists immediately but the shell starts on a user click. Tabs created with *New terminal* start immediately (that click is the explicit action).

## Elevation flow
Button → dialog (what will happen, warning, **Cancel is default**) → confirm → Linux/macOS: new tab with sudo prompt in terminal; Windows: UAC prompt → external window. Failure/cancel messages are plain language.

## Banners and empty states
Ended/failed sessions show a bottom bar with exit status, *Restart* and *Close tab*. No sessions: "No terminal sessions" with an *Open a terminal* button.

## Themes
Dark/Light/Auto (follows Burp). Palette: background, foreground, cursor, selection, find colours, 16 ANSI colours (light palette darkened for contrast), xterm 256-colour cube. Custom background/text hex override. Badges use fixed red outside the emulator so output cannot mimic them.

## Settings
Lives in Burp's native settings window as the *Integrated Terminal* panel (Appearance, Shell, Shortcuts tabs; **Apply** and *Restore defaults*; plain-language validation; custom shell needs a warning confirmation). The toolbar **Settings** button opens that window. A built-in dialog hosting the same form is used only if Burp cannot register a panel.

## Accessibility
Everything reachable by keyboard; tooltips and accessible names on controls; state not conveyed by colour alone; configurable font size. **Not verified with a screen reader.**

## Known UI gaps
Plain text button labels (no icons); no tab drag-reordering; no split panes; live theme switch tested for errors only.

## Dialog sizing
All multi-line dialogs use `utils/Dialogs`: text width = 38 % of the Burp window, never below 36 or above 62 character widths (font-relative), never above 90 % of the window; paste preview 50 % / 44–90 character widths. No hard-coded pixel widths. Screenshots: `docs/screenshots/elevation-dialog-*.png`.
