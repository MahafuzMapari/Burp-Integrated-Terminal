package com.integratedterminal.terminal;

import com.integratedterminal.config.TerminalSettings;
import com.integratedterminal.privilege.PrivilegeLevel;
import com.integratedterminal.privilege.PrivilegeManager;
import com.integratedterminal.security.SecurityPolicy;
import com.integratedterminal.shell.ShellInfo;
import com.pty4j.PtyProcess;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.FlowLayout;
import java.awt.Font;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * One terminal tab. Owns exactly one PTY process at a time, its emulator and its UI. Sessions share no
 * mutable state with each other. All Swing access happens on the EDT; process work is done on worker threads.
 */
public final class TerminalSession {
    public enum State { NEW, STARTING, RUNNING, EXITED, TERMINATED, FAILED, CLOSED }

    public interface Listener {
        void onSessionChanged(TerminalSession session);
        void onCloseRequested(TerminalSession session);
    }

    private static final String CARD_READY = "ready";
    private static final String CARD_TERM = "term";

    private final UUID id = UUID.randomUUID();
    private final SessionServices svc;
    private final ShellInfo shell;
    private final boolean elevated;
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();

    private final JPanel view = new JPanel(new BorderLayout());
    private final JPanel cards = new JPanel(new CardLayout());
    private final JPanel banner = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
    private final JLabel bannerText = new JLabel();

    private volatile String name;
    private volatile String startDir = "";
    private volatile Map<String, String> sessionEnv = new TreeMap<>();
    private volatile State state = State.NEW;
    private volatile PrivilegeLevel privilege;
    private volatile boolean busy;
    private volatile Integer exitCode;
    private volatile long pid = -1;
    private volatile String liveCwd = "";
    private volatile String failure = "";
    private volatile String failureDetail = "";
    private final JButton copyDetails = new JButton("Copy details");

    private TerminalEmulator emulator;      // EDT only
    private int scrollbackGranted;          // EDT only: lines reserved in the shared budget
    private int scrollbackRequested;        // EDT only
    private PtyProcess process;             // EDT only
    private ScheduledFuture<?> poller;      // EDT only
    private volatile boolean shown;         // this tab is on screen
    private volatile boolean panelShown;    // the extension's tab (parent of this view) is on screen
    private volatile int pollTick;          // incremented by the scheduler thread, reset to 0 by the EDT
    private boolean userStopped;            // EDT only

    public TerminalSession(SessionServices svc, ShellInfo shell, boolean elevated, String name) {
        this.svc = svc;
        this.shell = shell;
        this.elevated = elevated;
        this.name = name;
        this.privilege = elevated ? PrivilegeLevel.ELEVATED_REQUESTED : PrivilegeLevel.NORMAL;
        buildView();
    }

    // ---- accessors -----------------------------------------------------------------------------
    public UUID id() { return id; }
    public String name() { return name; }
    public ShellInfo shell() { return shell; }
    public State state() { return state; }
    public PrivilegeLevel privilege() { return privilege; }
    public boolean isBusy() { return busy; }
    public Integer exitCode() { return exitCode; }
    public long pid() { return pid; }
    public String failure() { return failure; }
    public String startDirectory() { return startDir; }
    public Map<String, String> sessionEnvironment() { return new TreeMap<>(sessionEnv); }
    public JPanel view() { return view; }
    public boolean isActive() { return state == State.RUNNING || state == State.STARTING; }
    public void addListener(Listener l) { listeners.add(l); }

    /** Best-effort current directory (Linux only); otherwise the configured start directory. */
    public String displayDirectory() {
        if (!liveCwd.isEmpty()) return liveCwd;
        return effectiveStartDir();
    }

    public void setName(String newName) {
        this.name = SecurityPolicy.sanitizeName(newName, this.name);
        fire();
    }

    /** @return an error message, or null when accepted. Applies at the next (re)start. */
    public String setStartDirectory(String dir) {
        String d = dir == null ? "" : dir.strip();
        var err = SecurityPolicy.validateWorkingDirectory(d);
        if (err.isPresent()) return err.get();
        this.startDir = d;
        return null;
    }

    public void setSessionEnvironment(Map<String, String> vars) { this.sessionEnv = new TreeMap<>(vars); }

    // ---- lifecycle (EDT) -----------------------------------------------------------------------

    /** Starts the shell. Only ever called from an explicit user action. */
    public void start() {
        if (!(state == State.NEW || state == State.EXITED || state == State.TERMINATED || state == State.FAILED)) return;
        var exeErr = SecurityPolicy.validateExecutable(shell.executable());
        if (exeErr.isPresent()) { // the shell was detected earlier but has since been removed, moved or changed
            fail("The shell program " + shell.executable() + " is not available: " + exeErr.get()
                    + " Install it again or choose another shell in Settings.");
            return;
        }
        TerminalSettings s = svc.config().get();
        String dir = effectiveStartDir();
        var dirErr = SecurityPolicy.validateWorkingDirectory(dir);
        if (dirErr.isPresent()) { fail("Working directory problem: " + dirErr.get()); return; }

        List<String> argv;
        if (elevated) {
            PrivilegeManager.ElevationPlan plan = svc.privileges().plan(shell);
            if (plan.mode() == PrivilegeManager.Mode.EMBEDDED_SUDO) argv = plan.command();
            else if (plan.mode() == PrivilegeManager.Mode.ALREADY_ELEVATED) argv = shell.commandLine();
            else { fail("Elevation is not available for an embedded session: " + plan.explanation()); return; }
        } else {
            argv = shell.commandLine();
        }
        if (!elevated && svc.privileges().isBurpElevated()) privilege = PrivilegeLevel.ELEVATED_VERIFIED;
        if (elevated && svc.privileges().isBurpElevated()) privilege = PrivilegeLevel.ELEVATED_VERIFIED;

        Map<String, String> env = SecurityPolicy.buildEnvironment(System.getenv(), s.envMode, sessionEnv);
        Path cwd = Path.of(dir);

        userStopped = false;
        exitCode = null;
        failure = "";
        disposeEmulator();
        scrollbackRequested = s.scrollback;
        scrollbackGranted = svc.scrollback().acquire(s.scrollback);
        TerminalSettings effective = s.copy();
        effective.scrollback = scrollbackGranted;
        emulator = new TerminalEmulator(effective, svc.themes());
        cards.add(emulator.component(), CARD_TERM);
        banner.setVisible(false);
        copyDetails.setVisible(false);
        setState(State.STARTING);

        final TerminalEmulator em = emulator;
        final List<String> command = List.copyOf(argv);
        svc.scheduler().execute(() -> {
            try {
                PtyProcess p = svc.processes().start(id, command, cwd, env, 80, 24);
                SwingUtilities.invokeLater(() -> onStarted(p, em));
            } catch (Throwable e) { // includes Errors such as UnsatisfiedLinkError / NoClassDefFoundError
                svc.log().diagnose("Failed to start a terminal session", e);
                String detail = com.integratedterminal.utils.Diagnostics.full("Could not start " + shell.displayName(), e);
                String summary = com.integratedterminal.utils.Diagnostics.rootSummary(e);
                SwingUtilities.invokeLater(() -> fail("Could not start " + shell.displayName() + ": " + summary, detail));
            }
        });
    }

    private void onStarted(PtyProcess p, TerminalEmulator em) {
        if (state == State.CLOSED || em != emulator) {
            svc.processes().terminate(id);
            return;
        }
        if (userStopped) { // Kill was requested while the shell was still starting
            svc.processes().terminate(id);
            process = null;
            exitCode = null;
            setState(State.TERMINATED);
            bannerText.setText("Process was terminated before it finished starting.");
            banner.setVisible(true);
            return;
        }
        process = p;
        pid = p.pid();
        em.attach(p);
        ((CardLayout) cards.getLayout()).show(cards, CARD_TERM);
        setState(State.RUNNING);
        em.focus();
        svc.processes().awaitExit(id, p).whenComplete((code, t) -> SwingUtilities.invokeLater(() -> onExit(p, code != null ? code : -1)));
        poller = svc.scheduler().scheduleWithFixedDelay(() -> poll(p), 700, 1000, TimeUnit.MILLISECONDS);
    }

    /** Runs on the scheduler thread; only reads process state, then posts results to the EDT. */
    private long lastPollErrorLogMs;       // scheduler thread only
    private int suppressedPollErrors;       // scheduler thread only
    private static final long POLL_ERROR_LOG_INTERVAL_MS = 60_000;

    private void poll(PtyProcess p) {
        // scheduleWithFixedDelay silently cancels all future runs if one run throws, so a failure must never escape
        // (except serious VM errors, which are logged and rethrown).
        try {
            pollOnce(p);
        } catch (IOException e) {
            svc.log().debug("Status poll could not read process information: " + e.getClass().getSimpleName()); // expected, e.g. the process just exited
        } catch (RuntimeException | Error e) {
            logPollFailure(e);
            if (e instanceof VirtualMachineError) throw e;
        }
    }

    /** Unexpected poll failures are errors, but at most one is logged per minute so a persistent fault cannot flood the log. */
    private void logPollFailure(Throwable t) {
        long now = System.currentTimeMillis();
        if (lastPollErrorLogMs != 0 && now - lastPollErrorLogMs < POLL_ERROR_LOG_INTERVAL_MS) { suppressedPollErrors++; return; }
        String more = suppressedPollErrors > 0 ? " (" + suppressedPollErrors + " similar failures suppressed)" : "";
        lastPollErrorLogMs = now;
        suppressedPollErrors = 0;
        svc.log().error("Status poll failed" + more, t);
    }

    private void pollOnce(PtyProcess p) throws IOException {
        // Cadence: visible tab every second; other tabs of a visible extension every 4 s; everything every 15 s while the
        // user is working in another Burp tab. Keeps background cost near zero without a stale-looking UI.
        int every = shown ? 1 : (panelShown ? 4 : 15);
        int tick = pollTick;
        pollTick = tick + 1;
        if ((tick % every) != 0) return;
        boolean nowBusy = svc.processes().hasChildProcesses(p);
        String cwd = readLinuxCwd(p.pid());
        boolean verified = elevated && privilege == PrivilegeLevel.ELEVATED_REQUESTED
                && svc.privileges().observeRootDescendant(p.pid());
        if (nowBusy != busy || !cwd.equals(liveCwd) || verified) {
            busy = nowBusy;
            liveCwd = cwd;
            if (verified) privilege = PrivilegeLevel.ELEVATED_VERIFIED;
            SwingUtilities.invokeLater(this::fire);
        }
    }

    private static String readLinuxCwd(long pid) throws IOException {
        if (!System.getProperty("os.name", "").toLowerCase().contains("linux")) return "";
        return Files.readSymbolicLink(Path.of("/proc", Long.toString(pid), "cwd")).toString();
    }

    private void onExit(PtyProcess p, int code) {
        if (p != process || state == State.CLOSED) return;
        cancelPoller();
        busy = false;
        exitCode = code;
        setState(userStopped ? State.TERMINATED : State.EXITED);
        bannerText.setText(userStopped ? "Process was terminated." : "Process exited with code " + code + ".");
        banner.setVisible(true);
    }

    private void fail(String message) { fail(message, message); }

    private void fail(String message, String detail) {
        failure = message;
        failureDetail = detail;
        copyDetails.setVisible(!detail.equals(message));
        cancelPoller();
        setState(State.FAILED);
        bannerText.setText(message);
        banner.setVisible(true);
        ((CardLayout) cards.getLayout()).show(cards, CARD_READY);
    }

    /** Sends the interrupt character (Ctrl+C) to the foreground process. */
    public void interrupt() {
        if (state != State.RUNNING || emulator == null) return;
        final TerminalEmulator em = emulator;
        svc.scheduler().execute(() -> {
            try { em.interrupt(); } catch (IOException e) { svc.log().debug("Interrupt could not be delivered."); }
        });
    }

    /** Terminates the shell and all of its child processes. Completes with the count of survivors. */
    public void terminate(java.util.function.IntConsumer onDoneOnEdt) {
        if (!isActive()) { if (onDoneOnEdt != null) onDoneOnEdt.accept(0); return; }
        userStopped = true;
        svc.processes().terminate(id).thenAccept(left -> SwingUtilities.invokeLater(() -> {
            if (left > 0) svc.log().warn(left + " process(es) could not be terminated (possibly elevated).");
            if (onDoneOnEdt != null) onDoneOnEdt.accept(left);
        }));
    }

    /** Terminates (if needed) and starts a fresh shell in this tab. */
    public void restart() {
        if (isActive()) {
            terminate(left -> resetAndStart());
        } else {
            resetAndStart();
        }
    }

    private void resetAndStart() {
        if (state == State.CLOSED) return;
        process = null;
        state = State.NEW;
        start();
    }

    public void clear() { if (emulator != null) emulator.clear(); }

    public void showSearch() { if (emulator != null && state != State.NEW) emulator.showSearch(); }

    /** Direct export on the calling thread; for large scrollbacks use {@link #exportTextSupplier()} from a background thread. */
    public String exportText() { return emulator == null ? "" : emulator.exportText(); }

    /**
     * Captures this tab's current terminal (on the EDT) and returns a supplier that can be called from any thread. The
     * buffer is read under the emulator's own lock, so it is safe while output is still arriving.
     */
    public java.util.function.Supplier<String> exportTextSupplier() {
        final TerminalEmulator em = emulator;
        return () -> em == null ? "" : em.exportText();
    }

    public void applySettings(TerminalSettings s) {
        if (emulator == null) return;
        TerminalSettings effective = s.copy();
        if (scrollbackGranted > 0) effective.scrollback = scrollbackGranted; // the buffer size is fixed at creation
        emulator.applySettings(effective);
    }

    /** Lines of scrollback this tab actually received (0 before it has started). */
    public int scrollbackLines() { return scrollbackGranted; }

    /** True when the shared memory budget gave this tab fewer lines than the setting asks for. */
    public boolean isScrollbackLimited() { return scrollbackGranted > 0 && scrollbackGranted < scrollbackRequested; }

    public void focusTerminal() { if (emulator != null && state == State.RUNNING) emulator.focus(); }

    /** Final cleanup: stops the process tree, the emulator threads and the poller. */
    public void close() {
        if (state == State.CLOSED) return;
        state = State.CLOSED;
        cancelPoller();
        svc.processes().terminate(id);
        disposeEmulator();
        listeners.clear();
    }

    // ---- internals -----------------------------------------------------------------------------

    private String effectiveStartDir() {
        if (!startDir.isEmpty()) return startDir;
        String d = svc.config().get().defaultWorkingDir;
        if (d != null && !d.isBlank() && SecurityPolicy.validateWorkingDirectory(d).isEmpty()) return d;
        return System.getProperty("user.home", ".");
    }

    private void cancelPoller() {
        if (poller != null) { poller.cancel(false); poller = null; }
    }

    private void disposeEmulator() {
        if (scrollbackGranted > 0) { svc.scrollback().release(scrollbackGranted); scrollbackGranted = 0; }
        if (emulator != null) {
            cards.remove(emulator.component());
            emulator.dispose();
            emulator = null;
        }
    }

    private void setState(State s) {
        state = s;
        fire();
    }

    private void fire() {
        for (Listener l : listeners) l.onSessionChanged(this);
    }

    private void buildView() {
        JPanel ready = new JPanel(new java.awt.GridBagLayout());
        JLabel title = new JLabel(shell.displayName() + (elevated ? " (elevated)" : ""));
        title.setFont(title.getFont().deriveFont(Font.BOLD, 16f));
        JLabel hint = new JLabel("This session has not been started. No command runs until you start it.");
        JButton go = new JButton("Start session");
        go.addActionListener(e -> start());
        go.getAccessibleContext().setAccessibleName("Start terminal session");
        JPanel col = new JPanel();
        col.setLayout(new javax.swing.BoxLayout(col, javax.swing.BoxLayout.Y_AXIS));
        title.setAlignmentX(0.5f); hint.setAlignmentX(0.5f); go.setAlignmentX(0.5f);
        col.add(title); col.add(javax.swing.Box.createVerticalStrut(8)); col.add(hint);
        col.add(javax.swing.Box.createVerticalStrut(12)); col.add(go);
        ready.add(col);
        cards.add(ready, CARD_READY);

        JButton restart = new JButton("Restart");
        restart.addActionListener(e -> restart());
        JButton close = new JButton("Close tab");
        close.addActionListener(e -> { for (Listener l : listeners) l.onCloseRequested(this); });
        banner.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, java.awt.Color.GRAY));
        banner.add(bannerText);
        banner.add(restart);
        banner.add(close);
        copyDetails.setVisible(false);
        copyDetails.setToolTipText("Copy the technical failure details to the clipboard for a bug report");
        copyDetails.addActionListener(e -> java.awt.Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new java.awt.datatransfer.StringSelection(failureDetail), null));
        banner.add(copyDetails);
        banner.setVisible(false);

        view.add(cards, BorderLayout.CENTER);
        view.add(banner, BorderLayout.SOUTH);
        view.addHierarchyListener(e -> {
            if ((e.getChangeFlags() & java.awt.event.HierarchyEvent.SHOWING_CHANGED) == 0) return;
            boolean was = shown;
            shown = view.isShowing();
            java.awt.Container parent = view.getParent();
            panelShown = parent != null && parent.isShowing();
            if (shown && !was && state == State.RUNNING && process != null) {
                final PtyProcess p = process;
                pollTick = 0;
                svc.scheduler().execute(() -> poll(p)); // refresh the status immediately when the tab comes into view
            }
        });
    }

    /** Snapshot for tests/diagnostics: never includes terminal content or environment. */
    List<String> debugSummary() {
        List<String> l = new ArrayList<>();
        l.add("state=" + state);
        l.add("elevated=" + elevated);
        return l;
    }
}
