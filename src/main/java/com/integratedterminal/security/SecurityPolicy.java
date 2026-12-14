package com.integratedterminal.security;

import com.integratedterminal.config.TerminalSettings;
import com.integratedterminal.utils.OsUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Central security rules. All checks are pure functions so they can be unit-tested without Burp.
 * This class never logs and never stores any terminal content or credentials.
 */
public final class SecurityPolicy {
    public static final int MAX_SESSIONS = 16;
    public static final int MIN_SCROLLBACK = 1_000;
    public static final int MAX_SCROLLBACK = 200_000;
    public static final int MAX_PASTE_CHARS = 1_000_000;
    public static final int PASTE_CONFIRM_CHARS = 2_000;
    public static final int MAX_NAME_CHARS = 40;
    public static final int MAX_ENV_VARS = 100;

    private static final Pattern ENV_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,127}");

    /** Variables never passed to child shells: they would let Burp's JVM or a preload library leak into shells. */
    private static final Set<String> ENV_DENY = Set.of(
            "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS", "CLASSPATH",
            "LD_PRELOAD", "LD_LIBRARY_PATH", "LD_AUDIT",
            "DYLD_INSERT_LIBRARIES", "DYLD_LIBRARY_PATH", "DYLD_FRAMEWORK_PATH");

    private static final Set<String> ENV_ALLOW = Set.of(
            "PATH", "HOME", "USER", "LOGNAME", "SHELL", "LANG", "LANGUAGE", "TZ", "TMPDIR", "TEMP", "TMP",
            "USERPROFILE", "USERNAME", "SYSTEMROOT", "SYSTEMDRIVE", "WINDIR", "COMSPEC", "PATHEXT", "APPDATA",
            "LOCALAPPDATA", "PROGRAMFILES", "PROGRAMFILES(X86)", "PROGRAMW6432", "PROGRAMDATA", "COMPUTERNAME",
            "USERDOMAIN", "OS", "NUMBER_OF_PROCESSORS", "PROCESSOR_ARCHITECTURE", "HOMEDRIVE", "HOMEPATH",
            "DISPLAY", "WAYLAND_DISPLAY", "SSH_AUTH_SOCK", "DBUS_SESSION_BUS_ADDRESS");

    private SecurityPolicy() { }

    // ---- executables ---------------------------------------------------------------------------

    /** @return empty if the executable is acceptable, otherwise a human-readable reason. */
    public static Optional<String> validateExecutable(Path p) {
        if (p == null) return Optional.of("No path given.");
        if (!p.isAbsolute()) return Optional.of("Path must be absolute.");
        if (!p.equals(p.normalize())) return Optional.of("Path must be normalised (no '.' or '..').");
        if (p.toString().indexOf('\0') >= 0) return Optional.of("Path contains a NUL character.");
        if (!Files.isRegularFile(p)) return Optional.of("Not a regular file.");
        if (!Files.isExecutable(p)) return Optional.of("File is not executable.");
        if (OsUtil.isUnixLike()) {
            try {
                Path real = p.toRealPath();
                Set<PosixFilePermission> f = Files.getPosixFilePermissions(real);
                if (f.contains(PosixFilePermission.GROUP_WRITE) || f.contains(PosixFilePermission.OTHERS_WRITE)) {
                    return Optional.of("Executable is writable by group or others.");
                }
                Path parent = real.getParent();
                if (parent != null && Files.getPosixFilePermissions(parent).contains(PosixFilePermission.OTHERS_WRITE)) {
                    return Optional.of("Executable's directory is writable by others.");
                }
            } catch (IOException | UnsupportedOperationException e) {
                return Optional.of("Could not verify file permissions.");
            }
        }
        return Optional.empty();
    }

    // ---- elevation ----------------------------------------------------------------------------

    /**
     * Elevated sessions run the shell with administrator/root rights, so the program must not be modifiable by
     * ordinary users (otherwise malware running as the user could swap it just before you elevate).
     * Unix rule: the real file and every directory above it are owned by root and not group/other-writable.
     */
    public static Optional<String> validateForElevationUnix(Path exe) {
        try {
            Path real = exe.toRealPath();
            if (!isRootOwned(real)) return Optional.of(real + " is not owned by root.");
            if (writableByOthers(real)) return Optional.of(real + " is writable by group or others.");
            for (Path d = real.getParent(); d != null; d = d.getParent()) {
                if (!isRootOwned(d)) return Optional.of("The folder " + d + " is not owned by root.");
                if (writableByOthers(d)) return Optional.of("The folder " + d + " is writable by group or others.");
            }
            return Optional.empty();
        } catch (IOException | RuntimeException e) {
            return Optional.of("The shell's ownership and permissions could not be verified.");
        }
    }

    private static boolean isRootOwned(Path p) throws IOException {
        try {
            return ((Integer) Files.getAttribute(p, "unix:uid")) == 0;
        } catch (UnsupportedOperationException | IllegalArgumentException e) {
            return "root".equals(Files.getOwner(p).getName());
        }
    }

    private static boolean writableByOthers(Path p) throws IOException {
        Set<PosixFilePermission> f = Files.getPosixFilePermissions(p);
        return f.contains(PosixFilePermission.GROUP_WRITE) || f.contains(PosixFilePermission.OTHERS_WRITE);
    }

    /** Windows rule: the program lives under the Windows or Program Files folders (admin-only writable by default). */
    public static Optional<String> validateForElevationWindows(String path, List<String> trustedRoots) {
        String n = path.replace('\\', '/').toLowerCase(Locale.ROOT);
        if (n.startsWith("//") || n.contains("/../") || n.endsWith("/..")) return Optional.of("The path is a network path or contains '..'.");
        for (String r : trustedRoots) {
            if (r == null || r.isBlank()) continue;
            String root = r.replace('\\', '/').toLowerCase(Locale.ROOT);
            if (!root.endsWith("/")) root += "/";
            if (n.startsWith(root)) return Optional.empty();
        }
        return Optional.of("It is not inside the Windows or Program Files folders.");
    }

    public static List<String> windowsTrustedRoots() {
        List<String> r = new ArrayList<>();
        for (String k : new String[] {"SystemRoot", "ProgramFiles", "ProgramFiles(x86)", "ProgramW6432"}) {
            String v = System.getenv(k);
            if (v != null && !v.isBlank()) r.add(v);
        }
        return r;
    }

    // ---- working directory ---------------------------------------------------------------------

    public static Optional<String> validateWorkingDirectory(String dir) {
        if (dir == null || dir.isBlank()) return Optional.empty();
        if (dir.indexOf('\0') >= 0) return Optional.of("Directory contains a NUL character.");
        try {
            Path p = Path.of(dir);
            if (!p.isAbsolute()) return Optional.of("Directory must be an absolute path.");
            if (!Files.isDirectory(p)) return Optional.of("Directory does not exist.");
        } catch (RuntimeException e) {
            return Optional.of("Invalid directory path.");
        }
        return Optional.empty();
    }

    // ---- environment ---------------------------------------------------------------------------

    public static final class EnvParseResult {
        public final Map<String, String> vars = new TreeMap<>();
        public final List<String> errors = new ArrayList<>();
    }

    /** Parses "NAME=VALUE" lines. Blank lines and lines starting with '#' are ignored. */
    public static EnvParseResult parseEnvText(String text) {
        EnvParseResult r = new EnvParseResult();
        if (text == null) return r;
        int lineNo = 0;
        for (String raw : text.split("\\R", -1)) {
            lineNo++;
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            int eq = line.indexOf('=');
            if (eq <= 0) { r.errors.add("Line " + lineNo + ": expected NAME=VALUE."); continue; }
            String name = line.substring(0, eq).strip();
            String value = line.substring(eq + 1);
            if (!ENV_NAME.matcher(name).matches()) { r.errors.add("Line " + lineNo + ": invalid variable name."); continue; }
            if (value.indexOf('\0') >= 0 || value.length() > 8192) { r.errors.add("Line " + lineNo + ": invalid value."); continue; }
            if (r.vars.size() >= MAX_ENV_VARS) { r.errors.add("Too many variables (max " + MAX_ENV_VARS + ")."); break; }
            r.vars.put(name, value);
        }
        return r;
    }

    /**
     * Builds the environment for a child shell. The base environment is filtered (never logged), TERM is
     * set for a real terminal, and validated per-session variables are applied last.
     */
    public static Map<String, String> buildEnvironment(Map<String, String> base,
                                                       TerminalSettings.EnvMode mode,
                                                       Map<String, String> sessionVars) {
        Map<String, String> out = OsUtil.isWindows() ? new TreeMap<>(String.CASE_INSENSITIVE_ORDER) : new HashMap<>();
        for (Map.Entry<String, String> e : base.entrySet()) {
            String k = e.getKey();
            if (k == null || e.getValue() == null) continue;
            String up = k.toUpperCase(Locale.ROOT);
            if (ENV_DENY.contains(up) || up.startsWith("BURP_")) continue;
            if (mode == TerminalSettings.EnvMode.ALLOWLIST_ONLY
                    && !(ENV_ALLOW.contains(up) || up.startsWith("LC_") || up.startsWith("XDG_"))) continue;
            out.put(k, e.getValue());
        }
        out.put("TERM", "xterm-256color");
        out.put("COLORTERM", "truecolor");
        if (sessionVars != null) {
            for (Map.Entry<String, String> e : sessionVars.entrySet()) {
                if (ENV_NAME.matcher(e.getKey()).matches() && e.getValue().indexOf('\0') < 0) out.put(e.getKey(), e.getValue());
            }
        }
        return out;
    }

    // ---- paste ---------------------------------------------------------------------------------

    public static final class PasteResult {
        public final String text;
        public final int removedChars;
        PasteResult(String text, int removed) { this.text = text; this.removedChars = removed; }
    }

    /**
     * Removes characters that could break out of bracketed paste or hide content: C0/C1 control
     * characters (except TAB, LF, CR), DEL, and Unicode bidirectional override characters.
     */
    public static PasteResult sanitizePaste(String in) {
        StringBuilder sb = new StringBuilder(in.length());
        int removed = 0;
        for (int i = 0; i < in.length(); i++) {
            char c = in.charAt(i);
            boolean keep;
            if (c == '\t' || c == '\n' || c == '\r') keep = true;
            else if (c < 0x20 || (c >= 0x7f && c <= 0x9f)) keep = false;
            else if ((c >= 0x202a && c <= 0x202e) || (c >= 0x2066 && c <= 0x2069)) keep = false;
            else keep = true;
            if (keep) sb.append(c); else removed++;
        }
        return new PasteResult(sb.toString(), removed);
    }

    public static boolean pasteNeedsConfirmation(String sanitized) {
        return sanitized.indexOf('\n') >= 0 || sanitized.indexOf('\r') >= 0 || sanitized.length() > PASTE_CONFIRM_CHARS;
    }

    // ---- names, limits -------------------------------------------------------------------------

    public static String sanitizeName(String name, String fallback) {
        if (name == null) return fallback;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length() && sb.length() < MAX_NAME_CHARS; i++) {
            char c = name.charAt(i);
            if (c >= 0x20 && c != 0x7f && !(c >= 0x80 && c <= 0x9f)
                    && !(c >= 0x202a && c <= 0x202e) && !(c >= 0x2066 && c <= 0x2069)) sb.append(c);
        }
        String r = sb.toString().strip();
        return r.isEmpty() ? fallback : r;
    }

    public static int clampScrollback(int v) { return Math.max(MIN_SCROLLBACK, Math.min(MAX_SCROLLBACK, v)); }
}
