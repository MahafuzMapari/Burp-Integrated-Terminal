package com.integratedterminal;

import com.integratedterminal.config.ConfigurationManager;
import com.integratedterminal.config.TerminalSettings;
import com.integratedterminal.privilege.PrivilegeManager;
import com.integratedterminal.process.ProcessManager;
import com.integratedterminal.shell.ShellDetector;
import com.integratedterminal.shell.ShellInfo;
import com.integratedterminal.terminal.SessionServices;
import com.integratedterminal.terminal.TerminalSession;
import com.integratedterminal.terminal.TerminalTabManager;
import com.integratedterminal.theme.ThemeManager;
import com.integratedterminal.ui.TerminalPanel;
import com.integratedterminal.utils.LoggingManager;

import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Resource-usage measurements (Linux, Xvfb). Prints a table; makes no pass/fail claims except leak checks. */
public final class PerfTest {
    static final com.sun.management.OperatingSystemMXBean OS = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
    static final LoggingManager LOG = new LoggingManager(null);
    static final List<String> OUT = new ArrayList<>();

    static void row(String s) { OUT.add(s); System.out.println(s); }

    static double cpuPercentOverMs(long ms) throws Exception {
        long c0 = OS.getProcessCpuTime(), t0 = System.nanoTime();
        Thread.sleep(ms);
        return 100.0 * (OS.getProcessCpuTime() - c0) / (System.nanoTime() - t0);
    }

    static long heapMb() throws Exception {
        for (int i = 0; i < 3; i++) { System.gc(); Thread.sleep(150); }
        Runtime r = Runtime.getRuntime();
        return (r.totalMemory() - r.freeMemory()) >> 20;
    }

    static int threads() { return ManagementFactory.getThreadMXBean().getThreadCount(); }

    static int fds() throws Exception { try (var s = Files.list(Path.of("/proc/self/fd"))) { return (int) s.count(); } }

    static long childCount() { return ProcessHandle.current().descendants().count(); }

    /** Test-only: write to a session's PTY by reflection (the product deliberately has no such API). */
    static void send(TerminalSession s, String text) throws Exception {
        Field f = TerminalSession.class.getDeclaredField("process");
        f.setAccessible(true);
        com.pty4j.PtyProcess p = (com.pty4j.PtyProcess) f.get(s);
        OutputStream o = p.getOutputStream();
        o.write(text.getBytes()); o.flush();
    }

    static final class EdtProbe {
        final List<Long> delaysUs = new CopyOnWriteArrayList<>();
        final AtomicBoolean run = new AtomicBoolean(true);
        Thread t;
        void start() {
            t = new Thread(() -> {
                while (run.get()) {
                    final long posted = System.nanoTime();
                    SwingUtilities.invokeLater(() -> delaysUs.add((System.nanoTime() - posted) / 1000));
                    try { Thread.sleep(20); } catch (InterruptedException e) { return; }
                }
            }, "edt-probe");
            t.setDaemon(true); t.start();
        }
        long maxUs() { long m = 0; for (long d : delaysUs) m = Math.max(m, d); return m; }

        String stop() throws Exception {
            run.set(false); t.join(); Thread.sleep(300);
            List<Long> d = new ArrayList<>(delaysUs); Collections.sort(d);
            if (d.isEmpty()) return "no samples";
            return String.format("p50=%.1fms p99=%.1fms max=%.1fms (n=%d)", d.get(d.size() / 2) / 1000.0, d.get((int) (d.size() * 0.99)) / 1000.0, d.get(d.size() - 1) / 1000.0, d.size());
        }
    }

    public static void main(String[] a) throws Exception {
        TerminalSettings st = new TerminalSettings();
        ConfigurationManager cfg = new ConfigurationManager(null);
        cfg.save(st);
        SessionServices svc = new SessionServices(new ProcessManager(LOG), new PrivilegeManager(), new ThemeManager(() -> true), cfg, LOG,
                Executors.newScheduledThreadPool(2, r -> { Thread t = new Thread(r, "IT-scheduler-perf"); t.setDaemon(true); return t; }));
        TerminalTabManager mgr = new TerminalTabManager(svc);
        ShellInfo sh = new ShellDetector().detect(st).stream().filter(x -> x.id().equals("bash")).findFirst().orElse(new ShellDetector().detect(st).get(0));
        TerminalPanel[] panel = new TerminalPanel[1]; JFrame[] frame = new JFrame[1]; javax.swing.JTabbedPane[] outer = new javax.swing.JTabbedPane[1];
        long t0 = System.nanoTime();
        SwingUtilities.invokeAndWait(() -> {
            panel[0] = new TerminalPanel(mgr, new PrivilegeManager(), cfg, new ShellDetector(), LOG);
            panel[0].createDefaultTab();
            outer[0] = new javax.swing.JTabbedPane();
            outer[0].addTab("Integrated Terminal", panel[0]);
            outer[0].addTab("Proxy (other Burp tab)", new javax.swing.JLabel("another Burp tab"));
            frame[0] = new JFrame("perf"); frame[0].add(outer[0]); frame[0].setSize(1200, 700); frame[0].setVisible(true);
        });
        long buildMs = (System.nanoTime() - t0) / 1_000_000;
        Thread.sleep(2000);

        row("## Idle cost (JVM with UI loaded; shells idle at a prompt; each measurement = 15 s)");
        row("| Open started tabs | Process CPU (% of ONE core) | Heap after GC (MB) | JVM threads | Open fds |");
        row("|---|---|---|---|---|");
        row(String.format("| 0 (default tab not started) | %.2f | %d | %d | %d |", cpuPercentOverMs(15000), heapMb(), threads(), fds()));
        int started = 0;
        for (int target : new int[] {1, 4, 8, 16}) {
            final int need = target - started;
            SwingUtilities.invokeAndWait(() -> {
                if (mgr.sessions().get(0).state() == TerminalSession.State.NEW) mgr.sessions().get(0).start();
                for (int i = 0; i < need - (mgr.sessions().get(0).state() == TerminalSession.State.NEW ? 0 : 0); i++) {
                    if (mgr.canCreate() && mgr.sessions().size() < target) mgr.create(sh, false, true);
                }
            });
            started = target;
            Thread.sleep(4000);
            row(String.format("| %d | %.2f | %d | %d | %d |", target, cpuPercentOverMs(15000), heapMb(), threads(), fds()));
        }
        int running = 0; for (TerminalSession s : mgr.sessions()) if (s.state() == TerminalSession.State.RUNNING) running++;
        row("(running sessions at the 16-tab measurement: " + running + ")");
        SwingUtilities.invokeAndWait(() -> outer[0].setSelectedIndex(1));
        Thread.sleep(4000);
        row(String.format("| 16 tabs open, but user is on ANOTHER Burp tab | %.2f | %d | %d | %d |", cpuPercentOverMs(15000), heapMb(), threads(), fds()));
        SwingUtilities.invokeAndWait(() -> outer[0].setSelectedIndex(0));
        Thread.sleep(2000);

        // ---- load: 4 tabs flooding, 1 visible
        row("\n## Heavy output: 4 tabs run `yes` continuously for 20 s (only the selected tab is visible)");
        List<TerminalSession> ss = mgr.sessions();
        EdtProbe idleProbe = new EdtProbe(); idleProbe.start(); Thread.sleep(5000);
        row("UI-thread (EDT) responsiveness while idle: " + idleProbe.stop());
        EdtProbe probe = new EdtProbe(); probe.start();
        for (int i = 0; i < 4; i++) send(ss.get(i), "yes 0123456789abcdef0123456789abcdef0123456789abcdef\n");
        Thread.sleep(3000);
        double cpuFlood = cpuPercentOverMs(17000);
        String edt = probe.stop();
        for (int i = 0; i < 4; i++) send(ss.get(i), "\u0003");
        row("Process CPU while flooding: " + String.format("%.1f%% of one core", cpuFlood));
        row("UI-thread (EDT) responsiveness while flooding: " + edt);
        Thread.sleep(3000);
        row("CPU 6 s after stopping the floods: " + String.format("%.2f%%", cpuPercentOverMs(6000)));

        // ---- poller cost on a busy system
        row("\n## Status-poller cost (runs once per second per started tab)");
        List<Process> dummies = new ArrayList<>();
        for (int i = 0; i < 400; i++) dummies.add(new ProcessBuilder("sleep", "900").start());
        Thread.sleep(500);
        long allProcs = ProcessHandle.allProcesses().count();
        com.pty4j.PtyProcess any = null;
        Field pf = TerminalSession.class.getDeclaredField("process"); pf.setAccessible(true);
        for (TerminalSession s : ss) { Object p = pf.get(s); if (p != null) { any = (com.pty4j.PtyProcess) p; break; } }
        ProcessManager pm = svc.processes();
        long ns = 0; int n = 300;
        for (int i = 0; i < n; i++) { long s0 = System.nanoTime(); pm.hasChildProcesses(any); ns += System.nanoTime() - s0; }
        row(String.format("hasChildProcesses() with %d processes on the machine: %.2f ms per call (x %d tabs per second at 16 tabs = %.1f ms/s)", allProcs, ns / 1e6 / n, 16, 16 * ns / 1e6 / n));
        dummies.forEach(Process::destroyForcibly);

        // ---- shutdown
        row("\n## Shutdown with 16 running tabs");
        long s0 = System.nanoTime();
        SwingUtilities.invokeAndWait(() -> { panel[0].dispose(); mgr.shutdown(); frame[0].dispose(); });
        row(String.format("mgr.shutdown(): %d ms; shells left: %d", (System.nanoTime() - s0) / 1_000_000, ProcessHandle.current().descendants().filter(ProcessHandle::isAlive).count()));
        row(String.format("Panel + tab-manager construction (EDT, includes shell detection): %d ms", buildMs));
        System.exit(0);
    }
}
