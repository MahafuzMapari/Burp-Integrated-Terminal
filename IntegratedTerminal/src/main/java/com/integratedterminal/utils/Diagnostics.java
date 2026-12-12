package com.integratedterminal.utils;

/**
 * Builds human-readable failure descriptions from exception chains. Output contains only exception class
 * names, truncated messages and stack-frame locations: never terminal content, input or environment.
 */
public final class Diagnostics {
    private Diagnostics() { }

    /** "Outer: msg  <-  Inner: msg  <-  Root: msg" (max 8 levels). */
    public static String chain(Throwable t) {
        StringBuilder sb = new StringBuilder();
        Throwable c = t;
        int depth = 0;
        while (c != null && depth < 8) {
            if (depth > 0) sb.append("  <-  ");
            sb.append(c.getClass().getName());
            if (c.getMessage() != null) sb.append(": ").append(clean(c.getMessage(), 300));
            if (c.getCause() == c) break;
            c = c.getCause();
            depth++;
        }
        return sb.toString();
    }

    public static Throwable root(Throwable t) {
        Throwable c = t;
        int guard = 0;
        while (c.getCause() != null && c.getCause() != c && guard++ < 16) c = c.getCause();
        return c;
    }

    /** Short form for the UI: the root cause only. */
    public static String rootSummary(Throwable t) {
        Throwable r = root(t);
        return r.getClass().getSimpleName() + (r.getMessage() == null ? "" : ": " + clean(r.getMessage(), 200));
    }

    /** First frames of the root cause's stack trace, one per line. */
    public static String topFrames(Throwable t, int n) {
        StackTraceElement[] st = root(t).getStackTrace();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < st.length && i < n; i++) sb.append("    at ").append(st[i]).append('\n');
        return sb.toString();
    }

    /** Environment facts that explain most native-library problems (no user data). */
    public static String platform() {
        return "os=" + System.getProperty("os.name") + " " + System.getProperty("os.version") + " " + System.getProperty("os.arch")
                + ", java=" + System.getProperty("java.version") + " (" + System.getProperty("java.vendor") + ")"
                + ", java.io.tmpdir=" + System.getProperty("java.io.tmpdir")
                + ", jna.tmpdir=" + System.getProperty("jna.tmpdir")
                + ", jna.boot.library.path=" + System.getProperty("jna.boot.library.path")
                + ", jna.noclasspath=" + System.getProperty("jna.noclasspath")
                + ", jna.nosys=" + System.getProperty("jna.nosys")
                + ", " + jnaOrigin();
    }

    /** Where the JNA classes in use come from (no initialisation is triggered). */
    private static String jnaOrigin() {
        try {
            Class<?> c = Class.forName("com.sun.jna.Native", false, Diagnostics.class.getClassLoader());
            java.security.CodeSource cs = c.getProtectionDomain().getCodeSource();
            return "jna.codesource=" + (cs == null ? "?" : cs.getLocation()) + ", jna.loader=" + c.getClassLoader().getClass().getName();
        } catch (Throwable t) {
            return "jna=unavailable";
        }
    }

    public static String full(String what, Throwable t) {
        return what + "\n  " + chain(t) + "\n" + topFrames(t, 12) + "  " + platform();
    }

    private static String clean(String s, int max) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length() && sb.length() < max; i++) {
            char c = s.charAt(i);
            sb.append(c < 0x20 || c == 0x7f ? ' ' : c);
        }
        return sb.toString();
    }
}
