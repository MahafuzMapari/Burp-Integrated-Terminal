package com.integratedterminal.terminal;

import com.integratedterminal.config.TerminalSettings;
import com.integratedterminal.theme.ThemeManager;
import com.jediterm.core.util.TermSize;
import com.jediterm.terminal.TtyConnector;

import java.io.IOException;
import java.io.InterruptedIOException;

/**
 * Streams an unterminated control string (OSC/DCS/CSI) forever and reports heap growth. Run with a small -Xmx.
 * usage: UnterminatedStringTest <osc|dcs|csi> <seconds> [guarded]
 */
public final class UnterminatedStringTest {
    static final class Endless implements TtyConnector {
        final String prefix; int sent; volatile boolean closed; volatile long total;
        Endless(String prefix) { this.prefix = prefix; }
        @Override public boolean init(com.jediterm.terminal.Questioner q) { return true; }
        @Override public void close() { closed = true; }
        @Override public String getName() { return "endless"; }
        @Override public int read(char[] buf, int off, int len) throws IOException {
            if (closed) throw new InterruptedIOException();
            int n = Math.min(len, 8192);
            for (int i = 0; i < n; i++) {
                buf[off + i] = sent < prefix.length() ? prefix.charAt(sent++) : (total % 97 == 0 ? ';' : 'A');
                total++;
            }
            return n;
        }
        @Override public void write(byte[] b) { }
        @Override public void write(String s) { }
        @Override public boolean isConnected() { return !closed; }
        @Override public int waitFor() { return 0; }
        @Override public boolean ready() { return true; }
        @Override public void resize(TermSize s) { }
    }

    public static void main(String[] a) throws Exception {
        String kind = a[0]; int seconds = Integer.parseInt(a[1]);
        String prefix = kind.equals("osc") ? "\033]0;" : kind.equals("dcs") ? "\033P" : "\033[1;";
        Runtime rt = Runtime.getRuntime();
        TerminalEmulator em = new TerminalEmulator(new TerminalSettings(), new ThemeManager(() -> true));
        Endless feed = new Endless(prefix);
        long before = used(rt);
        em.attachConnector(feed);
        long peak = 0; boolean oom = false;
        for (int i = 0; i < seconds * 4; i++) { Thread.sleep(250); peak = Math.max(peak, used(rt)); }
        feed.close();
        long growthMb = (peak - before) >> 20;
        boolean ok = growthMb < 64;
        System.out.printf("[%s] E2-%s An endless unterminated %s string (%,d chars streamed) does not grow memory: heap %d MB -> peak %d MB (limit: +64 MB, max heap %d MB)%n",
                ok ? "PASS" : "FAIL", kind, kind.toUpperCase(), feed.total, before >> 20, peak >> 20, rt.maxMemory() >> 20);
        System.exit(ok ? 0 : 1);
    }
    static long used(Runtime rt) { return rt.totalMemory() - rt.freeMemory(); }
}
