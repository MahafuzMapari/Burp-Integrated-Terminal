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
import com.integratedterminal.ui.SettingsForm;
import com.integratedterminal.ui.TerminalPanel;
import com.integratedterminal.ui.TerminalSettingsPanel;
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
    private volatile LoggingManager log;

    @Override
    public void initialize(MontoyaApi api) {
        api.extension().setName("Integrated Terminal");
        LoggingManager log = new LoggingManager(api.logging());
        this.log = log;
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

        ShellDetector detector = new ShellDetector();
        AtomicReference<TerminalPanel> ref = new AtomicReference<>();
        AtomicReference<SettingsForm> formRef = new AtomicReference<>();
        try {
            onEdt(() -> formRef.set(new SettingsForm(config, () -> detector.detect(config.get()))));
        } catch (InvocationTargetException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            log.error("Could not build the settings form", e);
        }

        // Integrate the configuration into Burp's native settings window. If that API is unavailable the terminal
        // falls back to its own settings dialog, so a failure here must never stop the extension from loading.
        Runnable settingsOpener = null;
        if (formRef.get() != null) {
            try {
                api.userInterface().registerSettingsPanel(new TerminalSettingsPanel(formRef.get()));
                settingsOpener = () -> api.userInterface().openSettingsWindow();
            } catch (Throwable t) {
                log.error("Could not register the settings panel with Burp; the built-in settings dialog will be used", t);
            }
        }

        final Runnable opener = settingsOpener;
        try {
            onEdt(() -> {
                TerminalPanel p = new TerminalPanel(tabManager, privileges, config, detector, log, opener);
                api.userInterface().applyThemeToComponent(p);
                p.createDefaultTab();
                ref.set(p);
            });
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

    private static void onEdt(Runnable r) throws InvocationTargetException, InterruptedException {
        if (SwingUtilities.isEventDispatchThread()) r.run(); else SwingUtilities.invokeAndWait(r);
    }

    private void shutdown() {
        final LoggingManager l = log != null ? log : new LoggingManager(null);
        Runnable r = () -> com.integratedterminal.utils.Unloader.runAll(l, java.util.List.of(
                new com.integratedterminal.utils.Unloader.Step("release keyboard dispatcher", () -> { TerminalPanel p = panel; if (p != null) p.dispose(); }),
                new com.integratedterminal.utils.Unloader.Step("close sessions and stop processes", () -> { TerminalTabManager m = manager; if (m != null) m.shutdown(); })));
        if (SwingUtilities.isEventDispatchThread()) {
            r.run();
        } else {
            try {
                SwingUtilities.invokeAndWait(r);
            } catch (InvocationTargetException e) {
                l.error("Unloading failed", e.getCause() != null ? e.getCause() : e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                l.error("Unloading was interrupted", e);
            }
        }
    }
}
