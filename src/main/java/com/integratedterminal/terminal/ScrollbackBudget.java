package com.integratedterminal.terminal;

import com.integratedterminal.security.SecurityPolicy;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Caps the total scrollback held in memory by all tabs together. Measured cost is roughly 700 bytes per line per tab,
 * so the 200,000-line per-tab maximum is ~140 MB; without a shared budget 16 such tabs would ask Burp's heap for over 2 GB.
 * Each tab gets what it requests while budget remains, and never less than {@link SecurityPolicy#MIN_SCROLLBACK}.
 */
public final class ScrollbackBudget {
    public static final int TOTAL_LINES = 300_000;

    private final AtomicInteger used = new AtomicInteger();

    /** @return the number of lines granted (between MIN_SCROLLBACK and {@code requested}) */
    public int acquire(int requested) {
        for (;;) {
            int u = used.get();
            int available = Math.max(0, TOTAL_LINES - u);
            int grant = Math.max(SecurityPolicy.MIN_SCROLLBACK, Math.min(requested, available));
            if (used.compareAndSet(u, u + grant)) return grant;
        }
    }

    public void release(int lines) {
        if (lines <= 0) return;
        used.updateAndGet(u -> Math.max(0, u - lines));
    }

    public int used() { return used.get(); }
}
