package com.integratedterminal.terminal;

import com.jediterm.core.util.TermSize;
import com.jediterm.terminal.ProcessTtyConnector;
import com.pty4j.PtyProcess;
import com.pty4j.WinSize;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Connects JediTerm to a PTY. This is the only place bytes are written to a PTY and it is reached only
 * through the terminal widget (keystrokes, user paste) or the explicit Interrupt action.
 */
final class GuardedPtyConnector extends ProcessTtyConnector {
    private final PtyProcess pty;

    GuardedPtyConnector(PtyProcess process) {
        super(process, StandardCharsets.UTF_8);
        this.pty = process;
    }

    @Override public void resize(TermSize size) {
        if (isConnected()) pty.setWinSize(new WinSize(size.getColumns(), size.getRows()));
    }

    @Override public boolean isConnected() { return pty.isAlive(); }

    @Override public String getName() { return "Local"; }

    /** Sends the terminal interrupt character (what Ctrl+C types). Triggered only by an explicit user action. */
    void interrupt() throws IOException { write(new byte[] {0x03}); }
}
