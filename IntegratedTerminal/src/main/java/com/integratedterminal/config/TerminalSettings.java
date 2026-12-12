package com.integratedterminal.config;

import java.util.LinkedHashMap;
import java.util.Map;

/** Mutable, non-sensitive user preferences. Never contains terminal content or credentials. */
public final class TerminalSettings {
    public enum ThemeMode { AUTO, DARK, LIGHT }
    public enum CursorStyle { BLOCK, UNDERLINE, BAR }
    public enum EnvMode { INHERIT_FILTERED, ALLOWLIST_ONLY }

    public static final String A_NEW_TAB = "newTab";
    public static final String A_CLOSE_TAB = "closeTab";
    public static final String A_NEXT_TAB = "nextTab";
    public static final String A_PREV_TAB = "prevTab";
    public static final String A_RENAME = "renameTab";
    public static final String A_CLEAR = "clear";
    public static final String A_SEARCH = "search";

    public ThemeMode theme = ThemeMode.AUTO;
    public String fontFamily = "";
    public int fontSize = 13;
    public CursorStyle cursor = CursorStyle.BLOCK;
    public boolean cursorBlink = true;
    public int scrollback = 10_000;
    public String defaultShellId = "";
    public String defaultWorkingDir = "";
    public EnvMode envMode = EnvMode.INHERIT_FILTERED;
    public String customShellPath = "";
    public String backgroundHex = "";
    public String foregroundHex = "";
    public boolean debugLogging = false;
    public final Map<String, String> shortcuts = new LinkedHashMap<>();

    public TerminalSettings() { shortcuts.putAll(defaultShortcuts()); }

    public static Map<String, String> defaultShortcuts() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put(A_NEW_TAB, "ctrl shift T");
        m.put(A_CLOSE_TAB, "ctrl shift W");
        m.put(A_NEXT_TAB, "ctrl PAGE_DOWN");
        m.put(A_PREV_TAB, "ctrl PAGE_UP");
        m.put(A_RENAME, "ctrl shift R");
        m.put(A_CLEAR, "ctrl shift K");
        m.put(A_SEARCH, "ctrl shift F");
        return m;
    }

    public TerminalSettings copy() {
        TerminalSettings c = new TerminalSettings();
        c.theme = theme; c.fontFamily = fontFamily; c.fontSize = fontSize; c.cursor = cursor;
        c.cursorBlink = cursorBlink; c.scrollback = scrollback; c.defaultShellId = defaultShellId;
        c.defaultWorkingDir = defaultWorkingDir; c.envMode = envMode; c.customShellPath = customShellPath;
        c.backgroundHex = backgroundHex; c.foregroundHex = foregroundHex; c.debugLogging = debugLogging;
        c.shortcuts.clear(); c.shortcuts.putAll(shortcuts);
        return c;
    }
}
