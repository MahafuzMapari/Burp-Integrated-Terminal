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
import java.util.function.Supplier;
import java.util.concurrent.atomic.AtomicReference;

/** Self-contained functional + security test run (no JUnit needed). Run under Xvfb on Linux. */
public final class SelfTest {
    static final TestResults R = new TestResults();
    static final LoggingManager LOG = new LoggingManager(null);
    static final Path TMP = Path.of("/tmp/it_tests");
    static final String SYMBOLS = "=;'\"$\n\r\0";

    public static void main(String[] args) throws Exception {
        Files.createDirectories(TMP);
        // Optional arguments select sections (A B C D E P); no arguments runs everything.
        Set<String> only = args.length == 0 ? Set.of("A", "B", "C", "D", "E", "P") : new HashSet<>(java.util.Arrays.asList(args));
        if (only.contains("A")) guarded("A", SelfTest::sectionA);
        if (only.contains("B")) guarded("B", SelfTest::sectionB);
        if (only.contains("C")) guarded("C", SelfTest::sectionC);
        if (only.contains("D")) guarded("D", SelfTest::sectionD);
        if (only.contains("E")) guarded("E", SelfTest::sectionE);
        if (only.contains("P")) guarded("P", () -> HandlerTest.run(R));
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
        com.integratedterminal.terminal.ScrollbackBudget bud = new com.integratedterminal.terminal.ScrollbackBudget();
        int g1 = bud.acquire(200_000), g2 = bud.acquire(200_000), g3 = bud.acquire(200_000);
        bud.release(g1);
        int g4 = bud.acquire(50_000);
        R.check("A25", "Shared scrollback budget: grants as requested while available, shrinks later tabs, never below 1,000, and is reusable after release",
                g1 == 200_000 && g2 == 100_000 && g3 == 1_000 && g4 == 50_000 && bud.used() == g2 + g3 + g4, g1 + "/" + g2 + "/" + g3 + "/" + g4);
        // safe export
        Path ex = Files.createTempDirectory("it_export");
        Path f1 = ex.resolve("out.txt");
        com.integratedterminal.utils.SafeFiles.writeOwnerOnly(f1, "secret-output", false);
        boolean perms600 = Files.getPosixFilePermissions(f1).equals(PosixFilePermissions.fromString("rw-------")) && Files.readString(f1).equals("secret-output");
        boolean refusedOverwrite = false;
        try { com.integratedterminal.utils.SafeFiles.writeOwnerOnly(f1, "x", false); } catch (java.nio.file.FileAlreadyExistsException e) { refusedOverwrite = true; }
        com.integratedterminal.utils.SafeFiles.writeOwnerOnly(f1, "replaced", true);
        Path victim = ex.resolve("victim.txt"); Files.writeString(victim, "ORIGINAL");
        Path link = ex.resolve("link.txt"); Files.createSymbolicLink(link, victim);
        boolean refusedLink = false;
        try { com.integratedterminal.utils.SafeFiles.writeOwnerOnly(link, "PWNED", true); } catch (IOException e) { refusedLink = true; }
        boolean dirRefused = false;
        try { com.integratedterminal.utils.SafeFiles.writeOwnerOnly(ex, "x", true); } catch (IOException e) { dirRefused = true; }
        R.check("A26", "Export writes owner-only (0600), refuses silent overwrite, never writes through a symlink or onto a directory",
                perms600 && refusedOverwrite && Files.readString(f1).equals("replaced") && refusedLink && Files.readString(victim).equals("ORIGINAL") && dirRefused,
                "perms600=" + perms600 + " noOverwrite=" + refusedOverwrite + " symlinkRefused=" + refusedLink + " dirRefused=" + dirRefused);

        // elevation trust (Unix rules; the sandbox user is root, which lets us build a non-root-owned file)
        boolean sysOk = SecurityPolicy.validateForElevationUnix(Path.of("/bin/bash")).isEmpty();
        Path tmpCopy = TMP.resolve("bashcopy"); Files.copy(Path.of("/bin/bash"), tmpCopy, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Files.setPosixFilePermissions(tmpCopy, PosixFilePermissions.fromString("rwxr-xr-x"));
        boolean tmpRejected = SecurityPolicy.validateForElevationUnix(tmpCopy).isPresent(); // /tmp is world-writable
        boolean ownerRejected = true; String ownerDetail = "skipped (not root)";
        if (new ProcessBuilder("id", "-u").start().inputReader().readLine().trim().equals("0")) {
            Path dir = Path.of("/opt/it_elev_test"); Files.createDirectories(dir);
            Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwxr-xr-x"));
            Path userOwned = dir.resolve("sh"); Files.copy(Path.of("/bin/bash"), userOwned, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            Files.setPosixFilePermissions(userOwned, PosixFilePermissions.fromString("rwxr-xr-x"));
            new ProcessBuilder("chown", "nobody", userOwned.toString()).start().waitFor();
            var r = SecurityPolicy.validateForElevationUnix(userOwned);
            ownerRejected = r.isPresent() && r.get().contains("not owned by root"); ownerDetail = r.orElse("accepted!");
            Files.deleteIfExists(userOwned); Files.deleteIfExists(dir);
        }
        R.check("A27", "Elevation accepts a root-owned system shell and refuses shells in world-writable folders or not owned by root",
                sysOk && tmpRejected && ownerRejected, "system=" + sysOk + " tmpRejected=" + tmpRejected + " owner=" + ownerDetail);
        List<String> roots = List.of("C:\\Windows", "C:\\Program Files", "C:\\Program Files (x86)");
        R.check("A28", "Windows elevation trust: Program Files/Windows accepted (case-insensitive); user folders, '..', look-alike prefixes and UNC paths refused",
                SecurityPolicy.validateForElevationWindows("C:\\Program Files\\PowerShell\\7\\pwsh.exe", roots).isEmpty()
                        && SecurityPolicy.validateForElevationWindows("c:\\windows\\system32\\cmd.exe", roots).isEmpty()
                        && SecurityPolicy.validateForElevationWindows("C:\\Users\\bob\\scoop\\shims\\pwsh.exe", roots).isPresent()
                        && SecurityPolicy.validateForElevationWindows("C:\\Program Files\\..\\Users\\bob\\x.exe", roots).isPresent()
                        && SecurityPolicy.validateForElevationWindows("C:\\Program Files Evil\\x.exe", roots).isPresent()
                        && SecurityPolicy.validateForElevationWindows("\\\\server\\share\\x.exe", roots).isPresent(), "");

        // randomised input fuzzing of the sanitising functions
        java.util.Random rnd = new java.util.Random(42);
        boolean fuzzOk = true; String fuzzDetail = "";
        for (int i = 0; i < 20000 && fuzzOk; i++) {
            StringBuilder sb = new StringBuilder();
            int len = rnd.nextInt(80);
            for (int j = 0; j < len; j++) {
                int k = rnd.nextInt(10);
                sb.append(k < 3 ? (char) rnd.nextInt(0x20) : k < 5 ? (char) (0x7f + rnd.nextInt(0x30)) : k < 6 ? (char) (0x2020 + rnd.nextInt(0x60)) : k < 7 ? SYMBOLS.charAt(rnd.nextInt(SYMBOLS.length())) : (char) (32 + rnd.nextInt(95)));
            }
            String in = sb.toString();
            try {
                SecurityPolicy.PasteResult pr = SecurityPolicy.sanitizePaste(in);
                for (char c : pr.text.toCharArray()) if ((c < 0x20 && c != '\t' && c != '\n' && c != '\r') || (c >= 0x7f && c <= 0x9f) || (c >= 0x202a && c <= 0x202e) || (c >= 0x2066 && c <= 0x2069)) { fuzzOk = false; fuzzDetail = "paste leaked control char"; }
                String nm = SecurityPolicy.sanitizeName(in, "T");
                if (nm.length() > SecurityPolicy.MAX_NAME_CHARS || nm.isEmpty() || nm.chars().anyMatch(c -> c < 0x20)) { fuzzOk = false; fuzzDetail = "name invariant"; }
                var env = SecurityPolicy.parseEnvText(in);
                for (var e : env.vars.entrySet()) if (!e.getKey().matches("[A-Za-z_][A-Za-z0-9_]{0,127}") || e.getValue().indexOf('\0') >= 0) { fuzzOk = false; fuzzDetail = "env invariant"; }
                SecurityPolicy.validateWorkingDirectory(in);
                try { SecurityPolicy.validateExecutable(Path.of("/").resolve(in.replace('\0', 'x').replace('/', '_'))); }
                catch (java.nio.file.InvalidPathException ignored) { /* callers catch this when building a Path from user text */ }
                SecurityPolicy.validateForElevationWindows(in, roots);
                com.integratedterminal.utils.Diagnostics.chain(new RuntimeException(in));
            } catch (Throwable t) { fuzzOk = false; fuzzDetail = t.toString(); }
        }
        R.check("A29", "Fuzzing (20,000 random inputs) the paste/name/env/path validators: no exceptions, invariants hold", fuzzOk, fuzzDetail);

        // unload steps: one failing step must not stop the others, and the failure must be logged
        List<String> unloadLogs = new ArrayList<>(); List<String> ran = new ArrayList<>();
        Object unloadLogging = stub(burp.api.montoya.logging.Logging.class, (n, args2) -> { if (args2.length > 0 && args2[0] instanceof String) unloadLogs.add((String) args2[0]); return null; });
        int failed = com.integratedterminal.utils.Unloader.runAll(new LoggingManager((burp.api.montoya.logging.Logging) unloadLogging), List.of(
                new com.integratedterminal.utils.Unloader.Step("first", () -> ran.add("first")),
                new com.integratedterminal.utils.Unloader.Step("boom-step", () -> { throw new IllegalStateException("disk on fire"); }),
                new com.integratedterminal.utils.Unloader.Step("last", () -> ran.add("last"))));
        R.check("A30", "Unload runs every step even if one throws, and logs which step failed and why",
                failed == 1 && ran.equals(List.of("first", "last")) && unloadLogs.stream().anyMatch(l -> l.contains("boom-step") && l.contains("IllegalStateException")), unloadLogs.toString());

        // exit watching must always end in a terminal state, even when waitFor() throws
        List<String> pmLogs = new ArrayList<>();
        Object pmLogging = stub(burp.api.montoya.logging.Logging.class, (n, args2) -> { if (args2.length > 0 && args2[0] instanceof String) pmLogs.add((String) args2[0]); return null; });
        ProcessManager pmx = new ProcessManager(new LoggingManager((burp.api.montoya.logging.Logging) pmLogging));
        int viaThrow = pmx.awaitExit(UUID.randomUUID(), new ThrowingPty()).get(5, java.util.concurrent.TimeUnit.SECONDS);
        pmx.shutdown();
        int afterShutdown = pmx.awaitExit(UUID.randomUUID(), new ThrowingPty()).get(5, java.util.concurrent.TimeUnit.SECONDS);
        R.check("A31", "awaitExit never completes exceptionally: a throwing waitFor() (or a stopped pool) yields exit code -1 and a logged error",
                viaThrow == -1 && afterShutdown == -1 && pmLogs.stream().anyMatch(l -> l.contains("Waiting for a terminal process failed")), "viaThrow=" + viaThrow + " afterShutdown=" + afterShutdown);
        // output guard (bounded control strings)
        com.integratedterminal.terminal.OutputGuard g0 = new com.integratedterminal.terminal.OutputGuard();
        String normal = "plain \u001b[31mred\u001b[0m text\r\n\u001b]0;title\u0007after \u001b]2;t2\u001b\\ and \u001bP1$r\u009cend";
        boolean passthrough = g0.filter(normal).equals(normal);
        String longStr = "\u001b]0;" + "A".repeat(100_000);
        String guarded = new com.integratedterminal.terminal.OutputGuard().filter(longStr + "\u001bcZ");
        boolean capped = guarded.length() <= com.integratedterminal.terminal.OutputGuard.MAX_STRING_CHARS + 16 && guarded.endsWith("\u001b\\\u001bcZ".substring(0, 2) + "\u001bcZ");
        R.check("A32", "Output guard: normal output including well-formed OSC/DCS strings passes through unchanged", passthrough, "");
        R.check("A33", "Output guard: a 100,000-character unterminated OSC is cut to 4,096 characters, terminated toward the parser, and a later ESC c (reset) still gets through",
                capped && guarded.contains("\u001b\\"), "len=" + guarded.length());
        String can = new com.integratedterminal.terminal.OutputGuard().filter("\u001b]0;abc\u0018hello");
        String esc = new com.integratedterminal.terminal.OutputGuard().filter("\u001b]0;abc\u001b[31mred");
        R.check("A34", "Output guard: CAN aborts a string, and a new ESC sequence aborts it too (standard terminal behaviour)",
                can.equals("\u001b]0;abc\u001b\\hello") && esc.equals("\u001b]0;abc\u001b\\\u001b[31mred"), can.replace("\u001b", "<ESC>") + " / " + esc.replace("\u001b", "<ESC>"));
        java.util.Random grnd = new java.util.Random(7);
        boolean chunkInvariant = true, bounded = true;
        for (int t = 0; t < 300 && chunkInvariant; t++) {
            StringBuilder in = new StringBuilder();
            int n = 200 + grnd.nextInt(30_000);
            for (int i = 0; i < n; i++) { int k = grnd.nextInt(40); in.append(k == 0 ? '\u001b' : k == 1 ? ']' : k == 2 ? 'P' : k == 3 ? '\\' : k == 4 ? '\u0007' : k == 5 ? '\u0018' : k == 6 ? '\u009d' : (char) (32 + grnd.nextInt(95))); }
            String whole = new com.integratedterminal.terminal.OutputGuard().filter(in.toString());
            com.integratedterminal.terminal.OutputGuard cg = new com.integratedterminal.terminal.OutputGuard();
            StringBuilder pieces = new StringBuilder(); char[] arr = in.toString().toCharArray();
            for (int i = 0; i < arr.length; ) { int len = Math.min(arr.length - i, 1 + grnd.nextInt(97)); cg.filter(arr, i, len, pieces); i += len; }
            if (!whole.contentEquals(pieces)) chunkInvariant = false;
            if (whole.length() > in.length() + 4 * 1000) bounded = false;
        }
        R.check("A35", "Output guard: the result never depends on how the stream is split into chunks (300 random streams)", chunkInvariant && bounded, "");
        String noStrings = "no escapes here \u0001\u0002\u0003 \u00e9\u4e2d".repeat(500);
        R.check("A36", "Output guard: text without escape sequences is untouched", new com.integratedterminal.terminal.OutputGuard().filter(noStrings).equals(noStrings), "");

        ShellDetector sd = new ShellDetector();
        String req = sd.describeRequirement();
        Path badShell = Files.createTempFile("it_badshell", ".sh");
        Files.setPosixFilePermissions(badShell, PosixFilePermissions.fromString("rwxrwxrwx"));
        TerminalSettings withBad = new TerminalSettings(); withBad.customShellPath = badShell.toString();
        sd.detect(withBad);
        boolean rejectionNamed = sd.lastRejections().stream().anyMatch(r -> r.contains(badShell.toString()) && r.contains("writable"));
        Files.deleteIfExists(badShell);
        R.check("A37", "Shell diagnostics: the requirement text names what to install (bash/zsh, /etc/shells), and a shell that exists but was refused is reported with the reason",
                req.contains("bash") && req.contains("zsh") && req.contains("/etc/shells") && rejectionNamed, "rejections=" + sd.lastRejections());
        boolean volatileOk = true; StringBuilder vd = new StringBuilder();
        for (String fname : new String[] {"pollTick", "shown", "panelShown"}) {
            java.lang.reflect.Field fld = TerminalSession.class.getDeclaredField(fname);
            boolean v = java.lang.reflect.Modifier.isVolatile(fld.getModifiers()); volatileOk &= v; vd.append(fname).append('=').append(v).append(' ');
        }
        R.check("A38", "Fields shared between the scheduler thread and the EDT (pollTick, shown, panelShown) are volatile", volatileOk, vd.toString());
        ThemeManager tm = new ThemeManager(() -> true);
        TerminalSettings dark = new TerminalSettings(); dark.theme = TerminalSettings.ThemeMode.DARK;
        TerminalSettings light = new TerminalSettings(); light.theme = TerminalSettings.ThemeMode.LIGHT;
        R.check("A19", "Theme palettes differ for dark and light; AUTO follows Burp", !tm.palette(dark).background.equals(tm.palette(light).background)
                && tm.isDark(new TerminalSettings()) && !new ThemeManager(() -> false).isDark(new TerminalSettings()), "");
    }

    // ===================================================================== B: processes

    /** A process whose waitFor() blows up, to prove sessions cannot get stuck in RUNNING. */
    static final class ThrowingPty extends com.pty4j.PtyProcess {
        @Override public void setWinSize(com.pty4j.WinSize w) { }
        @Override public com.pty4j.WinSize getWinSize() { return new com.pty4j.WinSize(80, 24); }
        @Override public java.io.OutputStream getOutputStream() { return java.io.OutputStream.nullOutputStream(); }
        @Override public java.io.InputStream getInputStream() { return java.io.InputStream.nullInputStream(); }
        @Override public java.io.InputStream getErrorStream() { return java.io.InputStream.nullInputStream(); }
        @Override public int waitFor() { throw new IllegalStateException("simulated failure inside waitFor"); }
        @Override public int exitValue() { throw new IllegalThreadStateException(); }
        @Override public void destroy() { }
        @Override public boolean isAlive() { return true; }
    }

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

    /** Alive means able to run code: a zombie (exited, waiting for its parent or init to collect it) is not alive. */
    static boolean alive(long pid) { return ProcessHandle.of(pid).map(h -> h.isAlive() && !zombie(pid)).orElse(false); }

    static boolean zombie(long pid) {
        try {
            String st = Files.readString(Path.of("/proc/" + pid + "/stat"));
            int c = st.lastIndexOf(')');
            return c > 0 && st.charAt(c + 2) == 'Z';
        } catch (IOException | RuntimeException e) { return false; }
    }

    static void sectionB() throws Exception {
        ProcessManager pm = new ProcessManager(LOG);
        UUID ia = UUID.randomUUID(), ib = UUID.randomUUID();
        Pty a = new Pty(pm, ia, bash(), env()), b = new Pty(pm, ib, bash(), env());
        a.send("echo aaa_$((1+1))_one\n"); b.send("echo bbb_$((1+1))_two\n");
        boolean got = a.waitFor("aaa_2_one", 5000) && b.waitFor("bbb_2_two", 5000); // markers exist only in real shell output, not in the echoed input
        R.check("B1", "Two concurrent sessions run independently (no cross-talk)", got && a.out.indexOf("bbb_2_two") < 0 && b.out.indexOf("aaa_2_one") < 0, "");

        a.send("sh -c 'sleep 311 & sleep 312 & wait' &\nsleep 313 &\necho spawned_ok\n");
        a.waitFor("spawned_ok", 5000); Thread.sleep(700);
        List<Long> tree = new ArrayList<>();
        ProcessHandle.of(a.p.pid()).ifPresent(h -> h.descendants().forEach(d -> tree.add(d.pid())));
        long pidA = a.p.pid();
        int left = pm.terminate(ia).get();
        Thread.sleep(500);
        boolean allDead = tree.size() >= 3 && tree.stream().noneMatch(SelfTest::alive) && !alive(pidA);
        R.check("B2", "Terminating a session kills the shell and ALL descendants", allDead, "descendants=" + tree.size() + " survivors=" + left);
        {
            Pty kp = new Pty(pm, UUID.randomUUID(), bash(), env());
            kp.send("sleep 400 &\nsleep 401 &\nsleep 402 &\necho kids_$((2+2))_up\n"); kp.waitFor("kids_4_up", 5000); Thread.sleep(300);
            java.util.UUID kid = pm.liveIds().stream().filter(x -> !x.equals(ia) && !x.equals(ib)).findFirst().orElse(null);
            long t0 = System.nanoTime(); pm.terminate(kid).get(); long ms = (System.nanoTime() - t0) / 1_000_000;
            R.check("B11", "Terminating a shell with three running children returns quickly (back-off wait, was a fixed 40 ms poll)", ms < 500 && !alive(kp.p.pid()), "took " + ms + " ms");
        }
        b.send("echo still_$((20+22))_alive\n");
        R.check("B3", "Terminating one session leaves another untouched and responsive", b.waitFor("still_42_alive", 5000) && alive(b.p.pid()), "");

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
        e.send("env\necho env_$((1+1))_done\n"); e.waitFor("env_2_done", 5000);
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

    /** A stubbed Montoya API that records what the extension registers (this is a simulation, not Burp). */
    static final class Fixture {
        final AtomicReference<String> tabTitle = new AtomicReference<>();
        final AtomicReference<Component> tab = new AtomicReference<>();
        final AtomicReference<String> name = new AtomicReference<>();
        final AtomicReference<Object> unload = new AtomicReference<>();
        final AtomicReference<Object> settingsPanel = new AtomicReference<>();
        final java.util.concurrent.atomic.AtomicInteger openSettingsCalls = new java.util.concurrent.atomic.AtomicInteger();
        final List<String> logs = new java.util.concurrent.CopyOnWriteArrayList<>();
        final Map<String, Object> prefSets = new java.util.concurrent.ConcurrentHashMap<>();
        final MontoyaApi api;

        Fixture(boolean settingsRegistrationFails) {
            Object prefs = stub(burp.api.montoya.persistence.Preferences.class, (n, a) -> { if (n.startsWith("set")) prefSets.put((String) a[0], a[1]); return null; });
            Object persistence = stub(burp.api.montoya.persistence.Persistence.class, (n, a) -> n.equals("preferences") ? prefs : null);
            Object ext = stub(burp.api.montoya.extension.Extension.class, (n, a) -> {
                if (n.equals("setName")) name.set((String) a[0]);
                if (n.equals("registerUnloadingHandler")) unload.set(a[0]);
                return null; });
            Object logging = stub(burp.api.montoya.logging.Logging.class, (n, a) -> { if (a.length > 0 && a[0] instanceof String) logs.add((String) a[0]); return null; });
            Object ui = stub(burp.api.montoya.ui.UserInterface.class, (n, a) -> {
                if (n.equals("currentTheme")) return Theme.DARK;
                if (n.equals("registerSuiteTab")) { tabTitle.set((String) a[0]); tab.set((Component) a[1]); }
                if (n.equals("registerSettingsPanel")) {
                    if (settingsRegistrationFails) throw new UnsupportedOperationException("settings panels not supported by this Burp");
                    settingsPanel.set(a[0]);
                }
                if (n.equals("openSettingsWindow")) openSettingsCalls.incrementAndGet();
                return null; });
            api = (MontoyaApi) stub(MontoyaApi.class, (n, a) -> {
                switch (n) { case "extension": return ext; case "logging": return logging; case "persistence": return persistence; case "userInterface": return ui; default: return null; } });
        }

        void unload() { ((burp.api.montoya.extension.ExtensionUnloadingHandler) unload.get()).extensionUnloaded(); }
    }

    static boolean waitForShowingDialog(String title, long ms) throws Exception {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            for (java.awt.Window w : java.awt.Window.getWindows()) if (w instanceof javax.swing.JDialog && w.isShowing() && title.equals(((javax.swing.JDialog) w).getTitle())) return true;
            Thread.sleep(80);
        }
        return false;
    }

    static void disposeDialogs() throws Exception {
        SwingUtilities.invokeAndWait(() -> { for (java.awt.Window w : java.awt.Window.getWindows()) if (w instanceof javax.swing.JDialog && w.isShowing()) w.dispose(); });
    }

    static void sectionC() throws Exception {
        Fixture fx = new Fixture(false);
        MontoyaApi api = fx.api;
        AtomicReference<Component> tab = fx.tab; AtomicReference<Object> unload = fx.unload; List<String> logs = fx.logs;

        long childrenBefore = ProcessHandle.current().children().count();
        Set<Long> inodesBefore = listeningInodes();
        new IntegratedTerminalExtension().initialize(api);
        Thread.sleep(800);
        R.check("C1", "initialize() registers the 'Integrated Terminal' suite tab and extension name", "Integrated Terminal".equals(fx.tabTitle.get()) && tab.get() != null && "Integrated Terminal".equals(fx.name.get()), String.valueOf(fx.tabTitle.get()));
        R.check("C2", "An unloading handler is registered", unload.get() instanceof burp.api.montoya.extension.ExtensionUnloadingHandler, "");
        R.check("C3", "NO process is launched during initialisation (JVM child count unchanged)", ProcessHandle.current().children().count() == childrenBefore, "children=" + ProcessHandle.current().children().count());
        AbstractButton start = findButton(tab.get(), "Start session");
        R.check("C4", "Default tab is present but waits for an explicit 'Start session'", start != null, "");
        Set<Long> inodesAfter = listeningInodes(); inodesAfter.removeAll(inodesBefore);
        R.check("C5", "No listening network socket is created by the extension", inodesAfter.isEmpty(), inodesAfter.toString());

        // --- configuration lives in Burp's native settings window
        Object sp = fx.settingsPanel.get();
        boolean registered = sp instanceof burp.api.montoya.ui.settings.SettingsPanel
                && ((burp.api.montoya.ui.settings.SettingsPanel) sp).uiComponent() instanceof com.integratedterminal.ui.SettingsForm
                && ((burp.api.montoya.ui.settings.SettingsPanel) sp).keywords().contains("terminal");
        R.check("C8", "A settings panel (the configuration form) is registered with Burp's native settings window, with search keywords", registered, String.valueOf(sp));
        SwingUtilities.invokeAndWait(() -> findButton(tab.get(), "Settings").doClick());
        Thread.sleep(500);
        boolean noDialog = true; for (java.awt.Window w : java.awt.Window.getWindows()) if (w instanceof javax.swing.JDialog && w.isShowing()) noDialog = false;
        R.check("C9", "The toolbar Settings button opens Burp's settings window (not a modal dialog of our own)", fx.openSettingsCalls.get() == 1 && noDialog, "openSettingsWindow calls=" + fx.openSettingsCalls.get());
        com.integratedterminal.ui.SettingsForm form = (com.integratedterminal.ui.SettingsForm) ((burp.api.montoya.ui.settings.SettingsPanel) sp).uiComponent();
        java.lang.reflect.Field fsf = com.integratedterminal.ui.SettingsForm.class.getDeclaredField("fontSize"); fsf.setAccessible(true);
        boolean[] applied = new boolean[1];
        SwingUtilities.invokeAndWait(() -> { ((javax.swing.JSpinner) uncheckedGet(fsf, form)).setValue(21); applied[0] = form.apply(); });
        R.check("C10", "Applying the panel validates, persists through Burp's preference store and saves the new value", applied[0] && Integer.valueOf(21).equals(fx.prefSets.get("integratedterminal.fontSize")), String.valueOf(fx.prefSets.get("integratedterminal.fontSize")));

        fx.unload();
        long end = System.currentTimeMillis() + 4000; boolean threadsGone = false;
        while (System.currentTimeMillis() < end) { if (itThreads().isEmpty()) { threadsGone = true; break; } Thread.sleep(100); }
        R.check("C6", "Unloading releases all extension threads", threadsGone, itThreads().toString());
        R.check("C7", "Initialisation logged no secrets and no errors", logs.stream().noneMatch(s -> s.contains("ERROR")), logs.toString());

        // --- fallback when the Burp build cannot register settings panels
        Fixture fb = new Fixture(true);
        new IntegratedTerminalExtension().initialize(fb.api);
        Thread.sleep(800);
        boolean loaded = "Integrated Terminal".equals(fb.tabTitle.get()) && fb.settingsPanel.get() == null;
        SwingUtilities.invokeLater(() -> findButton(fb.tab.get(), "Settings").doClick());
        boolean dialog = waitForShowingDialog("Terminal settings", 5000);
        disposeDialogs();
        R.check("C11", "If settings-panel registration fails the extension still loads and Settings opens the built-in dialog instead",
                loaded && dialog && fb.openSettingsCalls.get() == 0 && fb.logs.stream().anyMatch(s -> s.contains("Could not register the settings panel")),
                "loaded=" + loaded + " dialog=" + dialog);
        fb.unload();
        Thread.sleep(500);
    }

    static Object uncheckedGet(java.lang.reflect.Field f, Object o) { try { return f.get(o); } catch (IllegalAccessException e) { throw new IllegalStateException(e); } }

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

        script("fuzz.sh", "head -c 300000 /dev/urandom\nprintf '\\033c\\033(B\\017'\nstty sane\necho fuzz_done\n");
        runScript(s, "fuzz.sh", "fuzz_done", 30000, "D8", "random bytes");
        // an endless unterminated OSC string from a real shell: memory must stay flat and a reset (ESC c) must recover the display
        script("oscflood.sh", "printf '\\033]0;'\nyes AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA | head -c 80000000\nprintf '\\033c\\033(B\\017'\necho osc_recovered_$((1+1))\n");
        long heapBeforeOsc = PerfTest.heapMb();
        runScript(s, "oscflood.sh", "osc_recovered_2", 60000, "D31", "OSC flood");
        long heapAfterOsc = PerfTest.heapMb();
        type("echo afterosc_$((3+4))\n");
        R.check("D31", "A real shell streaming 80 MB inside an unterminated OSC string: heap stays bounded and ESC c (reset) brings the display back",
                waitText(s, "afterosc_7", 1, 15000) && heapAfterOsc - heapBeforeOsc < 64, "heap " + heapBeforeOsc + " -> " + heapAfterOsc + " MB");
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
    }

    /** Later GUI tests: dialogs, timers, budget, paste, no-shell UI, poll logging, idle cost, export, kill latency. */
    static void sectionE() throws Exception {
        robot = new Robot(); robot.setAutoDelay(12);
        dialogScaling();
        timerVisibility();
        budgetIntegration();
        pasteEndToEnd();
        noShellUi();
        vanishedShell();
        pollFailureLogging();
        idleProcessThreads();
        exportOffEdt();
        killAndRestartLatency();
    }

    static boolean repaintTimerRunning(TerminalSession s) throws Exception {
        java.lang.reflect.Field ef = TerminalSession.class.getDeclaredField("emulator"); ef.setAccessible(true);
        Object em = ef.get(s);
        java.lang.reflect.Field wf = em.getClass().getDeclaredField("widget"); wf.setAccessible(true);
        com.jediterm.terminal.ui.JediTermWidget w = (com.jediterm.terminal.ui.JediTermWidget) wf.get(em);
        java.lang.reflect.Field tf = com.jediterm.terminal.ui.TerminalPanel.class.getDeclaredField("myRepaintTimer"); tf.setAccessible(true);
        return ((javax.swing.Timer) tf.get(w.getTerminalPanel())).isRunning();
    }

    static void sendRaw(TerminalSession s, String text) throws Exception {
        java.lang.reflect.Field f = TerminalSession.class.getDeclaredField("process"); f.setAccessible(true);
        com.pty4j.PtyProcess p = (com.pty4j.PtyProcess) f.get(s);
        p.getOutputStream().write(text.getBytes()); p.getOutputStream().flush();
    }

    static void timerVisibility() throws Exception {
        TerminalSettings st = new TerminalSettings();
        SessionServices svc = services(st);
        ShellInfo sh = new ShellDetector().detect(st).stream().filter(x -> x.id().equals("bash")).findFirst().orElse(new ShellDetector().detect(st).get(0));
        TerminalSession[] h = new TerminalSession[1]; JFrame[] f = new JFrame[1];
        SwingUtilities.invokeAndWait(() -> { h[0] = new TerminalSession(svc, sh, false, "vis"); f[0] = new JFrame("vis"); f[0].add(h[0].view()); f[0].setSize(900, 500); f[0].setVisible(true); h[0].start(); });
        long end = System.currentTimeMillis() + 8000; while (h[0].state() != TerminalSession.State.RUNNING && System.currentTimeMillis() < end) Thread.sleep(100);
        Thread.sleep(800);
        boolean shownRunning = repaintTimerRunning(h[0]);
        SwingUtilities.invokeAndWait(() -> f[0].setVisible(false));
        Thread.sleep(400);
        boolean hiddenRunning = repaintTimerRunning(h[0]);
        sendRaw(h[0], "echo hidden_marker_xyz\n");
        boolean captured = waitText(h[0], "hidden_marker_xyz", 2, 6000);
        SwingUtilities.invokeAndWait(() -> f[0].setVisible(true));
        Thread.sleep(600);
        boolean resumed = repaintTimerRunning(h[0]);
        R.check("D26", "Repaint/blink timer runs while the terminal is visible, is paused while hidden, and resumes when shown again",
                shownRunning && !hiddenRunning && resumed, "visible=" + shownRunning + " hidden=" + hiddenRunning + " reshown=" + resumed);
        R.check("D27", "Output that arrives while the terminal is hidden is still captured by the emulator", captured, "");
        SwingUtilities.invokeAndWait(() -> { h[0].close(); f[0].dispose(); });
        svc.processes().shutdown(); svc.scheduler().shutdownNow();
    }

    static boolean clickDialogButton(String text, long ms) throws Exception {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            for (java.awt.Window w : java.awt.Window.getWindows()) {
                if (w instanceof javax.swing.JDialog && w.isShowing()) {
                    AbstractButton b = findButton(w, text);
                    if (b != null) { SwingUtilities.invokeAndWait(b::doClick); return true; }
                }
            }
            Thread.sleep(80);
        }
        return false;
    }

    static void pasteEndToEnd() throws Exception {
        TerminalSettings st = new TerminalSettings();
        SessionServices svc = services(st);
        ShellInfo sh = new ShellDetector().detect(st).stream().filter(x -> x.id().equals("bash")).findFirst().orElse(new ShellDetector().detect(st).get(0));
        TerminalSession[] h = new TerminalSession[1]; JFrame[] f = new JFrame[1];
        SwingUtilities.invokeAndWait(() -> { h[0] = new TerminalSession(svc, sh, false, "paste"); f[0] = new JFrame("paste"); f[0].add(h[0].view()); f[0].setSize(1000, 600); f[0].setLocation(40, 40); f[0].setVisible(true); h[0].start(); });
        long end = System.currentTimeMillis() + 8000; while (h[0].state() != TerminalSession.State.RUNNING && System.currentTimeMillis() < end) Thread.sleep(100);
        Thread.sleep(800);
        Point p = f[0].getLocationOnScreen(); robot.mouseMove(p.x + 400, p.y + 300); robot.mousePress(InputEvent.BUTTON1_DOWN_MASK); robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK);
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection("echo e2epaste_one\necho e2epaste_two"), null);

        // Cancelling must not leak the key press to the program: run `cat -v` (shows control characters as ^X) and cancel a paste
        type("cat -v\n"); Thread.sleep(600);
        boolean[] strayCancel = new boolean[1];
        Thread ts = new Thread(() -> { try { strayCancel[0] = clickDialogButton("Cancel", 8000); } catch (Exception ignored) { } }); ts.start();
        robot.keyPress(KeyEvent.VK_CONTROL); robot.keyPress(KeyEvent.VK_SHIFT); robot.keyPress(KeyEvent.VK_V); robot.keyRelease(KeyEvent.VK_V); robot.keyRelease(KeyEvent.VK_SHIFT); robot.keyRelease(KeyEvent.VK_CONTROL);
        ts.join(); Thread.sleep(500);
        type("strayprobe\n"); Thread.sleep(500);
        robot.keyPress(KeyEvent.VK_CONTROL); robot.keyPress(KeyEvent.VK_C); robot.keyRelease(KeyEvent.VK_C); robot.keyRelease(KeyEvent.VK_CONTROL);
        Thread.sleep(600);
        String afterCat = onEdt(h[0]::exportText);
        boolean noStrayKey = strayCancel[0] && afterCat.contains("strayprobe") && !afterCat.contains("^V");
        R.check("D29a", "Cancelling the paste warning leaks no key press (no ^V) to the running program, and only ONE warning is shown for one paste", noStrayKey, "cancelDialog=" + strayCancel[0] + " containsCaretV=" + afterCat.contains("^V"));

        boolean[] clickedCancel = new boolean[1];
        Thread t1 = new Thread(() -> { try { clickedCancel[0] = clickDialogButton("Cancel", 8000); } catch (Exception ignored) { } }); t1.start();
        robot.keyPress(KeyEvent.VK_CONTROL); robot.keyPress(KeyEvent.VK_SHIFT); robot.keyPress(KeyEvent.VK_V); robot.keyRelease(KeyEvent.VK_V); robot.keyRelease(KeyEvent.VK_SHIFT); robot.keyRelease(KeyEvent.VK_CONTROL);
        t1.join(); Thread.sleep(1200);
        boolean nothingTyped = !onEdt(h[0]::exportText).contains("e2epaste_one");
        String focusAfter = onEdt(() -> String.valueOf(java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner() == null ? "null"
                : java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner().getClass().getSimpleName()));
        R.info("D29b", "Focus owner right after the paste dialog was cancelled (no window manager under Xvfb)", focusAfter);
        robot.mouseMove(p.x + 400, p.y + 300); robot.mousePress(InputEvent.BUTTON1_DOWN_MASK); robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK);
        Thread.sleep(300);

        boolean[] clickedPaste = new boolean[1];
        Thread t2 = new Thread(() -> { try { clickedPaste[0] = clickDialogButton("Paste", 8000); } catch (Exception ignored) { } }); t2.start();
        robot.keyPress(KeyEvent.VK_CONTROL); robot.keyPress(KeyEvent.VK_SHIFT); robot.keyPress(KeyEvent.VK_V); robot.keyRelease(KeyEvent.VK_V); robot.keyRelease(KeyEvent.VK_SHIFT); robot.keyRelease(KeyEvent.VK_CONTROL);
        t2.join();
        // bash enables bracketed paste, so the pasted lines wait at the prompt until Enter is pressed
        boolean landed = waitText(h[0], "e2epaste_two", 1, 6000) && waitText(h[0], "e2epaste_one", 1, 2000);
        boolean notYetRun = onEdt(h[0]::exportText).split("e2epaste_two", -1).length - 1 == 1;
        String focusBeforeEnter = onEdt(() -> String.valueOf(java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner() == null ? "null"
                : java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner().getClass().getSimpleName()));
        type("\n");
        boolean executed = waitText(h[0], "e2epaste_two", 2, 6000);
        if (!executed) { String tail = onEdt(h[0]::exportText); R.info("D29c", "Debug: focus before Enter=" + focusBeforeEnter, tail.substring(Math.max(0, tail.length() - 400)).replace("\n", " | ")); }
        R.check("D29", "Real Ctrl+Shift+V on a multi-line clipboard: confirmation appears; Cancel types nothing; Paste delivers the text (bracketed paste holds it until Enter), which then runs",
                clickedCancel[0] && nothingTyped && clickedPaste[0] && landed && notYetRun && executed,
                "dialog1=" + clickedCancel[0] + " nothingTyped=" + nothingTyped + " dialog2=" + clickedPaste[0] + " landed=" + landed + " heldUntilEnter=" + notYetRun + " executed=" + executed);

        // The context menu probes the clipboard to enable "Paste". That must NOT show the warning, but pasting from the menu must.
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection("echo menu_one\necho menu_two"), null);
        java.lang.reflect.Field ef = TerminalSession.class.getDeclaredField("emulator"); ef.setAccessible(true);
        Object em = ef.get(h[0]);
        java.lang.reflect.Field wf = em.getClass().getDeclaredField("widget"); wf.setAccessible(true);
        com.jediterm.terminal.ui.TerminalPanel tp = ((com.jediterm.terminal.ui.JediTermWidget) wf.get(em)).getTerminalPanel();
        java.lang.reflect.Method cpm = com.jediterm.terminal.ui.TerminalPanel.class.getDeclaredMethod("createPopupMenu", com.jediterm.terminal.ui.TerminalActionProvider.class);
        cpm.setAccessible(true);
        javax.swing.JPopupMenu[] menu = new javax.swing.JPopupMenu[1]; boolean[] built = new boolean[1];
        SwingUtilities.invokeLater(() -> { try { menu[0] = (javax.swing.JPopupMenu) cpm.invoke(tp, tp); } catch (Exception ex) { throw new IllegalStateException(ex); } built[0] = true; });
        long mend = System.currentTimeMillis() + 4000; while (!built[0] && System.currentTimeMillis() < mend) Thread.sleep(50);
        boolean dialogDuringMenu = false; for (java.awt.Window w : java.awt.Window.getWindows()) if (w instanceof javax.swing.JDialog && w.isShowing()) dialogDuringMenu = true;
        javax.swing.JMenuItem pasteItem = null;
        if (menu[0] != null) for (Component c : menu[0].getComponents()) if (c instanceof javax.swing.JMenuItem && "Paste".equals(((javax.swing.JMenuItem) c).getText())) pasteItem = (javax.swing.JMenuItem) c;
        boolean enabled = pasteItem != null && pasteItem.isEnabled();
        boolean[] cancelled = new boolean[1];
        if (pasteItem != null) {
            final javax.swing.JMenuItem item = pasteItem;
            Thread t3 = new Thread(() -> { try { cancelled[0] = clickDialogButton("Cancel", 8000); } catch (Exception ignored) { } }); t3.start();
            SwingUtilities.invokeLater(item::doClick);
            t3.join(); Thread.sleep(800);
        }
        boolean menuPasteBlocked = !onEdt(h[0]::exportText).contains("menu_one");
        R.check("D30", "Building the context menu (clipboard probe) shows no dialog and keeps Paste enabled; choosing Paste from the menu does show the warning, and Cancel types nothing",
                built[0] && !dialogDuringMenu && enabled && cancelled[0] && menuPasteBlocked,
                "built=" + built[0] + " dialogDuringMenu=" + dialogDuringMenu + " pasteEnabled=" + enabled + " warningOnMenuPaste=" + cancelled[0] + " nothingTyped=" + menuPasteBlocked);
        SwingUtilities.invokeAndWait(() -> { h[0].close(); f[0].dispose(); });
        svc.processes().shutdown(); svc.scheduler().shutdownNow();
    }

    static String allText(Component c) {
        StringBuilder sb = new StringBuilder();
        if (c instanceof javax.swing.JLabel) sb.append(((javax.swing.JLabel) c).getText()).append('\n');
        if (c instanceof javax.swing.text.JTextComponent) sb.append(((javax.swing.text.JTextComponent) c).getText()).append('\n');
        if (c instanceof AbstractButton) sb.append(((AbstractButton) c).getText()).append('\n');
        if (c instanceof Container) for (Component k : ((Container) c).getComponents()) sb.append(allText(k));
        return sb.toString();
    }

    static LoggingManager capturingLog(List<String> sink) {
        Object lg = stub(burp.api.montoya.logging.Logging.class, (n, args2) -> { if (args2.length > 0 && args2[0] instanceof String) sink.add((String) args2[0]); return null; });
        return new LoggingManager((burp.api.montoya.logging.Logging) lg);
    }

    static void noShellUi() throws Exception {
        List<String> logs = new java.util.concurrent.CopyOnWriteArrayList<>();
        LoggingManager lm = capturingLog(logs);
        boolean[] available = {false};
        ShellDetector det = new ShellDetector() {
            @Override public List<ShellInfo> detect(TerminalSettings s) { return available[0] ? super.detect(s) : List.of(); }
        };
        TerminalSettings st = new TerminalSettings();
        SessionServices svc = services(st);
        TerminalTabManager mgr = new TerminalTabManager(svc);
        TerminalPanel[] panel = new TerminalPanel[1]; JFrame[] f = new JFrame[1];
        SwingUtilities.invokeAndWait(() -> {
            panel[0] = new TerminalPanel(mgr, new PrivilegeManager(), svc.config(), det, lm);
            panel[0].createDefaultTab();
            f[0] = new JFrame("noshell"); f[0].add(panel[0]); f[0].setSize(1100, 650); f[0].setVisible(true);
        });
        Thread.sleep(500);
        String text = onEdt(() -> allText(panel[0]));
        AbstractButton nt = findButton(panel[0], "New terminal"), el = findButton(panel[0], "Run as Administrator / Root");
        boolean shown = text.contains("No supported shell found") && text.contains("bash") && text.contains("/etc/shells") && text.contains("Detect shells again");
        boolean disabled = !nt.isEnabled() && !el.isEnabled() && mgr.sessions().isEmpty();
        boolean logged = logs.stream().anyMatch(l -> l.contains("No supported shell found") && l.contains("bash"));
        available[0] = true;
        SwingUtilities.invokeAndWait(() -> findButton(panel[0], "Detect shells again").doClick());
        Thread.sleep(300);
        String text2 = onEdt(() -> allText(panel[0]));
        boolean recovered = nt.isEnabled() && el.isEnabled() && text2.contains("No terminal sessions") && !text2.contains("No supported shell found");
        R.check("D32", "No shell on the machine: a visible error names the missing prerequisite (and why candidates were refused), the Burp error log records it, shell-dependent buttons are disabled, and 'Detect shells again' recovers",
                shown && disabled && logged && recovered, "shown=" + shown + " disabled=" + disabled + " logged=" + logged + " recovered=" + recovered);
        SwingUtilities.invokeAndWait(() -> { panel[0].dispose(); mgr.shutdown(); f[0].dispose(); });
    }

    static void vanishedShell() throws Exception {
        SessionServices svc = services(new TerminalSettings());
        ShellInfo ghost = new ShellInfo("ghost", "Ghost shell", com.integratedterminal.shell.ShellKind.CUSTOM, Path.of("/nonexistent/ghostsh"), List.of());
        TerminalSession[] h = new TerminalSession[1];
        SwingUtilities.invokeAndWait(() -> { h[0] = new TerminalSession(svc, ghost, false, "ghost"); h[0].start(); });
        Thread.sleep(300);
        R.check("D33", "A shell that disappears after detection fails with a message naming the program and pointing to Settings; no process is launched",
                h[0].state() == TerminalSession.State.FAILED && h[0].failure().contains("/nonexistent/ghostsh") && h[0].failure().contains("Settings") && svc.processes().liveCount() == 0, h[0].failure());
        SwingUtilities.invokeAndWait(h[0]::close);
        svc.processes().shutdown(); svc.scheduler().shutdownNow();
    }

    static void pollFailureLogging() throws Exception {
        List<String> logs = new java.util.concurrent.CopyOnWriteArrayList<>();
        LoggingManager lm = capturingLog(logs);
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        ProcessManager pm = new ProcessManager(lm) {
            @Override public boolean hasChildProcesses(com.pty4j.PtyProcess p) { calls.incrementAndGet(); throw new IllegalStateException("simulated poll failure"); }
        };
        ConfigurationManager cfg = new ConfigurationManager(null);
        SessionServices svc = new SessionServices(pm, new PrivilegeManager(), new ThemeManager(() -> true), cfg, lm,
                Executors.newScheduledThreadPool(2, r -> { Thread t = new Thread(r, "IT-scheduler-test"); t.setDaemon(true); return t; }));
        ShellInfo sh = new ShellDetector().detect(new TerminalSettings()).get(0);
        TerminalSession[] h = new TerminalSession[1]; JFrame[] f = new JFrame[1];
        SwingUtilities.invokeAndWait(() -> { h[0] = new TerminalSession(svc, sh, false, "pf"); f[0] = new JFrame("pf"); f[0].add(h[0].view()); f[0].setSize(800, 400); f[0].setVisible(true); h[0].start(); });
        Thread.sleep(7500);
        long errors = logs.stream().filter(l -> l.contains("ERROR") && l.contains("Status poll failed") && l.contains("IllegalStateException")).count();
        R.check("D34", "An unexpected exception in the status poll is logged as an ERROR with its type (not hidden at debug level), at most once per minute, and polling continues",
                calls.get() >= 4 && errors == 1 && h[0].state() == TerminalSession.State.RUNNING, "polls=" + calls.get() + " errorLogs=" + errors);
        SwingUtilities.invokeAndWait(() -> { h[0].close(); f[0].dispose(); });
        pm.shutdown(); svc.scheduler().shutdownNow();
    }

    static void idleProcessThreads() throws Exception {
        TerminalSettings st = new TerminalSettings();
        SessionServices svc = services(st);
        ShellInfo sh = new ShellDetector().detect(st).get(0);
        TerminalTabManager mgr = new TerminalTabManager(svc);
        JFrame[] f = new JFrame[1];
        SwingUtilities.invokeAndWait(() -> { f[0] = new JFrame("idle"); f[0].setSize(600, 400); f[0].setVisible(true); for (int i = 0; i < 8; i++) mgr.create(sh, false, true); });
        Thread.sleep(4000);
        java.lang.management.ThreadMXBean tm = java.lang.management.ManagementFactory.getThreadMXBean();
        java.util.Map<Long, Long> before = new java.util.HashMap<>(); java.util.Map<Long, String> names = new java.util.HashMap<>();
        for (long id : tm.getAllThreadIds()) { java.lang.management.ThreadInfo ti = tm.getThreadInfo(id); if (ti != null && (ti.getThreadName().startsWith("IT-process") || ti.getThreadName().startsWith("IT-kill"))) { before.put(id, tm.getThreadCpuTime(id)); names.put(id, ti.getThreadName()); } }
        Thread.sleep(10_000);
        long usedNs = 0; for (long id : before.keySet()) { long now = tm.getThreadCpuTime(id); if (now >= 0) usedNs += now - before.get(id); }
        R.check("D35", "Idle sessions do not poll: the process-wait threads (IT-process-*) used under 20 ms of CPU in 10 s with 8 idle tabs",
                !before.isEmpty() && usedNs < 20_000_000L, "threads=" + before.size() + " cpu=" + usedNs / 1000 + " us");
        SwingUtilities.invokeAndWait(() -> { mgr.shutdown(); f[0].dispose(); });
    }

    static void killAndRestartLatency() throws Exception {
        TerminalSettings st = new TerminalSettings();
        SessionServices svc = services(st);
        ShellInfo sh = new ShellDetector().detect(st).stream().filter(x -> x.id().equals("bash")).findFirst().orElse(new ShellDetector().detect(st).get(0));
        TerminalSession[] h = new TerminalSession[1]; JFrame[] f = new JFrame[1];
        SwingUtilities.invokeAndWait(() -> { h[0] = new TerminalSession(svc, sh, false, "lat"); f[0] = new JFrame("lat"); f[0].add(h[0].view()); f[0].setSize(800, 400); f[0].setVisible(true); h[0].start(); });
        long end = System.currentTimeMillis() + 8000; while (h[0].state() != TerminalSession.State.RUNNING && System.currentTimeMillis() < end) Thread.sleep(50);
        Thread.sleep(500);
        sendRaw(h[0], "sleep 700 &\nsleep 701 &\necho jobs_$((3+4))_started\n"); waitText(h[0], "jobs_7_started", 1, 5000); Thread.sleep(300);
        long t0 = System.nanoTime();
        SwingUtilities.invokeAndWait(() -> h[0].terminate(null));
        while (h[0].state() != TerminalSession.State.TERMINATED && System.nanoTime() - t0 < 6_000_000_000L) Thread.sleep(5);
        long killMs = (System.nanoTime() - t0) / 1_000_000;
        boolean killed = h[0].state() == TerminalSession.State.TERMINATED;
        long oldPid = h[0].pid();
        long t1 = System.nanoTime();
        SwingUtilities.invokeAndWait(h[0]::restart);
        while ((h[0].state() != TerminalSession.State.RUNNING || h[0].pid() == oldPid) && System.nanoTime() - t1 < 8_000_000_000L) Thread.sleep(5);
        long restartMs = (System.nanoTime() - t1) / 1_000_000;
        R.check("D37", "Kill ends a shell with two background jobs within 600 ms, and Restart brings a new shell up within 1.5 s (a hang-up reaches the shell; zombies are not waited for)",
                killed && killMs < 600 && h[0].state() == TerminalSession.State.RUNNING && restartMs < 1500, "kill=" + killMs + " ms, restart=" + restartMs + " ms");
        SwingUtilities.invokeAndWait(() -> { h[0].close(); f[0].dispose(); });
        svc.processes().shutdown(); svc.scheduler().shutdownNow();
    }

    static void exportOffEdt() throws Exception {
        TerminalSettings st = new TerminalSettings(); st.scrollback = 200_000;
        SessionServices svc = services(st);
        ShellInfo sh = new ShellDetector().detect(st).stream().filter(x -> x.id().equals("bash")).findFirst().orElse(new ShellDetector().detect(st).get(0));
        TerminalSession[] h = new TerminalSession[1]; JFrame[] f = new JFrame[1];
        SwingUtilities.invokeAndWait(() -> { h[0] = new TerminalSession(svc, sh, false, "exp"); f[0] = new JFrame("exp"); f[0].add(h[0].view()); f[0].setSize(1300, 700); f[0].setVisible(true); h[0].start(); });
        long end = System.currentTimeMillis() + 8000; while (h[0].state() != TerminalSession.State.RUNNING && System.currentTimeMillis() < end) Thread.sleep(100);
        Thread.sleep(800);
        sendRaw(h[0], "yes 0123456789abcdef0123456789abcdef0123456789abcdef | head -n 260000; echo export_ready_$((1+1))\n");
        boolean ready = waitText(h[0], "export_ready_2", 1, 150_000);
        // cost of the old behaviour: building the text on the EDT
        long[] syncMs = new long[1]; int[] syncLen = new int[1];
        SwingUtilities.invokeAndWait(() -> { long t0 = System.nanoTime(); syncLen[0] = h[0].exportText().length(); syncMs[0] = (System.nanoTime() - t0) / 1_000_000; });
        // the real export: text is built and the file written in the background while the EDT is probed
        Path out = TMP.resolve("export-big.txt"); Files.deleteIfExists(out);
        PerfTest.EdtProbe probe = new PerfTest.EdtProbe(); probe.start();
        Supplier<String> realSup = onEdt(h[0]::exportTextSupplier);
        boolean[] builtOnEdt = new boolean[] {true}; String[] builder = new String[1];
        Supplier<String> sup = () -> { builtOnEdt[0] = SwingUtilities.isEventDispatchThread(); builder[0] = Thread.currentThread().getName(); return realSup.get(); };
        javax.swing.SwingWorker<Void, Void> w = com.integratedterminal.ui.ExportTask.create(sup, out, false, t -> System.err.println("export failed: " + t));
        w.execute();
        long wend = System.currentTimeMillis() + 90_000; while (!w.isDone() && System.currentTimeMillis() < wend) Thread.sleep(50);
        Thread.sleep(300);
        probe.stop();
        long maxEdtMs = probe.maxUs() / 1000;
        long lines = Files.exists(out) ? Files.lines(out).count() : -1;
        boolean perms = Files.exists(out) && Files.getPosixFilePermissions(out).equals(PosixFilePermissions.fromString("rw-------"));
        R.check("D36", "Exporting a 200,000-line scrollback builds and writes the text off the EDT: the UI thread is never blocked for long, and the file is complete and owner-only",
                ready && w.isDone() && lines >= 190_000 && perms && !builtOnEdt[0] && maxEdtMs < Math.max(150, syncMs[0] / 3),
                "text was built on thread '" + builder[0] + "' (not the EDT); building it on the EDT takes " + syncMs[0] + " ms here for " + syncLen[0] / 1_000_000 + " M chars (grows with window width, CPU speed and output in flight); worst UI-thread delay during ExportTask " + maxEdtMs + " ms; file lines=" + lines);
        Files.deleteIfExists(out);
        SwingUtilities.invokeAndWait(() -> { h[0].close(); f[0].dispose(); });
        svc.processes().shutdown(); svc.scheduler().shutdownNow();
    }

    static void budgetIntegration() throws Exception {
        TerminalSettings st = new TerminalSettings(); st.scrollback = 200_000;
        SessionServices svc = services(st);
        ShellInfo sh = new ShellDetector().detect(st).stream().filter(x -> x.id().equals("bash")).findFirst().orElse(new ShellDetector().detect(st).get(0));
        TerminalSession[] h = new TerminalSession[3];
        SwingUtilities.invokeAndWait(() -> { for (int i = 0; i < 3; i++) { h[i] = new TerminalSession(svc, sh, false, "b" + i); h[i].start(); } });
        Thread.sleep(2500);
        int a = h[0].scrollbackLines(), b = h[1].scrollbackLines(), c = h[2].scrollbackLines();
        SwingUtilities.invokeAndWait(h[0]::close);
        Thread.sleep(300);
        TerminalSession[] again = new TerminalSession[1];
        SwingUtilities.invokeAndWait(() -> { again[0] = new TerminalSession(svc, sh, false, "b3"); again[0].start(); });
        Thread.sleep(1500);
        R.check("D28", "Three tabs asking for 200,000 lines share the 300,000-line budget (200k / 100k / 1k), flag the limit, and closing a tab frees its share",
                a == 200_000 && b == 100_000 && c == 1_000 && h[1].isScrollbackLimited() && !h[0].isScrollbackLimited() && again[0].scrollbackLines() >= 190_000,
                a + "/" + b + "/" + c + " after-close=" + again[0].scrollbackLines());
        SwingUtilities.invokeAndWait(() -> { h[1].close(); h[2].close(); again[0].close(); });
        svc.processes().shutdown(); svc.scheduler().shutdownNow();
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
        boolean grows = widths[1] >= widths[0] - 12 && widths[2] > widths[1] && widths[2] > widths[0]; // +/-12 px: a window manager may resize the test frame slightly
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
