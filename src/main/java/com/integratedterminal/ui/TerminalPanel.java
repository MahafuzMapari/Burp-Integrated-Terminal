package com.integratedterminal.ui;

import com.integratedterminal.config.ConfigurationManager;
import com.integratedterminal.config.TerminalSettings;
import com.integratedterminal.privilege.PrivilegeLevel;
import com.integratedterminal.privilege.PrivilegeManager;
import com.integratedterminal.security.SecurityPolicy;
import com.integratedterminal.shell.ShellDetector;
import com.integratedterminal.shell.ShellInfo;
import com.integratedterminal.terminal.TerminalSession;
import com.integratedterminal.terminal.TerminalTabManager;
import com.integratedterminal.utils.Dialogs;
import com.integratedterminal.utils.LoggingManager;

import javax.swing.BorderFactory;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JTabbedPane;
import javax.swing.JToolBar;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.UIManager;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.KeyEventDispatcher;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The "Integrated Terminal" suite tab: toolbar, tab bar, terminal area, status bar. EDT only. */
@SuppressWarnings("serial")
public final class TerminalPanel extends JPanel implements TerminalTabManager.Listener, TerminalTabComponent.Actions {
    private static final String CARD_TABS = "tabs";
    private static final String CARD_EMPTY = "empty";

    private final TerminalTabManager manager;
    private final PrivilegeManager privileges;
    private final ConfigurationManager config;
    private final ShellDetector detector;
    private final LoggingManager log;
    private final Runnable settingsOpener;
    private final java.util.function.Consumer<TerminalSettings> configListener = s -> SwingUtilities.invokeLater(this::onSettingsChanged);

    private final JTabbedPane tabs = new JTabbedPane(JTabbedPane.TOP, JTabbedPane.SCROLL_TAB_LAYOUT);
    private final JPanel plusTab = new JPanel();
    private final JPanel center = new JPanel(new CardLayout());
    private final JComboBox<ShellInfo> shellBox = new JComboBox<>();
    private final JLabel status = new JLabel(" ");
    private final JLabel privBadge = new JLabel();
    private final Map<TerminalSession, TerminalTabComponent> headers = new HashMap<>();
    private final Map<java.awt.Component, TerminalSession> byView = new HashMap<>();
    private List<ShellInfo> shells = List.of();
    private Map<String, KeyStroke> keymap = new HashMap<>();
    private KeyEventDispatcher dispatcher;
    private int lastRealIndex = -1;
    private boolean adjusting;

    public TerminalPanel(TerminalTabManager manager, PrivilegeManager privileges, ConfigurationManager config,
                         ShellDetector detector, LoggingManager log) {
        this(manager, privileges, config, detector, log, null);
    }

    /**
     * @param settingsOpener opens Burp's native settings window (where the Integrated Terminal settings panel lives);
     *                       null (or a failure) falls back to a built-in dialog hosting the same form
     */
    public TerminalPanel(TerminalTabManager manager, PrivilegeManager privileges, ConfigurationManager config,
                         ShellDetector detector, LoggingManager log, Runnable settingsOpener) {
        super(new BorderLayout());
        this.settingsOpener = settingsOpener;
        this.manager = manager;
        this.privileges = privileges;
        this.config = config;
        this.detector = detector;
        this.log = log;
        manager.addListener(this);
        config.addListener(configListener);

        add(buildTop(), BorderLayout.NORTH);
        center.add(tabs, CARD_TABS);
        center.add(buildEmptyState(), CARD_EMPTY);
        add(center, BorderLayout.CENTER);
        add(buildStatusBar(), BorderLayout.SOUTH);

        tabs.addTab("+", plusTab);
        tabs.setToolTipTextAt(0, "New terminal");
        tabs.addChangeListener(e -> onTabSelected());
        showCard(CARD_EMPTY);
        reloadShells();
        reloadKeymap();
        updateStatus();
    }

    /** Creates the default tab. The shell is NOT launched until the user presses "Start session". */
    public void createDefaultTab() {
        ShellInfo def = detector.pickDefault(config.get(), shells);
        if (def != null) manager.create(def, false, false);
    }

    // ---- construction --------------------------------------------------------------------------

    private JPanel buildTop() {
        JPanel top = new JPanel(new BorderLayout());
        if (privileges.isBurpElevated()) {
            JLabel warn = new JLabel("  Burp Suite is running with administrative privileges: every terminal session here is elevated.  ");
            warn.setOpaque(true);
            warn.setBackground(new Color(0xb3261e));
            warn.setForeground(Color.WHITE);
            warn.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
            top.add(warn, BorderLayout.NORTH);
        }
        JToolBar bar = new JToolBar();
        bar.setFloatable(false);
        newTerminalButton = button("New terminal", "Open a new terminal tab with the selected shell (Ctrl+Shift+T)", this::newTerminal);
        bar.add(newTerminalButton);
        shellBox.setToolTipText("Shell for new terminals");
        shellBox.getAccessibleContext().setAccessibleName("Shell");
        shellBox.setMaximumSize(new java.awt.Dimension(240, 28));
        bar.add(shellBox);
        bar.addSeparator();
        elevatedButton = button("Run as Administrator / Root", "Open an elevated session through the operating system's own authorization", this::newElevated);
        bar.add(elevatedButton);
        bar.addSeparator();
        bar.add(button("Clear", "Clear the display and scrollback (nothing is sent to the shell)", () -> withCurrent(TerminalSession::clear)));
        bar.add(button("Restart", "Restart the shell in this tab", this::restartCurrent));
        bar.add(button("Interrupt", "Send Ctrl+C to the foreground program", () -> withCurrent(TerminalSession::interrupt)));
        bar.add(button("Kill", "Terminate the shell and all of its child processes", this::killCurrent));
        bar.addSeparator();
        bar.add(button("Search", "Search the output (Ctrl+Shift+F)", () -> withCurrent(TerminalSession::showSearch)));
        bar.add(button("Export\u2026", "Save the terminal output to a text file", this::exportCurrent));
        bar.add(button("Settings", settingsOpener != null ? "Open Burp's settings window (look for Integrated Terminal)" : "Terminal settings", this::openSettings));
        top.add(bar, BorderLayout.CENTER);
        return top;
    }

    private final JLabel emptyTitle = new JLabel("No terminal sessions");
    private final JPanel emptyBody = new JPanel();
    private final JButton emptyOpen = new JButton("Open a terminal");
    private final JButton emptyDetect = new JButton("Detect shells again");
    private JButton newTerminalButton;
    private JButton elevatedButton;

    private JPanel buildEmptyState() {
        JPanel p = new JPanel(new java.awt.GridBagLayout());
        JPanel col = new JPanel();
        col.setLayout(new javax.swing.BoxLayout(col, javax.swing.BoxLayout.Y_AXIS));
        emptyTitle.setFont(emptyTitle.getFont().deriveFont(Font.BOLD, 16f));
        emptyBody.setLayout(new javax.swing.BoxLayout(emptyBody, javax.swing.BoxLayout.Y_AXIS));
        emptyOpen.addActionListener(e -> newTerminal());
        emptyDetect.addActionListener(e -> { reloadShells(); });
        emptyDetect.setVisible(false);
        JButton emptySettings = new JButton("Open settings");
        emptySettings.addActionListener(e -> openSettings());
        emptySettings.setVisible(false);
        emptySettings.setName("emptySettings");
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.CENTER, 8, 0));
        buttons.add(emptyOpen); buttons.add(emptyDetect); buttons.add(emptySettings);
        emptyTitle.setAlignmentX(0.5f); emptyBody.setAlignmentX(0.5f); buttons.setAlignmentX(0.5f);
        col.add(emptyTitle); col.add(javax.swing.Box.createVerticalStrut(8)); col.add(emptyBody);
        col.add(javax.swing.Box.createVerticalStrut(12)); col.add(buttons);
        p.add(col);
        return p;
    }

    /** Shows the normal empty state, or, when no shell could be found, an error that names the missing prerequisite. */
    private void updateShellDependentUi() {
        boolean none = shells.isEmpty();
        emptyBody.removeAll();
        int w = Dialogs.widthFor(this, 0.5, 40, 70);
        if (none) {
            emptyTitle.setText("No supported shell found");
            emptyTitle.setForeground(new Color(0xb3261e));
            StringBuilder why = new StringBuilder(detector.describeRequirement());
            java.util.List<String> rej = detector.lastRejections();
            if (!rej.isEmpty()) {
                why.append("\n\nThese programs exist but were not used:");
                for (String r : rej) why.append("\n  \u2022 ").append(r);
            }
            why.append("\n\nInstall one of them, or point to a shell in Burp's settings (Integrated Terminal > Shell > Custom shell), then choose Detect shells again.");
            emptyBody.add(Dialogs.wrapped(why.toString(), w, false, this));
        } else {
            emptyTitle.setText("No terminal sessions");
            emptyTitle.setForeground(UIManager.getColor("Label.foreground"));
            emptyBody.add(Dialogs.wrapped("Open a terminal to run commands on the machine where Burp Suite is running.", w, false, this));
        }
        emptyOpen.setVisible(!none);
        emptyDetect.setVisible(none);
        for (Component c : ((JPanel) emptyOpen.getParent()).getComponents()) if ("emptySettings".equals(c.getName())) c.setVisible(none);
        if (newTerminalButton != null) {
            newTerminalButton.setEnabled(!none);
            newTerminalButton.setToolTipText(none ? "No shell found: see the message in the terminal area" : "Open a new terminal tab with the selected shell (Ctrl+Shift+T)");
        }
        if (elevatedButton != null) elevatedButton.setEnabled(!none);
        shellBox.setEnabled(!none);
        emptyBody.revalidate();
        emptyBody.getParent().revalidate();
        emptyBody.repaint();
    }

    private JPanel buildStatusBar() {
        JPanel s = new JPanel(new BorderLayout());
        s.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Color.GRAY));
        status.setBorder(BorderFactory.createEmptyBorder(3, 8, 3, 8));
        privBadge.setOpaque(true);
        privBadge.setForeground(Color.WHITE);
        privBadge.setBackground(new Color(0xb3261e));
        privBadge.setFont(privBadge.getFont().deriveFont(Font.BOLD));
        privBadge.setBorder(BorderFactory.createEmptyBorder(3, 10, 3, 10));
        privBadge.setVisible(false);
        s.add(status, BorderLayout.CENTER);
        s.add(privBadge, BorderLayout.EAST);
        return s;
    }

    private JButton button(String text, String tip, Runnable action) {
        JButton b = new JButton(text);
        b.setToolTipText(tip);
        b.setFocusable(false);
        b.getAccessibleContext().setAccessibleName(text);
        b.addActionListener(e -> action.run());
        return b;
    }

    // ---- actions -------------------------------------------------------------------------------

    private void reloadShells() {
        shells = detector.detect(config.get());
        ShellInfo selected = (ShellInfo) shellBox.getSelectedItem();
        shellBox.setModel(new DefaultComboBoxModel<>(shells.toArray(new ShellInfo[0])));
        ShellInfo pick = null;
        if (selected != null) for (ShellInfo s : shells) if (s.id().equals(selected.id())) pick = s;
        if (pick == null) pick = detector.pickDefault(config.get(), shells);
        if (pick != null) shellBox.setSelectedItem(pick);
        if (shells.isEmpty()) {
            log.error("No supported shell found. " + detector.describeRequirement()
                    + (detector.lastRejections().isEmpty() ? "" : " Rejected: " + String.join("; ", detector.lastRejections())), null);
        }
        updateShellDependentUi();
    }

    private ShellInfo selectedShell() {
        ShellInfo s = (ShellInfo) shellBox.getSelectedItem();
        if (s == null) {
            Dialogs.message(this, "No supported shell found", detector.describeRequirement()
                    + " You can also configure a custom shell in Burp's settings (Integrated Terminal).", JOptionPane.WARNING_MESSAGE);
        }
        return s;
    }

    private void newTerminal() {
        if (!manager.canCreate()) {
            Dialogs.message(this, "Too many sessions", "The maximum of " + SecurityPolicy.MAX_SESSIONS + " terminal sessions is open.",
                    JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        ShellInfo s = selectedShell();
        if (s != null) manager.create(s, false, true);
    }

    private void newElevated() {
        if (!manager.canCreate()) { newTerminal(); return; }
        ShellInfo s = selectedShell();
        if (s == null) return;
        PrivilegeManager.ElevationPlan plan = privileges.plan(s);
        switch (plan.mode()) {
            case UNAVAILABLE:
                Dialogs.message(this, "Elevation unavailable", plan.explanation(), JOptionPane.WARNING_MESSAGE);
                return;
            case ALREADY_ELEVATED:
                Dialogs.message(this, "Already elevated", plan.explanation(), JOptionPane.INFORMATION_MESSAGE);
                manager.create(s, false, true);
                return;
            default:
                break;
        }
        if (!Dialogs.confirm(this, "Confirm elevated session",
                "Open " + s.displayName() + " with administrator/root privileges?",
                plan.explanation() + "\n\nCommands in an elevated session can change or damage the whole system.",
                "Open elevated session", JOptionPane.WARNING_MESSAGE)) return;
        if (plan.mode() == PrivilegeManager.Mode.EMBEDDED_SUDO) {
            manager.create(s, true, true);
        } else {
            manager.launchExternalElevated(plan).thenAccept(code -> SwingUtilities.invokeLater(() -> {
                if (code == 0) {
                    log.info("An external elevated window was requested.");
                } else {
                    Dialogs.message(this, "Elevation not completed", "The elevated window was not opened (the UAC prompt was "
                            + "cancelled, or the launch failed).", JOptionPane.INFORMATION_MESSAGE);
                }
            }));
        }
    }

    private void restartCurrent() {
        TerminalSession s = current();
        if (s == null) return;
        if (s.isBusy() && !confirm("A program is running in this tab. Restart the shell and terminate it?", "Restart")) return;
        s.restart();
    }

    private void killCurrent() {
        TerminalSession s = current();
        if (s == null || !s.isActive()) return;
        if (!confirm("Terminate the shell and every program running in \"" + s.name() + "\"?", "Terminate")) return;
        s.terminate(left -> {
            if (left > 0) Dialogs.message(this, "Some processes survived", left + " process(es) could not be terminated. "
                    + "They may be running with higher privileges.", JOptionPane.WARNING_MESSAGE);
        });
    }

    private void exportCurrent() {
        TerminalSession s = current();
        if (s == null) return;
        if (!Dialogs.confirm(this, "Export terminal output", "Export the terminal output to a file?",
                "Terminal output may contain passwords, tokens, keys or other secrets. The exported file will be readable "
                + "by your user account only (where the operating system supports it).", "Export", JOptionPane.WARNING_MESSAGE)) return;
        JFileChooser fc = new JFileChooser();
        fc.setSelectedFile(new File("terminal-output.txt"));
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        final Path target = fc.getSelectedFile().toPath();
        boolean overwrite = false;
        if (java.nio.file.Files.exists(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            if (!Dialogs.confirm(this, "Replace file?", "Replace the existing file?", target.toString(), "Replace", JOptionPane.WARNING_MESSAGE)) return;
            overwrite = true;
        }
        final boolean replace = overwrite;
        // The supplier is captured here (on the EDT); the text itself is built and written in the background.
        ExportTask.create(s.exportTextSupplier(), target, replace, cause ->
                Dialogs.message(TerminalPanel.this, "Export failed", "The file could not be written: " + cause.getMessage(), JOptionPane.ERROR_MESSAGE)).execute();
    }

    /** Opens Burp's native settings window; falls back to a dialog hosting the same form if that is not possible. */
    private void openSettings() {
        if (settingsOpener != null) {
            try {
                settingsOpener.run();
                return;
            } catch (Throwable t) {
                log.error("Opening Burp's settings window failed; using the built-in settings dialog", t);
            }
        }
        Window w = SwingUtilities.getWindowAncestor(this);
        new SettingsDialog(w, config, () -> detector.detect(config.get())).setVisible(true);
    }

    /** Called (on the EDT) after settings were saved anywhere: refresh shells, shortcuts and open terminals. */
    private void onSettingsChanged() {
        TerminalSettings updated = config.get();
        log.setDebugEnabled(updated.debugLogging);
        reloadShells();
        reloadKeymap();
        for (TerminalSession s : manager.sessions()) s.applySettings(updated);
    }

    private boolean confirm(String message, String verb) {
        return Dialogs.confirm(this, "Confirm", message, null, verb, JOptionPane.WARNING_MESSAGE);
    }

    private void withCurrent(java.util.function.Consumer<TerminalSession> c) {
        TerminalSession s = current();
        if (s != null) c.accept(s);
    }

    private TerminalSession current() {
        Component sel = tabs.getSelectedComponent();
        return sel == null ? null : byView.get(sel);
    }

    private static String escape(String s) { return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"); }

    // ---- tab actions (header callbacks) --------------------------------------------------------

    @Override public void select(TerminalSession s) {
        int i = tabs.indexOfComponent(s.view());
        if (i >= 0) tabs.setSelectedIndex(i);
    }

    @Override public void rename(TerminalSession s) {
        Object r = JOptionPane.showInputDialog(this, "Tab name:", "Rename terminal", JOptionPane.PLAIN_MESSAGE, null, null, s.name());
        if (r != null) s.setName(r.toString());
    }

    @Override public void close(TerminalSession s) {
        if (s.isBusy() && !confirm("A program is still running in \"" + s.name() + "\". Close the tab and terminate it?", "Close tab")) return;
        manager.close(s);
    }

    @Override public void popup(TerminalSession s, Component invoker, int x, int y) {
        JPopupMenu m = new JPopupMenu();
        addItem(m, "Rename\u2026", () -> rename(s));
        addItem(m, "Session options\u2026", () -> SessionOptionsDialog.show(this, s));
        addItem(m, "Restart", () -> { select(s); restartCurrent(); });
        m.addSeparator();
        addItem(m, "Close", () -> close(s));
        m.show(invoker, x, y);
    }

    private static void addItem(JPopupMenu m, String text, Runnable r) {
        JMenuItem i = new JMenuItem(text);
        i.addActionListener(e -> r.run());
        m.add(i);
    }

    // ---- tab model -----------------------------------------------------------------------------

    private void onTabSelected() {
        if (adjusting) return;
        Component sel = tabs.getSelectedComponent();
        if (sel == plusTab) {
            adjusting = true;
            try {
                int restore = Math.min(lastRealIndex, tabs.getTabCount() - 2);
                if (restore >= 0) tabs.setSelectedIndex(restore);
            } finally { adjusting = false; }
            newTerminal();
            return;
        }
        lastRealIndex = tabs.getSelectedIndex();
        TerminalSession s = current();
        if (s != null) SwingUtilities.invokeLater(s::focusTerminal);
        updateStatus();
    }

    @Override public void sessionAdded(TerminalSession s) {
        TerminalTabComponent header = new TerminalTabComponent(s, this);
        headers.put(s, header);
        byView.put(s.view(), s);
        int index = tabs.getTabCount() - 1; // before the "+" tab
        adjusting = true;
        try {
            tabs.insertTab(s.name(), null, s.view(), null, index);
            tabs.setTabComponentAt(index, header);
        } finally { adjusting = false; }
        showCard(CARD_TABS);
        tabs.setSelectedIndex(index);
        lastRealIndex = index;
        updateStatus();
    }

    @Override public void sessionRemoved(TerminalSession s) {
        adjusting = true;
        try {
            int i = tabs.indexOfComponent(s.view());
            if (i >= 0) tabs.removeTabAt(i);
            headers.remove(s);
            byView.remove(s.view());
            int real = tabs.getTabCount() - 1;
            if (real <= 0) showCard(CARD_EMPTY);
            else tabs.setSelectedIndex(Math.min(Math.max(i, 0), real - 1));
            lastRealIndex = tabs.getSelectedIndex();
        } finally { adjusting = false; }
        updateStatus();
    }

    @Override public void sessionChanged(TerminalSession s) {
        TerminalTabComponent h = headers.get(s);
        if (h != null) h.refresh();
        if (s == current()) updateStatus();
    }

    private void showCard(String name) { ((CardLayout) center.getLayout()).show(center, name); }

    private void updateStatus() {
        TerminalSession s = current();
        if (s == null) {
            status.setText("No active terminal");
            privBadge.setVisible(false);
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append(s.shell().displayName()).append("   \u2022   ").append(s.displayDirectory()).append("   \u2022   ");
        switch (s.state()) {
            case NEW: sb.append("not started"); break;
            case STARTING: sb.append("starting\u2026"); break;
            case RUNNING: sb.append(s.isBusy() ? "running a command" : "idle").append(" (pid ").append(s.pid()).append(')'); break;
            case FAILED: sb.append("failed: ").append(s.failure()); break;
            default: sb.append("ended").append(s.exitCode() == null ? "" : " (exit " + s.exitCode() + ")"); break;
        }
        if (s.isScrollbackLimited()) sb.append("   \u2022   scrollback limited to ").append(String.format("%,d", s.scrollbackLines()))
                .append(" lines (shared memory budget)");
        status.setText(sb.toString());
        PrivilegeLevel p = s.privilege();
        privBadge.setVisible(p.isElevated());
        privBadge.setText(p == PrivilegeLevel.ELEVATED_VERIFIED ? "ELEVATED" : "ELEVATED (requested)");
    }

    // ---- keyboard shortcuts --------------------------------------------------------------------

    private void reloadKeymap() {
        Map<String, KeyStroke> m = new HashMap<>();
        for (Map.Entry<String, String> e : config.get().shortcuts.entrySet()) {
            KeyStroke ks = KeyStroke.getKeyStroke(e.getValue());
            if (ks != null) m.put(e.getKey(), ks);
        }
        keymap = m;
    }

    @Override public void addNotify() {
        super.addNotify();
        if (dispatcher == null) {
            dispatcher = this::dispatch;
            KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(dispatcher);
        }
    }

    @Override public void removeNotify() {
        if (dispatcher != null) {
            KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(dispatcher);
            dispatcher = null;
        }
        super.removeNotify();
    }

    /** Releases the global key dispatcher (called on extension unload). */
    public void dispose() {
        config.removeListener(configListener);
        removeNotify();
    }

    private boolean dispatch(KeyEvent e) {
        if (e.getID() != KeyEvent.KEY_PRESSED || !isShowing()) return false;
        Component owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        if (owner == null || !SwingUtilities.isDescendingFrom(owner, this)) return false;
        KeyStroke pressed = KeyStroke.getKeyStrokeForEvent(e);
        for (Map.Entry<String, KeyStroke> en : keymap.entrySet()) {
            if (en.getValue().equals(pressed)) {
                run(en.getKey());
                e.consume();
                return true;
            }
        }
        return false;
    }

    private void run(String action) {
        switch (action) {
            case TerminalSettings.A_NEW_TAB: newTerminal(); break;
            case TerminalSettings.A_CLOSE_TAB: withCurrent(this::close); break;
            case TerminalSettings.A_NEXT_TAB: moveSelection(1); break;
            case TerminalSettings.A_PREV_TAB: moveSelection(-1); break;
            case TerminalSettings.A_RENAME: withCurrent(this::rename); break;
            case TerminalSettings.A_CLEAR: withCurrent(TerminalSession::clear); break;
            case TerminalSettings.A_SEARCH: withCurrent(TerminalSession::showSearch); break;
            default: break;
        }
    }

    private void moveSelection(int delta) {
        int real = tabs.getTabCount() - 1;
        if (real <= 0) return;
        int i = tabs.getSelectedIndex();
        tabs.setSelectedIndex(((i + delta) % real + real) % real);
    }

}
