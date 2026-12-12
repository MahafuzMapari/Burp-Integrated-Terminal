package com.integratedterminal.utils;

import burp.api.montoya.logging.Logging;

/**
 * Diagnostic logging. By design this class never receives terminal input, terminal output or
 * environment variables; callers must only pass static diagnostic text. Messages are flattened to
 * a single line to prevent log injection.
 */
public final class LoggingManager {
    private final Logging burp;
    private volatile boolean debugEnabled;

    public LoggingManager(Logging burp) { this.burp = burp; }

    public void setDebugEnabled(boolean enabled) { this.debugEnabled = enabled; }

    public void info(String message) { out("[IntegratedTerminal] " + flat(message)); }

    public void warn(String message) { out("[IntegratedTerminal][WARN] " + flat(message)); }

    public void debug(String message) {
        if (debugEnabled) out("[IntegratedTerminal][DEBUG] " + flat(message));
    }

    /** Logs the exception class and a truncated message only (no stack trace, no cause chain). */
    public void error(String message, Throwable t) {
        String detail = t == null ? "" : " (" + t.getClass().getSimpleName()
                + (t.getMessage() == null ? "" : ": " + flat(t.getMessage())) + ")";
        String line = "[IntegratedTerminal][ERROR] " + flat(message) + detail;
        if (burp != null) burp.logToError(line); else System.err.println(line);
    }

    /** Multi-line failure report (exception chain, root-cause frames, platform facts) for the Errors tab. */
    public void diagnose(String what, Throwable t) {
        String text = "[IntegratedTerminal][ERROR] " + Diagnostics.full(what, t);
        if (burp != null) burp.logToError(text); else System.err.println(text);
    }

    private void out(String line) {
        if (burp != null) burp.logToOutput(line); else System.out.println(line);
    }

    static String flat(String s) {
        if (s == null) return "";
        String r = s.replace('\r', ' ').replace('\n', ' ');
        StringBuilder sb = new StringBuilder(Math.min(r.length(), 300));
        for (int i = 0; i < r.length() && sb.length() < 300; i++) {
            char c = r.charAt(i);
            sb.append(c < 0x20 || c == 0x7f ? ' ' : c);
        }
        return sb.toString();
    }
}
