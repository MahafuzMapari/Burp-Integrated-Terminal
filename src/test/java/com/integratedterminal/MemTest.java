package com.integratedterminal;

import com.integratedterminal.config.ConfigurationManager;
import com.integratedterminal.config.TerminalSettings;
import com.integratedterminal.privilege.PrivilegeManager;
import com.integratedterminal.process.ProcessManager;
import com.integratedterminal.shell.ShellDetector;
import com.integratedterminal.shell.ShellInfo;
import com.integratedterminal.terminal.SessionServices;
import com.integratedterminal.terminal.TerminalSession;
import com.integratedterminal.theme.ThemeManager;
import com.integratedterminal.utils.LoggingManager;

import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import java.util.concurrent.Executors;

/** Memory and leak measurements. Linux + Xvfb. */
public final class MemTest {
    static SessionServices services(int scrollback) {
        TerminalSettings st = new TerminalSettings(); st.scrollback = scrollback;
        ConfigurationManager cfg = new ConfigurationManager(null); cfg.save(st);
        LoggingManager log = new LoggingManager(null);
        return new SessionServices(new ProcessManager(log), new PrivilegeManager(), new ThemeManager(() -> true), cfg, log,
                Executors.newScheduledThreadPool(2, r -> { Thread t = new Thread(r, "IT-scheduler-mem"); t.setDaemon(true); return t; }));
    }

    static ShellInfo bash() { return new ShellDetector().detect(new TerminalSettings()).stream().filter(x -> x.id().equals("bash")).findFirst().get(); }

    public static void main(String[] args) throws Exception {
        String mode = args.length > 0 ? args[0] : "churn";
        if (!mode.equals("churn")) {
        int sb = Integer.parseInt(mode);
        {
            SessionServices svc = services(sb);
            TerminalSession[] h = new TerminalSession[1]; JFrame[] f = new JFrame[1];
            SwingUtilities.invokeAndWait(() -> { h[0] = new TerminalSession(svc, bash(), false, "m"); f[0] = new JFrame("m"); f[0].add(h[0].view()); f[0].setSize(1300, 700); f[0].setVisible(true); h[0].start(); });
            long end = System.currentTimeMillis() + 8000; while (h[0].state() != TerminalSession.State.RUNNING && System.currentTimeMillis() < end) Thread.sleep(100);
            Thread.sleep(1000);
            long before = PerfTest.heapMb();
            PerfTest.send(h[0], "yes 0123456789abcdef0123456789abcdef0123456789abcdef0123456789ab | head -c 60000000; echo flood_$((1+1))_done\n");
            long t0 = System.currentTimeMillis();
            while (!SelfTest.waitText(h[0], "flood_2_done", 1, 1000) && System.currentTimeMillis() - t0 < 180_000) { }
            long after = PerfTest.heapMb();
            System.out.printf("| %,d | %d | %d | %d | %,d |%n", sb, before, after, after - before, ((after - before) << 20) / Math.max(1, Math.min(sb, 2_000_000)));
            SwingUtilities.invokeAndWait(() -> { h[0].close(); f[0].dispose(); });
            svc.processes().shutdown(); svc.scheduler().shutdownNow();
            Thread.sleep(500);
        }
        System.exit(0);
        }

        System.out.println("\n## Open/close churn: 40 cycles of create tab, start shell, close tab");
        SessionServices svc = services(10_000);
        JFrame[] f = new JFrame[1];
        SwingUtilities.invokeAndWait(() -> { f[0] = new JFrame("c"); f[0].setSize(900, 500); f[0].setVisible(true); });
        // warm up once so one-time class loading / thread creation is not counted as a leak
        for (int i = 0; i < 3; i++) cycle(svc, f[0]);
        long heap0 = PerfTest.heapMb(); int thr0 = PerfTest.threads(); int fd0 = PerfTest.fds(); long ch0 = PerfTest.childCount();
        for (int i = 0; i < 40; i++) cycle(svc, f[0]);
        Thread.sleep(2500);
        long heap1 = PerfTest.heapMb(); int thr1 = PerfTest.threads(); int fd1 = PerfTest.fds(); long ch1 = PerfTest.childCount();
        System.out.println("| Metric | Before | After 40 cycles |\n|---|---|---|");
        System.out.printf("| Heap after GC (MB) | %d | %d |%n| JVM threads | %d | %d |%n| Open file descriptors | %d | %d |%n| Child processes | %d | %d |%n", heap0, heap1, thr0, thr1, fd0, fd1, ch0, ch1);
        boolean ok = heap1 - heap0 < 15 && thr1 - thr0 <= 2 && fd1 - fd0 <= 3 && ch1 == ch0;
        System.out.println(ok ? "[PASS] no measurable leak (heap +<15 MB, threads +<=2, fds +<=3, no stray processes)" : "[FAIL] possible leak");
        System.exit(ok ? 0 : 1);
    }

    static void cycle(SessionServices svc, JFrame f) throws Exception {
        TerminalSession[] h = new TerminalSession[1];
        SwingUtilities.invokeAndWait(() -> { h[0] = new TerminalSession(svc, bash(), false, "c"); f.add(h[0].view()); f.revalidate(); h[0].start(); });
        long end = System.currentTimeMillis() + 8000; while (h[0].state() != TerminalSession.State.RUNNING && System.currentTimeMillis() < end) Thread.sleep(20);
        Thread.sleep(150);
        SwingUtilities.invokeAndWait(() -> { f.remove(h[0].view()); h[0].close(); f.revalidate(); });
        Thread.sleep(120);
    }
}
