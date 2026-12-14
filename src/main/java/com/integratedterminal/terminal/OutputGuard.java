package com.integratedterminal.terminal;

/**
 * Bounds the control <em>strings</em> (OSC, DCS, SOS, PM, APC) in untrusted terminal output before they reach the emulator.
 *
 * <p>The bundled JediTerm reads such a string into an unbounded buffer until it sees BEL, ST or ESC-backslash, and it
 * does not honour the standard aborts (ESC, CAN, SUB). Output such as {@code printf '\033]0;'; cat /dev/zero} (or a
 * hostile server banner) therefore grows memory without limit (measured: 5 MB to 219 MB in 8 s) and leaves the display
 * "blind" because everything after the introducer is swallowed, including a later {@code reset}.
 *
 * <p>This filter is a small state machine over the character stream:
 * <ul>
 *   <li>a string longer than {@link #MAX_STRING_CHARS} is terminated toward the parser (ESC-backslash) and the rest of that
 *       string is discarded;</li>
 *   <li>ESC (not followed by backslash), CAN and SUB abort the current string, as in standards-compliant terminals;</li>
 *   <li>everything else passes through unchanged, so normal output is unaffected.</li>
 * </ul>
 * It keeps its state between calls, so the result does not depend on how the stream was chunked. Not thread-safe.
 */
public final class OutputGuard {
    public static final int MAX_STRING_CHARS = 4096;

    private static final char ESC = 0x1b;
    private static final char BEL = 0x07;
    private static final char CAN = 0x18;
    private static final char SUB = 0x1a;
    private static final char ST = 0x9c;

    private enum Mode { GROUND, AFTER_ESC, STRING, STRING_ESC, DROP, DROP_ESC }

    private Mode mode = Mode.GROUND;
    private int count;

    /** Appends the guarded form of {@code in[off, off+len)} to {@code out}. */
    public void filter(char[] in, int off, int len, StringBuilder out) {
        for (int i = off; i < off + len; i++) step(in[i], out);
    }

    /** Convenience for tests: filters a whole string. */
    public String filter(String s) {
        StringBuilder out = new StringBuilder();
        filter(s.toCharArray(), 0, s.length(), out);
        return out.toString();
    }

    private void step(char c, StringBuilder out) {
        switch (mode) {
            case GROUND:
                out.append(c);
                if (c == ESC) mode = Mode.AFTER_ESC;
                else if (isC1StringIntroducer(c)) startString();
                break;
            case AFTER_ESC:
                out.append(c);
                if (c == ']' || c == 'P' || c == 'X' || c == '^' || c == '_') startString();
                else if (c != ESC) mode = Mode.GROUND;
                break;
            case STRING:
                if (c == BEL || c == ST) { out.append(c); mode = Mode.GROUND; }
                else if (c == CAN || c == SUB) { terminate(out); mode = Mode.GROUND; }
                else if (c == ESC) mode = Mode.STRING_ESC;
                else if (++count > MAX_STRING_CHARS) { terminate(out); mode = Mode.DROP; }
                else out.append(c);
                break;
            case STRING_ESC:
                if (c == '\\') { terminate(out); mode = Mode.GROUND; }
                else { terminate(out); mode = Mode.GROUND; step(ESC, out); step(c, out); } // a new escape sequence aborts the string
                break;
            case DROP:
                if (c == BEL || c == ST || c == CAN || c == SUB) mode = Mode.GROUND;
                else if (c == ESC) mode = Mode.DROP_ESC;
                break;
            case DROP_ESC:
                if (c == '\\') mode = Mode.GROUND;
                else { mode = Mode.GROUND; step(ESC, out); step(c, out); }
                break;
            default:
                throw new IllegalStateException();
        }
    }

    private void startString() { mode = Mode.STRING; count = 0; }

    private static void terminate(StringBuilder out) { out.append(ESC).append('\\'); }

    private static boolean isC1StringIntroducer(char c) {
        return c == 0x9d || c == 0x90 || c == 0x98 || c == 0x9e || c == 0x9f;
    }
}
