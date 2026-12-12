package com.integratedterminal;

import burp.api.montoya.BurpExtension;
import burp.api.montoya.MontoyaApi;
import burp.api.montoya.ui.Theme;
import com.integratedterminal.config.ConfigurationManager;
import com.integratedterminal.privilege.PrivilegeManager;
import com.integratedterminal.process.ProcessManager;
import com.integratedterminal.shell.ShellDetector;
import com.integratedterminal.terminal.SessionServices;
import com.integratedterminal.terminal.TerminalTabManager;
import com.integratedterminal.theme.ThemeManager;
import com.integratedterminal.ui.TerminalPanel;
import com.integratedterminal.utils.LoggingManager;

import javax.swing.SwingUtilities;
import java.lang.reflect.InvocationTargetException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Burp entry point. Registering the tab and wiring services is all this class does on load: it never
 * launches a process, opens a socket or reads Burp traffic. Shells start only when the user asks.
 */
public final class IntegratedTerminalExtension implements BurpExtension {
    private volatile TerminalTabManager manager;
    private volatile TerminalPanel panel;

    @Override
    public void initialize(MontoyaApi api) {
        api.extension().setName("Integrated Terminal");
        LoggingManager log = new LoggingManager(api.logging());
        ConfigurationManager config = new ConfigurationManager(api.persistence().preferences());
        log.setDebugEnabled(config.get().debugLogging);

        ThemeManager themes = new ThemeManager(() -> api.userInterface().currentTheme() == Theme.DARK);
        ProcessManager processes = new ProcessManager(log);
        AtomicInteger n = new AtomicInteger();
        ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2, r -> {
            Thread t = new Thread(r, "IT-scheduler-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        PrivilegeManager privileges = new PrivilegeManager();
        SessionServices services = new SessionServices(processes, privileges, themes, config, log, scheduler);
        TerminalTabManager tabManager = new TerminalTabManager(services);
        this.manager = tabManager;

        AtomicReference<TerminalPanel> ref = new AtomicReference<>();
        try {
            Runnable build = () -> {
                TerminalPanel p = new TerminalPanel(tabManager, privileges, config, new ShellDetector(), log);
                api.userInterface().applyThemeToComponent(p);
                p.createDefaultTab();
                ref.set(p);
            };
            if (SwingUtilities.isEventDispatchThread()) build.run(); else SwingUtilities.invokeAndWait(build);
        } catch (InvocationTargetException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            log.error("Could not build the terminal UI", e);
            processes.shutdown();
            scheduler.shutdownNow();
            return;
        }
        this.panel = ref.get();
        api.userInterface().registerSuiteTab("Integrated Terminal", panel);
        api.extension().registerUnloadingHandler(this::shutdown);
        log.info("Loaded. No shell is started until you press Start session or New terminal.");
    }

    private void shutdown() {
        Runnable r = () -> {
            TerminalPanel p = panel;
            if (p != null) p.dispose();
            TerminalTabManager m = manager;
            if (m != null) m.shutdown();
        };
        if (SwingUtilities.isEventDispatchThread()) {
            r.run();
        } else {
            try { SwingUtilities.invokeAndWait(r); }
            catch (InvocationTargetException e) { /* best effort during unload */ }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
    }
}
