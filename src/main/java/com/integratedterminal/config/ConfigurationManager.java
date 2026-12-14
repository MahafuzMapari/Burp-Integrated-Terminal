package com.integratedterminal.config;

import burp.api.montoya.persistence.Preferences;
import com.integratedterminal.security.SecurityPolicy;

import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Loads and stores non-sensitive preferences through Burp's preference store. Every loaded value is
 * validated and clamped; invalid values fall back to defaults. Terminal content is never stored.
 */
public final class ConfigurationManager {
    private static final String P = "integratedterminal.";
    private static final Pattern HEX = Pattern.compile("^#?[0-9a-fA-F]{6}$");

    private final Preferences prefs; // may be null (unit tests): then settings stay in memory
    private volatile TerminalSettings current = new TerminalSettings();
    private final java.util.List<Consumer<TerminalSettings>> listeners = new CopyOnWriteArrayList<>();

    public ConfigurationManager(Preferences prefs) {
        this.prefs = prefs;
        if (prefs != null) current = load();
    }

    public TerminalSettings get() { return current.copy(); }

    /** Listeners are called (on the saving thread) with a copy of the new settings after every save. */
    public void addListener(Consumer<TerminalSettings> l) { listeners.add(l); }

    public void removeListener(Consumer<TerminalSettings> l) { listeners.remove(l); }

    public void save(TerminalSettings s) {
        TerminalSettings v = sanitize(s);
        current = v;
        if (prefs != null) persist(v);
        for (Consumer<TerminalSettings> l : listeners) {
            try { l.accept(v.copy()); } catch (RuntimeException ignored) { /* a faulty listener must not break saving */ }
        }
    }

    private void persist(TerminalSettings v) {
        prefs.setString(P + "theme", v.theme.name());
        prefs.setString(P + "fontFamily", v.fontFamily);
        prefs.setInteger(P + "fontSize", v.fontSize);
        prefs.setString(P + "cursor", v.cursor.name());
        prefs.setBoolean(P + "cursorBlink", v.cursorBlink);
        prefs.setInteger(P + "scrollback", v.scrollback);
        prefs.setString(P + "defaultShellId", v.defaultShellId);
        prefs.setString(P + "defaultWorkingDir", v.defaultWorkingDir);
        prefs.setString(P + "envMode", v.envMode.name());
        prefs.setString(P + "customShellPath", v.customShellPath);
        prefs.setString(P + "backgroundHex", v.backgroundHex);
        prefs.setString(P + "foregroundHex", v.foregroundHex);
        prefs.setBoolean(P + "debugLogging", v.debugLogging);
        for (Map.Entry<String, String> e : v.shortcuts.entrySet()) {
            prefs.setString(P + "shortcut." + e.getKey(), e.getValue());
        }
    }

    private TerminalSettings load() {
        TerminalSettings s = new TerminalSettings();
        s.theme = enumOf(TerminalSettings.ThemeMode.class, prefs.getString(P + "theme"), s.theme);
        s.fontFamily = str(prefs.getString(P + "fontFamily"));
        s.fontSize = orDefault(prefs.getInteger(P + "fontSize"), s.fontSize);
        s.cursor = enumOf(TerminalSettings.CursorStyle.class, prefs.getString(P + "cursor"), s.cursor);
        Boolean blink = prefs.getBoolean(P + "cursorBlink");
        if (blink != null) s.cursorBlink = blink;
        s.scrollback = orDefault(prefs.getInteger(P + "scrollback"), s.scrollback);
        s.defaultShellId = str(prefs.getString(P + "defaultShellId"));
        s.defaultWorkingDir = str(prefs.getString(P + "defaultWorkingDir"));
        s.envMode = enumOf(TerminalSettings.EnvMode.class, prefs.getString(P + "envMode"), s.envMode);
        s.customShellPath = str(prefs.getString(P + "customShellPath"));
        s.backgroundHex = str(prefs.getString(P + "backgroundHex"));
        s.foregroundHex = str(prefs.getString(P + "foregroundHex"));
        Boolean dbg = prefs.getBoolean(P + "debugLogging");
        if (dbg != null) s.debugLogging = dbg;
        for (String key : TerminalSettings.defaultShortcuts().keySet()) {
            String v = prefs.getString(P + "shortcut." + key);
            if (v != null && !v.isBlank()) s.shortcuts.put(key, v.trim());
        }
        return sanitize(s);
    }

    /** Returns a validated copy; never throws. */
    public static TerminalSettings sanitize(TerminalSettings in) {
        TerminalSettings s = in.copy();
        s.fontSize = Math.max(8, Math.min(48, s.fontSize));
        s.scrollback = SecurityPolicy.clampScrollback(s.scrollback);
        s.fontFamily = limit(str(s.fontFamily), 80);
        s.defaultShellId = limit(str(s.defaultShellId), 40);
        s.defaultWorkingDir = limit(str(s.defaultWorkingDir), 1024);
        s.customShellPath = limit(str(s.customShellPath), 1024);
        if (!s.backgroundHex.isEmpty() && !HEX.matcher(s.backgroundHex).matches()) s.backgroundHex = "";
        if (!s.foregroundHex.isEmpty() && !HEX.matcher(s.foregroundHex).matches()) s.foregroundHex = "";
        return s;
    }

    private static String str(String v) { return v == null ? "" : v.trim(); }
    private static String limit(String v, int n) { return v.length() > n ? v.substring(0, n) : v; }
    private static int orDefault(Integer v, int d) { return v == null ? d : v; }

    private static <E extends Enum<E>> E enumOf(Class<E> c, String v, E d) {
        if (v == null) return d;
        try { return Enum.valueOf(c, v); } catch (IllegalArgumentException e) { return d; }
    }
}
