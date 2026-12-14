package com.integratedterminal.terminal;

import com.integratedterminal.privilege.PrivilegeManager;
import com.integratedterminal.security.SecurityPolicy;
import com.integratedterminal.shell.ShellInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

/** Creates, tracks and closes sessions. All methods must be called on the EDT. */
public final class TerminalTabManager implements TerminalSession.Listener {

    public interface Listener {
        void sessionAdded(TerminalSession s);
        void sessionRemoved(TerminalSession s);
        void sessionChanged(TerminalSession s);
    }

    private final SessionServices svc;
    private final List<TerminalSession> sessions = new ArrayList<>();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private boolean shutDown;

    public TerminalTabManager(SessionServices svc) { this.svc = svc; }

    public void addListener(Listener l) { listeners.add(l); }

    public List<TerminalSession> sessions() { return List.copyOf(sessions); }

    public boolean canCreate() { return !shutDown && sessions.size() < SecurityPolicy.MAX_SESSIONS; }

    /**
     * Creates a tab. When {@code startNow} is false the shell is not launched until the user presses Start
     * (used for the default tab so that nothing runs merely because the extension loaded).
     */
    public TerminalSession create(ShellInfo shell, boolean elevated, boolean startNow) {
        if (!canCreate()) throw new IllegalStateException("Maximum number of terminal sessions reached.");
        TerminalSession s = new TerminalSession(svc, shell, elevated, uniqueName(shell, elevated));
        s.addListener(this);
        sessions.add(s);
        for (Listener l : listeners) l.sessionAdded(s);
        if (startNow) s.start();
        return s;
    }

    /** Windows hand-off: opens a separate UAC-elevated window. Completes with the launcher's exit code. */
    public CompletableFuture<Integer> launchExternalElevated(PrivilegeManager.ElevationPlan plan) {
        if (plan.mode() != PrivilegeManager.Mode.EXTERNAL_WINDOW) return CompletableFuture.completedFuture(-1);
        return svc.processes().runLauncher(plan.command(), 120);
    }

    public void close(TerminalSession s) {
        if (!sessions.remove(s)) return;
        s.close();
        for (Listener l : listeners) l.sessionRemoved(s);
    }

    /** Called from the extension unloading handler: closes every session and releases all resources. */
    public void shutdown() {
        shutDown = true;
        try {
            for (TerminalSession s : new ArrayList<>(sessions)) {
                sessions.remove(s);
                try { s.close(); } catch (Throwable t) { svc.log().error("Closing a session during unload failed", t); }
                for (Listener l : listeners) {
                    try { l.sessionRemoved(s); } catch (Throwable t) { svc.log().error("A listener failed during unload", t); }
                }
            }
        } finally {
            listeners.clear();
            try { svc.processes().shutdown(); } catch (Throwable t) { svc.log().error("Stopping processes during unload failed", t); }
            svc.scheduler().shutdownNow();
        }
    }

    private String uniqueName(ShellInfo shell, boolean elevated) {
        String base = shell.displayName().replaceAll("\\s*\\(.*\\)$", "");
        if (elevated) base += " (root)";
        String candidate = base;
        int n = 2;
        while (nameTaken(candidate)) candidate = base + " " + n++;
        return SecurityPolicy.sanitizeName(candidate, "Terminal");
    }

    private boolean nameTaken(String n) {
        for (TerminalSession s : sessions) if (s.name().equals(n)) return true;
        return false;
    }

    @Override public void onSessionChanged(TerminalSession s) { for (Listener l : listeners) l.sessionChanged(s); }

    @Override public void onCloseRequested(TerminalSession s) { close(s); }
}
