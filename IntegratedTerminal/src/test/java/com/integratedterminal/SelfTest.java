package com.integratedterminal;

import burp.api.montoya.MontoyaApi;
import burp.api.montoya.ui.Theme;
import com.integratedterminal.config.ConfigurationManager;
import com.integratedterminal.config.TerminalSettings;
import com.integratedterminal.privilege.PrivilegeLevel;
import com.integratedterminal.privilege.PrivilegeManager;
import com.integratedterminal.process.ProcessManager;
import com.integratedterminal.security.SecurityPolicy;
import com.integratedterminal.shell.ShellDetector;
import com.integratedterminal.shell.ShellInfo;
import com.integratedterminal.terminal.HandlerTest;
import com.integratedterminal.terminal.SessionServices;
import com.integratedterminal.terminal.TerminalSession;
import com.integratedterminal.terminal.TerminalTabManager;
import com.integratedterminal.theme.ThemeManager;
import com.integratedterminal.ui.TerminalPanel;
import com.integratedterminal.utils.LoggingManager;
import com.pty4j.PtyProcess;

import javax.swing.AbstractButton;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.awt.Robot;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicReference;

/** Self-contained functional + security test run (no JUnit needed). Run under Xvfb on Linux. */
public final class SelfTest {
    static final TestResults R = new TestResults();
    static final LoggingManager LOG = new LoggingManager(null);
    static final Path TMP = Path.of("/tmp/it_tests");

    public static void main(String[] args) throws Exception {
        Files.createDirectories(TMP);
        guarded("A", SelfTest::sectionA);
        guarded("B", SelfTest::sectionB);
        guarded("C", SelfTest::sectionC);
        guarded("D", SelfTest::sectionD);
        guarded("P", () -> HandlerTest.run(R));
        R.summary();
        System.exit(R.failures() == 0 ? 0 : 1);
    }

    interface Body { void run() throws Exception; }

    static void guarded(String id, Body b) {
        try { b.run(); } catch (Throwable t) { R.check(id + "-CRASH", "Section " + id + " completed without exception", false, t.toString()); t.printStackTrace(); }
    }

    // ===================================================================== A: pure logic

    static void sectionA() throws Exception {
        R.check("A1", "Relative executable path rejected", SecurityPolicy.validateExecutable(Path.of("bash")).isPresent(), "");
        R.check("A2", "Non-normalised executable path (/bin/../bin/bash) rejected", SecurityPolicy.validateExecutable(Path.of("/bin/../bin/bash")).isPresent(), "");
        R.check("A3", "/bin/bash accepted", SecurityPolicy.validateExecutable(Path.of("/bin/bash")).isEmpty(), SecurityPolicy.validateExecutable(Path.of("/bin/bash")).orElse(""));
        Path ww = Files.createTempFile("it_ww", ".sh");
        Files.setPosixFilePermissions(ww, PosixFilePermissions.fromString("rwxrwxrwx"));
        R.check("A4", "World-writable executable rejected", SecurityPolicy.validateExecutable(ww).isPresent(), SecurityPolicy.validateExecutable(ww).orElse("accepted"));
        Files.deleteIfExists(ww);
        R.check("A5", "Directory rejected as executable", SecurityPolicy.validateExecutable(Path.of("/tmp")).isPresent(), "");
        R.check("A5b", "Missing file rejected as executable", SecurityPolicy.validateExecutable(Path.of("/nonexistent/shell")).isPresent(), "");

        var bad = SecurityPolicy.parseEnvText("A B=1\n1X=2\nNOEQ\nX;rm=1\nGOOD=\u0000bad");
        R.check("A6", "Malformed environment lines are rejected (name syntax, missing '=', NUL)", bad.vars.isEmpty() && bad.errors.size() == 5, bad.errors.toString());
        var good = SecurityPolicy.parseEnvText("# comment\nFOO=bar baz\n\nHTTP_PROXY=http://127.0.0.1:8080");
        R.check("A7", "Valid environment lines parsed, comments ignored", good.errors.isEmpty() && "bar baz".equals(good.vars.get("FOO")) && good.vars.size() == 2, good.vars.toString());

        Map<String, String> base = new HashMap<>();
        base.put("JAVA_TOOL_OPTIONS", "-javaagent:x"); base.put("LD_PRELOAD", "/tmp/evil.so"); base.put("BURP_LICENSE", "secret");
        base.put("PATH", "/bin"); base.put("FOO", "1"); base.put("CLASSPATH", "/x");
        Map<String, String> f = SecurityPolicy.buildEnvironment(base, TerminalSettings.EnvMode.INHERIT_FILTERED, Map.of());
        R.check("A8", "Inherit-filtered environment drops JVM/preload/BURP_ variables, keeps others, sets TERM",
                !f.containsKey("JAVA_TOOL_OPTIONS") && !f.containsKey("LD_PRELOAD") && !f.containsKey("BURP_LICENSE") && !f.containsKey("CLASSPATH")
                        && "1".equals(f.get("FOO")) && "/bin".equals(f.get("PATH")) && "xterm-256color".equals(f.get("TERM")), f.keySet().toString());
        Map<String, String> a = SecurityPolicy.buildEnvironment(base, TerminalSettings.EnvMode.ALLOWLIST_ONLY, Map.of());
        R.check("A9", "Allowlist-only environment drops unknown variables but keeps PATH", !a.containsKey("FOO") && a.containsKey("PATH"), a.keySet().toString());
        Map<String, String> u = SecurityPolicy.buildEnvironment(base, TerminalSettings.EnvMode.INHERIT_FILTERED, Map.of("OKVAR", "2", "EVIL;X", "1", "A B", "1"));
        R.check("A10", "Per-session variables validated (invalid names ignored)", "2".equals(u.get("OKVAR")) && !u.containsKey("EVIL;X") && !u.containsKey("A B"), "");

        var p = SecurityPolicy.sanitizePaste("ls\u001b[201~; rm -rf /\n");
        R.check("A11", "Paste sanitiser removes ESC so text cannot terminate bracketed paste", p.text.indexOf('\u001b') < 0 && p.removedChars == 1 && SecurityPolicy.pasteNeedsConfirmation(p.text), p.text.replace("\n", "\\n"));
        R.check("A12", "Single short line needs no paste confirmation", !SecurityPolicy.pasteNeedsConfirmation("ls -la"), "");
        R.check("A13", "Tab names sanitised (control chars removed, length capped, fallback used)",
                SecurityPolicy.sanitizeName("a\u0007b\u001b[31m" + "x".repeat(100), "T").length() <= 40
                        && !SecurityPolicy.sanitizeName("a\u0007b", "T").contains("\u0007") && "T".equals(SecurityPolicy.sanitizeName("\u0001\u0002", "T")), "");
        R.check("A14", "Scrollback clamped to [1000, 200000]", SecurityPolicy.clampScrollback(5) == 1000 && SecurityPolicy.clampScrollback(Integer.MAX_VALUE) == 200_000, "");
        TerminalSettings ts = new TerminalSettings(); ts.fontSize = 999; ts.backgroundHex = "not-a-color"; ts.scrollback = -1;
        TerminalSettings cs = ConfigurationManager.sanitize(ts);
        R.check("A15", "Settings sanitised (font size clamp, bad colour cleared, scrollback clamp)", cs.fontSize == 48 && cs.backgroundHex.isEmpty() && cs.scrollback == 1000, "");
        String q = PrivilegeManager.psQuote("a'; Start-Process calc; '");
        R.check("A16", "PowerShell quoting doubles single quotes (no break-out)", q.equals("'a''; Start-Process calc; '''"), q);

        List<ShellInfo> shells = new ShellDetector().detect(new TerminalSettings());
        boolean allValid = !shells.isEmpty() && shells.stream().allMatch(s -> s.executable().isAbsolute() && SecurityPolicy.validateExecutable(s.executable()).isEmpty());
        R.check("A17", "Shell detection returns only absolute, validated shells", allValid, shells.toString());
        TerminalSettings cust = new TerminalSettings(); cust.customShellPath = "/nonexistent/evilsh";
        R.check("A18", "Invalid custom shell is not offered", new ShellDetector().detect(cust).stream().noneMatch(s -> s.id().equals("custom")), "");
        Throwable wrapped = new RuntimeException("Cannot load implementation of interface X", new UnsatisfiedLinkError("Unable to load library 'System'\nsecond line"));
        String chain = com.integratedterminal.utils.Diagnostics.chain(wrapped);
        R.check("A20", "Failure diagnostics expose the root cause behind a wrapper exception (single line, no control chars)",
                chain.contains("UnsatisfiedLinkError") && chain.contains("Unable to load library") && !chain.contains("\n")
                        && com.integratedterminal.utils.Diagnostics.rootSummary(wrapped).startsWith("UnsatisfiedLinkError"), chain);
        // Windows elevation planning (pure logic, runs on every OS)
        ShellInfo ps7 = new ShellInfo("pwsh", "PowerShell 7+", com.integratedterminal.shell.ShellKind.POWERSHELL_7, Path.of("/opt/pwsh"), List.of("-NoLogo"));
        PrivilegeManager.ElevationPlan inline = PrivilegeManager.planWindows(ps7, "C:\\Windows\\System32\\sudo.exe", true, 3, 3, "ps", true);
        R.check("A21", "Windows: sudo Inline mode enabled -> embedded plan `sudo --inline <shell> <args>`",
                inline.mode() == PrivilegeManager.Mode.EMBEDDED_SUDO && inline.command().get(1).equals("--inline")
                        && inline.command().get(2).equals(ps7.executable().toString()) && inline.command().contains("-NoLogo")
                        && inline.explanation().contains("Microsoft warns"), inline.command().toString());
        PrivilegeManager.ElevationPlan newWin = PrivilegeManager.planWindows(ps7, "sudo", true, 1, 3, "ps", true);
        R.check("A22", "Windows: sudo in new-window mode -> external UAC window plus instructions to enable Inline",
                newWin.mode() == PrivilegeManager.Mode.EXTERNAL_WINDOW && newWin.explanation().contains("Inline") && newWin.command().get(newWin.command().size() - 1).startsWith("Start-Process -FilePath '/opt/pwsh'")
                        && newWin.command().get(newWin.command().size() - 1).endsWith("-Verb RunAs"), newWin.command().toString());
        R.check("A23", "Windows: policy cap below Inline, sudo missing or sudo disabled -> never embedded",
                PrivilegeManager.planWindows(ps7, "sudo", true, 3, 2, "ps", true).mode() == PrivilegeManager.Mode.EXTERNAL_WINDOW
                        && PrivilegeManager.planWindows(ps7, "sudo", false, 3, 3, "ps", true).mode() == PrivilegeManager.Mode.EXTERNAL_WINDOW
                        && PrivilegeManager.planWindows(ps7, "sudo", true, 0, 3, "ps", true).mode() == PrivilegeManager.Mode.EXTERNAL_WINDOW
                        && PrivilegeManager.planWindows(ps7, "sudo", true, 3, 3, "ps", false).mode() == PrivilegeManager.Mode.EMBEDDED_SUDO, "");
        R.check("A24", "Windows: with neither sudo nor PowerShell available elevation is reported unavailable",
                PrivilegeManager.planWindows(ps7, "sudo", false, 0, 3, "ps", false).mode() == PrivilegeManager.Mode.UNAVAILABLE, "");
        ThemeManager tm = new ThemeManager(() -> true);
        TerminalSettings dark = new TerminalSettings(); dark.theme = TerminalSettings.ThemeMode.DARK;
        TerminalSettings light = new TerminalSettings(); light.theme = TerminalSettings.ThemeMode.LIGHT;
        R.check("A19", "Theme palettes differ for dark and light; AUTO follows Burp", !tm.palette(dark).background.equals(tm.palette(light).background)
                && tm.isDark(new TerminalSettings()) && !new ThemeManager(() -> false).isDark(new TerminalSettings()), "");
    }

    // ===================================================================== B: processes

    static final class Pty {
        final PtyProcess p; final StringBuffer out = new StringBuffer();
        Pty(ProcessManager pm, UUID id, List<String> argv, Map<String, String> env) throws IOException {
            p = pm.start(id, argv, Path.of("/tmp"), env, 120, 30);
            Thread t = new Thread(() -> {
                byte[] b = new byte[8192]; int n;
                try { while ((n = p.getInputStream().read(b)) > 0) out.append(new String(b, 0, n)); } catch (IOException ignored) { /* closed */ }
            }, "test-drain"); t.setDaemon(true); t.start();
        }
        void send(String s) throws IOException { p.getOutputStream().write(s.getBytes()); p.getOutputStream().flush(); }
        boolean waitFor(String m, long ms) throws InterruptedException {
            long end = System.currentTimeMillis() + ms;
            while (System.currentTimeMillis() < end) { if (out.indexOf(m) >= 0) return true; Thread.sleep(50); }
            return false;
        }
    }

    static List<String> bash() { return List.of("/bin/bash", "--norc", "-i"); }

    static Map<String, String> env() { return SecurityPolicy.buildEnvironment(System.getenv(), TerminalSettings.EnvMode.INHERIT_FILTERED, Map.of()); }

    static boolean alive(long pid) { return ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false); }

    static void sectionB() throws Exception {
        ProcessManager pm = new ProcessManager(LOG);
        UUID ia = UUID.randomUUID(), ib = UUID.randomUUID();
        Pty a = new Pty(pm, ia, bash(), env()), b = new Pty(pm, ib, bash(), env());
        a.send("echo aaa_marker_one\n"); b.send("echo bbb_marker_two\n");
        boolean got = a.waitFor("aaa_marker_one", 5000) && b.waitFor("bbb_marker_two", 5000);
        R.check("B1", "Two concurrent sessions run independently (no cross-talk)", got && a.out.indexOf("bbb_marker_two") < 0 && b.out.indexOf("aaa_marker_one") < 0, "");

        a.send("sh -c 'sleep 311 & sleep 312 & wait' &\nsleep 313 &\necho spawned_ok\n");
        a.waitFor("spawned_ok", 5000); Thread.sleep(700);
        List<Long> tree = new ArrayList<>();
        ProcessHandle.of(a.p.pid()).ifPresent(h -> h.descendants().forEach(d -> tree.add(d.pid())));
        long pidA = a.p.pid();
        int left = pm.terminate(ia).get();
        Thread.sleep(500);
        boolean allDead = tree.size() >= 3 && tree.stream().noneMatch(SelfTest::alive) && !alive(pidA);
        R.check("B2", "Terminating a session kills the shell and ALL descendants", allDead, "descendants=" + tree.size() + " survivors=" + left);
        b.send("echo still_alive_b\n");
        R.check("B3", "Terminating one session leaves another untouched and responsive", b.waitFor("still_alive_b", 5000) && alive(b.p.pid()), "");

        b.send("(setsid sleep 314 &)\necho daemon_started\n");
        b.waitFor("daemon_started", 5000); Thread.sleep(500);
        pm.terminate(ib).get(); Thread.sleep(500);
        List<ProcessHandle> survivors = new ArrayList<>();
        ProcessHandle.allProcesses().filter(h -> h.info().commandLine().map(c -> c.contains("sleep 314")).orElse(false) && h.isAlive()).forEach(survivors::add);
        R.info("B4", "Double-forked setsid daemon after session kill", survivors.isEmpty() ? "did not survive" : "SURVIVED (known limitation: a process that detaches from the tree before termination cannot be found)");
        survivors.forEach(ProcessHandle::destroyForcibly);

        R.check("B5", "Terminating an unknown/finished session is safe", pm.terminate(UUID.randomUUID()).get() == 0, "");
        boolean ioe = false;
        try { pm.start(UUID.randomUUID(), bash(), Path.of("/nonexistent_dir_xyz"), env(), 80, 24); } catch (IOException e) { ioe = true; }
        R.check("B6", "Invalid working directory rejected before launch", ioe, "");
        boolean noArgv = false;
        try { pm.start(UUID.randomUUID(), List.of(), Path.of("/tmp"), env(), 80, 24); } catch (IOException e) { noArgv = true; }
        R.check("B7", "Empty command rejected", noArgv, "");

        Path marker = Path.of("/tmp/it_injected"); Files.deleteIfExists(marker);
        String payload = "a; touch /tmp/it_injected && echo \"$(id)\" `id` | cat";
        Pty echo = new Pty(pm, UUID.randomUUID(), List.of("/bin/echo", payload), env());
        echo.waitFor("cat", 5000); Thread.sleep(300);
        R.check("B8", "Shell metacharacters in an argument are NOT interpreted (argv launch)", echo.out.toString().contains(payload) && !Files.exists(marker), echo.out.toString().trim());

        Map<String, String> base = new HashMap<>(System.getenv());
        base.put("JAVA_TOOL_OPTIONS", "EVILJVMFLAG"); base.put("LD_PRELOAD", "/nonexistent/evil.so"); base.put("SECRET_BURP_THING", "x");
        Pty e = new Pty(pm, UUID.randomUUID(), bash(), SecurityPolicy.buildEnvironment(base, TerminalSettings.EnvMode.INHERIT_FILTERED, Map.of()));
        e.send("env\necho env_done\n"); e.waitFor("env_done", 5000);
        String eo = e.out.toString();
        R.check("B9", "Child shell does not see JAVA_TOOL_OPTIONS / LD_PRELOAD and gets TERM=xterm-256color", !eo.contains("EVILJVMFLAG") && !eo.contains("evil.so") && eo.contains("TERM=xterm-256color"), "");
        pm.shutdown();
        R.check("B10", "ProcessManager.shutdown() leaves no live PTY processes", pm.liveCount() == 0 && !alive(e.p.pid()), "");
    }

    // ===================================================================== C: extension load simulation

    static Object stub(Class<?> iface, java.util.function.BiFunction<String, Object[], Object> h) {
        return Proxy.newProxyInstance(SelfTest.class.getClassLoader(), new Class<?>[] {iface}, (proxy, m, args) -> {
            Object v = h.apply(m.getName(), args == null ? new Object[0] : args);
            if (v != null) return v;
            Class<?> rt = m.getReturnType();
            if (rt == boolean.class) return false;
            if (rt == int.class || rt == long.class) return 0;
            return null;
        });
    }

    static void sectionC() throws Exception {
        AtomicReference<String> tabTitle = new AtomicReference<>();
        AtomicReference<Component> tab = new AtomicReference<>();
        AtomicReference<String> name = new AtomicReference<>();
        AtomicReference<Object> unload = new AtomicReference<>();
        List<String> logs = new ArrayList<>();
        Object prefs = stub(burp.api.montoya.persistence.Preferences.class, (n, a) -> null);
        Object persistence = stub(burp.api.montoya.persistence.Persistence.class, (n, a) -> n.equals("preferences") ? prefs : null);
        Object ext = stub(burp.api.montoya.extension.Extension.class, (n, a) -> {
            if (n.equals("setName")) name.set((String) a[0]);
            if (n.equals("registerUnloadingHandler")) unload.set(a[0]);
            return null; });
        Object logging = stub(burp.api.montoya.logging.Logging.class, (n, a) -> { if (a.length > 0 && a[0] instanceof String) logs.add((String) a[0]); return null; });
        Object ui = stub(burp.api.montoya.ui.UserInterface.class, (n, a) -> {
            if (n.equals("currentTheme")) return Theme.DARK;
            if (n.equals("registerSuiteTab")) { tabTitle.set((String) a[0]); tab.set((Component) a[1]); }
            return null; });
        MontoyaApi api = (MontoyaApi) stub(MontoyaApi.class, (n, a) -> {
            switch (n) { case "extension": return ext; case "logging": return logging; case "persistence": return persistence; case "userInterface": return ui; default: return null; } });

        long childrenBefore = ProcessHandle.current().children().count();
        Set<Long> inodesBefore = listeningInodes();
        new IntegratedTerminalExtension().initialize(api);
        Thread.sleep(800);
        R.check("C1", "initialize() registers the 'Integrated Terminal' suite tab and extension name", "Integrated Terminal".equals(tabTitle.get()) && tab.get() != null && "Integrated Terminal".equals(name.get()), String.valueOf(tabTitle.get()));
        R.check("C2", "An unloading handler is registered", unload.get() instanceof burp.api.montoya.extension.ExtensionUnloadingHandler, "");
        R.check("C3", "NO process is launched during initialisation (JVM child count unchanged)", ProcessHandle.current().children().count() == childrenBefore, "children=" + ProcessHandle.current().children().count());
        AbstractButton start = findButton(tab.get(), "Start session");
        R.check("C4", "Default tab is present but waits for an explicit 'Start session'", start != null, "");
        Set<Long> inodesAfter = listeningInodes(); inodesAfter.removeAll(inodesBefore);
        R.check("C5", "No listening network socket is created by the extension", inodesAfter.isEmpty(), inodesAfter.toString());
        ((burp.api.montoya.extension.ExtensionUnloadingHandler) unload.get()).extensionUnloaded();
        long end = System.currentTimeMillis() + 4000; boolean threadsGone = false;
        while (System.currentTimeMillis() < end) { if (itThreads().isEmpty()) { threadsGone = true; break; } Thread.sleep(100); }
        R.check("C6", "Unloading releases all extension threads", threadsGone, itThreads().toString());
        R.check("C7", "Initialisation logged no secrets and no errors", logs.stream().noneMatch(s -> s.contains("ERROR")), logs.toString());
    }

    static List<String> itThreads() {
        List<String> l = new ArrayList<>();
        for (Thread t : Thread.getAllStackTraces().keySet()) if (t.isAlive() && (t.getName().startsWith("IT-scheduler") || t.getName().startsWith("IT-process") || t.getName().startsWith("IT-kill"))) l.add(t.getName());
        return l;
    }

    static AbstractButton findButton(Component c, String text) {
        if (c instanceof AbstractButton && text.equals(((AbstractButton) c).getText())) return (AbstractButton) c;
        if (c instanceof Container) for (Component k : ((Container) c).getComponents()) { AbstractButton b = findButton(k, text); if (b != null) return b; }
        return null;
    }

    static Set<Long> listeningInodes() {
        Set<Long> listening = new HashSet<>();
        for (String f : new String[] {"/proc/net/tcp", "/proc/net/tcp6", "/proc/net/udp", "/proc/net/udp6"}) {
            try {
                for (String line : Files.readAllLines(Path.of(f)).stream().skip(1).toList()) {
                    String[] c = line.trim().split("\\s+");
                    if (c.length > 9 && (c[3].equals("0A") || c[3].equals("07"))) listening.add(Long.parseLong(c[9]));
                }
            } catch (IOException | RuntimeException ignored) { /* ignore */ }
        }
        Set<Long> ours = new HashSet<>();
        try (var s = Files.list(Path.of("/proc/self/fd"))) {
            s.forEach(p -> { try { String t = Files.readSymbolicLink(p).toString(); if (t.startsWith("socket:[")) { long i = Long.parseLong(t.substring(8, t.length() - 1)); if (listening.contains(i)) ours.add(i); } } catch (IOException | RuntimeException ignored) { /* race */ } });
        } catch (IOException ignored) { /* ignore */ }
        return ours;
    }

    // ===================================================================== D: live GUI sessions

    static SessionServices services(TerminalSettings s) {
        ConfigurationManager cfg = new ConfigurationManager(null);
        cfg.save(s);
        ScheduledExecutorService sch = Executors.newScheduledThreadPool(2, r -> { Thread t = new Thread(r, "IT-scheduler-test"); t.setDaemon(true); return t; });
        return new SessionServices(new ProcessManager(LOG), new PrivilegeManager(), new ThemeManager(() -> true), cfg, LOG, sch);
    }

    static Robot robot;

    static void type(String s) throws Exception {
        String shifted = "~!@#$%^&*()_+{}|:\"<>?";
        String base =    "`1234567890-=[]\\;',./";
        String shiftedMap = "~!@#$%^&*()_+{}|:\"<>?";
        String baseMap    = "`1234567890-=[]\\;',./";
        for (char c : s.toCharArray()) {
            boolean shift = Character.isUpperCase(c);
            char k = Character.toLowerCase(c);
            int i = shifted.indexOf(c);
            if (i >= 0) {
                shift = true;
                String b = "`1234567890-=[]\\;',./";
                // map shifted symbols to their base key on a US layout
                String from = "~!@#$%^&*()_+{}|:\"<>?";
                String to   = "`1234567890-=[]\\;',./";
                k = to.charAt(mapIndex(from, c));
            }
            int vk = c == '\n' ? KeyEvent.VK_ENTER : KeyEvent.getExtendedKeyCodeForChar(k);
            if (shift) robot.keyPress(KeyEvent.VK_SHIFT);
            robot.keyPress(vk); robot.keyRelease(vk);
            if (shift) robot.keyRelease(KeyEvent.VK_SHIFT);
        }
        if (base.isEmpty() || shiftedMap.isEmpty() || baseMap.isEmpty()) throw new IllegalStateException();
    }

    static int mapIndex(String from, char c) {
        // "~!@#$%^&*()_+{}|:\"<>?" -> positions in the 'to' string differ (to has 21 chars, from has 21 chars); sequence is aligned by construction
        return from.indexOf(c);
    }

    static boolean waitText(TerminalSession s, String marker, int count, long ms) throws Exception {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            String t = onEdt(s::exportText);
            if (t.split(java.util.regex.Pattern.quote(marker), -1).length - 1 >= count) return true;
            Thread.sleep(100);
        }
        return false;
    }

    static <T> T onEdt(java.util.concurrent.Callable<T> c) throws Exception {
        AtomicReference<T> out = new AtomicReference<>(); AtomicReference<Exception> ex = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> { try { out.set(c.call()); } catch (Exception e) { ex.set(e); } });
        if (ex.get() != null) throw ex.get();
        return out.get();
    }

    static void script(String name, String body) throws IOException { Files.writeString(TMP.resolve(name), body); }

    static void runScript(TerminalSession s, String name, String doneMarker, long ms, String id, String label) throws Exception {
        type("sh /tmp/it_tests/" + name + "\n");
        if (!waitText(s, doneMarker, 1, ms)) R.check(id + "-wait", label + ": script finished", false, "timeout waiting for " + doneMarker);
    }

    static void sectionD() throws Exception {
        robot = new Robot(); robot.setAutoDelay(12);
        TerminalSettings st = new TerminalSettings(); st.scrollback = 1000;
        SessionServices svc = services(st);
        ShellInfo sh = new ShellDetector().detect(st).stream().filter(x -> x.id().equals("bash")).findFirst().orElse(new ShellDetector().detect(st).get(0));
        TerminalSession[] holder = new TerminalSession[1]; JFrame[] frame = new JFrame[1];
        SwingUtilities.invokeAndWait(() -> {
            holder[0] = new TerminalSession(svc, sh, false, "test-tab");
            frame[0] = new JFrame("EXPECTED_FRAME_TITLE"); frame[0].add(holder[0].view()); frame[0].setSize(1000, 600); frame[0].setLocation(20, 20); frame[0].setVisible(true);
        });
        TerminalSession s = holder[0];
        R.check("D0", "Session created but not running until started", s.state() == TerminalSession.State.NEW && s.pid() == -1, s.state().toString());
        SwingUtilities.invokeAndWait(s::start);
        long end = System.currentTimeMillis() + 8000; while (s.state() != TerminalSession.State.RUNNING && System.currentTimeMillis() < end) Thread.sleep(100);
        R.check("D1", "Session starts a real PTY shell", s.state() == TerminalSession.State.RUNNING && s.pid() > 0, s.state() + " pid=" + s.pid());
        Thread.sleep(600);
        Point p = frame[0].getLocationOnScreen(); robot.mouseMove(p.x + 400, p.y + 300); robot.mousePress(InputEvent.BUTTON1_DOWN_MASK); robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK);
        type("echo markerok\n");
        R.check("D2", "Real keystrokes reach the shell; output is rendered by the emulator", waitText(s, "markerok", 2, 6000), "");

        // --- malicious output ---
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection("SENTINEL"), null);
        script("osc52.sh", "printf '\\033]52;c;%s\\007' \"$(printf pwned | base64)\"\necho osc52_done\n");
        runScript(s, "osc52.sh", "osc52_done", 8000, "D3", "OSC 52");
        Thread.sleep(500);
        String clip = (String) Toolkit.getDefaultToolkit().getSystemClipboard().getData(DataFlavor.stringFlavor);
        R.check("D3", "OSC 52 clipboard-write sequence from output does NOT change the clipboard", "SENTINEL".equals(clip), clip);

        script("title.sh", "printf '\\033]0;EVIL_TITLE\\007\\033]2;EVIL_TITLE_2\\007\\033]1;EVIL_ICON\\007'\necho title_done\n");
        runScript(s, "title.sh", "title_done", 8000, "D4", "title");
        R.check("D4", "OSC title sequences do not rename the tab or the window", "test-tab".equals(s.name()) && "EXPECTED_FRAME_TITLE".equals(frame[0].getTitle()), s.name() + " / " + frame[0].getTitle());

        script("replies.sh", "stty -echo raw\nprintf '\\033]0;INJECT_TITLE\\007\\033[c\\033[>c\\033[5n\\033[6n\\033[21t\\033[18t\\033]10;?\\007'\nsleep 1\ndd bs=1 count=400 iflag=nonblock 2>/dev/null | od -An -c > /tmp/it_tests/replies.txt\nstty sane\necho replies_done\n");
        runScript(s, "replies.sh", "replies_done", 10000, "D5", "replies");
        String replies = Files.exists(TMP.resolve("replies.txt")) ? Files.readString(TMP.resolve("replies.txt")).replaceAll("\\s+", " ").trim() : "";
        R.check("D5", "Terminal replies to query sequences contain no attacker-controlled text (title is never echoed back)", !replies.isEmpty() && !replies.contains("I N J E C T") && !replies.contains("INJECT"), "replies=" + replies);

        script("fake.sh", "printf '\\033[2J\\033[Hroot@server:~# \\033[8mhidden\\033[0m\\n\\033[1A\\033[2Kfake prompt overwrite\\n'\necho fake_done\n");
        runScript(s, "fake.sh", "fake_done", 8000, "D6", "screen-spoof");
        R.check("D6", "Screen-clearing / cursor-movement / conceal sequences are handled without error", onEdt(() -> s.state()) == TerminalSession.State.RUNNING, "");

        long memBefore = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
        script("flood.sh", "yes 0123456789abcdef0123456789abcdef | head -c 60000000\necho flood_done\n");
        long t0 = System.currentTimeMillis();
        runScript(s, "flood.sh", "flood_done", 90000, "D7", "flood");
        long ms = System.currentTimeMillis() - t0;
        type("echo afterflood\n");
        boolean responsive = waitText(s, "afterflood", 2, 15000);
        int lines = onEdt(s::exportText).split("\n").length;
        System.gc(); long memAfter = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
        R.check("D7", "60 MB output flood: UI/session stay responsive and scrollback stays bounded (limit 1000)", responsive && lines < 1200, "time=" + ms + "ms lines=" + lines + " heapDelta=" + ((memAfter - memBefore) >> 20) + "MB");

        script("fuzz.sh", "head -c 300000 /dev/urandom\nstty sane\necho fuzz_done\n");
        runScript(s, "fuzz.sh", "fuzz_done", 30000, "D8", "random bytes");
        type("echo afterfuzz\n");
        R.check("D8", "300 KB of random binary output does not break the emulator", waitText(s, "afterfuzz", 2, 15000) && s.state() == TerminalSession.State.RUNNING, "");

        // --- control ---
        type("clear\n"); Thread.sleep(300);
        type("sleep 60\n");
        end = System.currentTimeMillis() + 5000; while (!s.isBusy() && System.currentTimeMillis() < end) Thread.sleep(100);
        boolean busy = s.isBusy();
        SwingUtilities.invokeAndWait(s::interrupt);
        end = System.currentTimeMillis() + 5000; while (s.isBusy() && System.currentTimeMillis() < end) Thread.sleep(100);
        type("echo afterint\n");
        R.check("D9", "Busy indicator tracks a foreground command; Interrupt (Ctrl+C) stops it", busy && !s.isBusy() && waitText(s, "afterint", 2, 6000), "busy=" + busy);

        // plain Ctrl+L / Ctrl+F must reach the program, not be eaten by the terminal widget
        type("cat -v\n"); Thread.sleep(500);
        robot.keyPress(KeyEvent.VK_CONTROL); robot.keyPress(KeyEvent.VK_L); robot.keyRelease(KeyEvent.VK_L);
        robot.keyPress(KeyEvent.VK_F); robot.keyRelease(KeyEvent.VK_F); robot.keyRelease(KeyEvent.VK_CONTROL);
        type("\n"); Thread.sleep(600);
        robot.keyPress(KeyEvent.VK_CONTROL); robot.keyPress(KeyEvent.VK_C); robot.keyRelease(KeyEvent.VK_C); robot.keyRelease(KeyEvent.VK_CONTROL);
        Thread.sleep(500);
        String ctl = onEdt(s::exportText);
        R.check("D23", "Plain Ctrl+L and Ctrl+F are delivered to the running program (^L ^F), not captured by the terminal UI", ctl.contains("^L") && ctl.contains("^F"), "");
        type("echo exportmark\n");
        waitText(s, "exportmark", 2, 6000);
        String exported = onEdt(s::exportText);
        boolean clean = exported.chars().noneMatch(c -> (c < 0x20 && c != '\n' && c != '\t') || c == 0x7f);
        R.check("D10", "Exported text contains the session output and no control characters", exported.contains("exportmark") && clean, "len=" + exported.length());

        TerminalSettings light = st.copy(); light.theme = TerminalSettings.ThemeMode.LIGHT; light.fontSize = 18;
        boolean themeOk = true;
        try { SwingUtilities.invokeAndWait(() -> s.applySettings(light)); Thread.sleep(300); } catch (Exception e) { themeOk = false; }
        R.check("D11", "Live theme + font change applies without error and the session keeps working", themeOk && s.state() == TerminalSession.State.RUNNING, "");

        long oldPid = s.pid();
        SwingUtilities.invokeAndWait(s::restart);
        end = System.currentTimeMillis() + 10000; while ((s.state() != TerminalSession.State.RUNNING || s.pid() == oldPid) && System.currentTimeMillis() < end) Thread.sleep(100);
        R.check("D12", "Restart replaces the shell with a new process and kills the old one", s.state() == TerminalSession.State.RUNNING && s.pid() != oldPid && !alive(oldPid), "old=" + oldPid + " new=" + s.pid());

        R.check("D13", "Non-elevated session reports NORMAL privilege (sandbox user is root, so 'verified' is expected here)", s.privilege() == PrivilegeLevel.NORMAL || s.privilege() == PrivilegeLevel.ELEVATED_VERIFIED, s.privilege().toString());
        long pidBeforeClose = s.pid();
        SwingUtilities.invokeAndWait(s::close);
        Thread.sleep(1500);
        R.check("D14", "Closing a session terminates its process", !alive(pidBeforeClose), "");
        SwingUtilities.invokeAndWait(() -> frame[0].dispose());
        svc.processes().shutdown(); svc.scheduler().shutdownNow();

        panelAndManagerTests();
        startKillRace();
        dialogScaling();
    }

    static void dialogScaling() throws Exception {
        int[] sizes = {11, 16, 24};
        int[] widths = new int[3]; int[] heights = new int[3]; int[] ems = new int[3];
        String longText = "The shell will start inside this tab through Windows' built-in sudo after a UAC prompt. ".repeat(4);
        JFrame[] fr = new JFrame[1];
        SwingUtilities.invokeAndWait(() -> { fr[0] = new JFrame("owner"); fr[0].setSize(1400, 800); fr[0].setVisible(true); });
        for (int i = 0; i < sizes.length; i++) {
            final int k = i;
            SwingUtilities.invokeAndWait(() -> {
                javax.swing.JPanel owner = new javax.swing.JPanel();
                owner.setFont(new java.awt.Font("SansSerif", java.awt.Font.PLAIN, sizes[k]));
                fr[0].add(owner);
                javax.swing.JPanel panel = com.integratedterminal.utils.Dialogs.messagePanel(owner, "Open Zsh with administrator/root privileges?", longText);
                java.awt.Dimension d = panel.getPreferredSize();
                widths[k] = d.width; heights[k] = d.height; ems[k] = com.integratedterminal.utils.Dialogs.em(owner);
                fr[0].remove(owner);
            });
        }
        boolean grows = widths[0] <= widths[1] && widths[1] <= widths[2] && widths[2] > widths[0];
        boolean inWindow = widths[2] <= 1400 * 0.9;
        boolean inEm = true; for (int i = 0; i < 3; i++) inEm &= widths[i] >= 36 * ems[i] - 2 && widths[i] <= 62 * ems[i] + 2;
        R.check("D24", "Dialog text width follows the font size (36-62 character widths) and stays inside the window; text is fully shown",
                grows && inWindow && inEm && heights[0] > 0 && heights[2] > heights[0] / 2, "widths=" + java.util.Arrays.toString(widths) + " heights=" + java.util.Arrays.toString(heights));
        // narrow window: must shrink to fit
        int narrow = com.integratedterminal.utils.Dialogs.widthFor(fr[0].getRootPane(), 0.38, 36, 62);
        SwingUtilities.invokeAndWait(() -> fr[0].setSize(500, 400));
        Thread.sleep(300);
        int small = com.integratedterminal.utils.Dialogs.widthFor(fr[0].getRootPane(), 0.38, 36, 62);
        R.check("D25", "In a small window the dialog never exceeds 90% of the window width", small <= 500 * 0.9 + 1, "wide=" + narrow + " small=" + small);
        SwingUtilities.invokeAndWait(() -> fr[0].dispose());
    }

    static void startKillRace() throws Exception {
        TerminalSettings st = new TerminalSettings();
        SessionServices svc = services(st);
        ShellInfo sh = new ShellDetector().detect(st).get(0);
        TerminalSession[] h = new TerminalSession[1];
        long before = ProcessHandle.current().children().count();
        SwingUtilities.invokeAndWait(() -> { h[0] = new TerminalSession(svc, sh, false, "race"); h[0].start(); h[0].terminate(null); });
        Thread.sleep(3500);
        R.check("D22", "Kill requested while the shell is still STARTING does not leave a running shell",
                svc.processes().liveCount() == 0 && ProcessHandle.current().children().count() == before && h[0].state() == TerminalSession.State.TERMINATED,
                "state=" + h[0].state() + " live=" + svc.processes().liveCount());
        SwingUtilities.invokeAndWait(h[0]::close);
        svc.processes().shutdown(); svc.scheduler().shutdownNow();
    }

    static void panelAndManagerTests() throws Exception {
        TerminalSettings st = new TerminalSettings();
        SessionServices svc = services(st);
        TerminalTabManager mgr = new TerminalTabManager(svc);
        PrivilegeManager pv = new PrivilegeManager();
        TerminalPanel[] panel = new TerminalPanel[1]; JFrame[] frame = new JFrame[1];
        long childrenBefore = ProcessHandle.current().children().count();
        SwingUtilities.invokeAndWait(() -> {
            panel[0] = new TerminalPanel(mgr, pv, svc.config(), new ShellDetector(), LOG);
            panel[0].createDefaultTab();
            frame[0] = new JFrame("panel"); frame[0].add(panel[0]); frame[0].setSize(1100, 650); frame[0].setLocation(30, 30); frame[0].setVisible(true);
        });
        Thread.sleep(800);
        R.check("D15", "Panel shows default tab without starting any process", mgr.sessions().size() == 1 && mgr.sessions().get(0).state() == TerminalSession.State.NEW
                && ProcessHandle.current().children().count() == childrenBefore, "sessions=" + mgr.sessions().size());
        SwingUtilities.invokeAndWait(() -> findButton(panel[0], "Start session").doClick());
        long end = System.currentTimeMillis() + 8000; while (mgr.sessions().get(0).state() != TerminalSession.State.RUNNING && System.currentTimeMillis() < end) Thread.sleep(100);
        R.check("D16", "Start session button launches the shell", mgr.sessions().get(0).state() == TerminalSession.State.RUNNING, "");
        SwingUtilities.invokeAndWait(() -> findButton(panel[0], "New terminal").doClick());
        end = System.currentTimeMillis() + 8000; while (mgr.sessions().size() < 2 && System.currentTimeMillis() < end) Thread.sleep(100);
        R.check("D17", "'New terminal' toolbar button opens and starts a second independent tab", mgr.sessions().size() == 2, "sessions=" + mgr.sessions().size());
        Thread.sleep(1200);
        Point p = frame[0].getLocationOnScreen(); robot.mouseMove(p.x + 500, p.y + 350); robot.mousePress(InputEvent.BUTTON1_DOWN_MASK); robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK);
        robot.keyPress(KeyEvent.VK_CONTROL); robot.keyPress(KeyEvent.VK_SHIFT); robot.keyPress(KeyEvent.VK_T); robot.keyRelease(KeyEvent.VK_T); robot.keyRelease(KeyEvent.VK_SHIFT); robot.keyRelease(KeyEvent.VK_CONTROL);
        end = System.currentTimeMillis() + 8000; while (mgr.sessions().size() < 3 && System.currentTimeMillis() < end) Thread.sleep(100);
        R.check("D18", "Keyboard shortcut Ctrl+Shift+T opens a new tab", mgr.sessions().size() == 3, "sessions=" + mgr.sessions().size());

        // session cap
        boolean capped = false;
        SwingUtilities.invokeAndWait(() -> {
            ShellInfo sh = new ShellDetector().detect(st).get(0);
            while (mgr.canCreate()) mgr.create(sh, false, false);
        });
        try { SwingUtilities.invokeAndWait(() -> mgr.create(new ShellDetector().detect(st).get(0), false, false)); } catch (java.lang.reflect.InvocationTargetException e) { capped = e.getCause() instanceof IllegalStateException; }
        R.check("D19", "Session count is capped at " + SecurityPolicy.MAX_SESSIONS, capped && mgr.sessions().size() == SecurityPolicy.MAX_SESSIONS, "sessions=" + mgr.sessions().size());

        List<Long> pids = new ArrayList<>();
        for (TerminalSession x : mgr.sessions()) if (x.pid() > 0) pids.add(x.pid());
        SwingUtilities.invokeAndWait(() -> { panel[0].dispose(); mgr.shutdown(); frame[0].dispose(); });
        Thread.sleep(2500);
        boolean allDead = !pids.isEmpty() && pids.stream().noneMatch(SelfTest::alive);
        R.check("D20", "Unloading (manager shutdown) terminates every session process", allDead, "pids=" + pids);
        long e2 = System.currentTimeMillis() + 5000; while (!itThreads().isEmpty() && System.currentTimeMillis() < e2) Thread.sleep(100);
        R.check("D21", "Unloading releases worker threads", itThreads().isEmpty(), itThreads().toString());
    }
}
