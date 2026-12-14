package com.integratedterminal.terminal;

import com.jediterm.core.util.TermSize;
import com.jediterm.terminal.Questioner;
import com.jediterm.terminal.TtyConnector;

import java.io.IOException;

/** Wraps any connector so that everything the emulator reads has passed through an {@link OutputGuard}. */
final class GuardingTtyConnector implements TtyConnector {
    private final TtyConnector delegate;
    private final OutputGuard guard = new OutputGuard();
    private final char[] raw = new char[8192];
    private final StringBuilder pending = new StringBuilder();
    private int pendingPos;

    GuardingTtyConnector(TtyConnector delegate) { this.delegate = delegate; }

    @Override
    public int read(char[] buf, int off, int len) throws IOException {
        while (pendingPos >= pending.length()) {
            pending.setLength(0);
            pendingPos = 0;
            int n = delegate.read(raw, 0, raw.length);
            if (n < 0) return n;
            guard.filter(raw, 0, n, pending); // may produce nothing (swallowed string): read again
        }
        int k = Math.min(len, pending.length() - pendingPos);
        pending.getChars(pendingPos, pendingPos + k, buf, off);
        pendingPos += k;
        return k;
    }

    @Override public boolean ready() throws IOException { return pendingPos < pending.length() || delegate.ready(); }
    @Override public void write(byte[] bytes) throws IOException { delegate.write(bytes); }
    @Override public void write(String string) throws IOException { delegate.write(string); }
    @Override public boolean isConnected() { return delegate.isConnected(); }
    @Override public int waitFor() throws InterruptedException { return delegate.waitFor(); }
    @Override public String getName() { return delegate.getName(); }
    @Override public void close() { delegate.close(); }
    @Override public void resize(TermSize size) { delegate.resize(size); }
    @SuppressWarnings({"removal", "deprecation"})
    @Override public boolean init(Questioner q) { return delegate.init(q); }
}
