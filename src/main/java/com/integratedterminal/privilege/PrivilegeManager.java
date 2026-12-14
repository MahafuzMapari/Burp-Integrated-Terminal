package com.integratedterminal.privilege;

import com.integratedterminal.shell.ShellInfo;
import com.integratedterminal.utils.OsUtil;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Plans privilege elevation using only legitimate OS mechanisms. This class never reads, prompts for,
 * stores or forwards a password: sudo prompts on the PTY itself and Windows uses the UAC consent UI.
 */
public final class PrivilegeManager {

    public enum Mode {
        /** sudo is launched inside the session's PTY (Linux/macOS). */
        EMBEDDED_SUDO,
        /** A separate UAC-elevated window is opened; it cannot be embedded or tracked (Windows). */
        EXTERNAL_WINDOW,
        /** Burp itself already runs elevated, so every session already is. */
        ALREADY_ELEVATED,
        UNAVAILABLE
    }

    public record ElevationPlan(Mode mode, List<String> command, String explanation) { }

    private static final String[] SUDO_LOCATIONS = {"/usr/bin/sudo", "/bin/sudo", "/usr/local/bin/sudo", "/usr/sbin/sudo"};

    /** Minimal JNA binding; true only when the current process token is elevated. */
    private interface WinShell extends com.sun.jna.win32.StdCallLibrary {
        WinShell INSTANCE = com.sun.jna.Native.load("shell32", WinShell.class);
        int IsUserAnAdmin();
    }

    private volatile Boolean burpElevated;

    public boolean isBurpElevated() {
        Boolean cached = burpElevated;
        if (cached != null) return cached;
        boolean v = detectElevated();
        burpElevated = v;
        return v;
    }

    private boolean detectElevated() {
        try {
            if (OsUtil.isWindows()) {
                com.integratedterminal.utils.JnaBootstrap.ensureLoaded();
                return WinShell.INSTANCE.IsUserAnAdmin() != 0;
            }
            Optional<String> user = ProcessHandle.current().info().user();
            if (user.isPresent()) return "root".equals(user.get());
            return "root".equals(System.getProperty("user.name"));
        } catch (Throwable t) {
            return false;
        }
    }

    public ElevationPlan plan(ShellInfo shell) {
        if (isBurpElevated()) {
            return new ElevationPlan(Mode.ALREADY_ELEVATED, List.of(),
                    "Burp Suite is already running with elevated privileges, so every terminal session is already elevated.");
        }
        Optional<String> untrusted = OsUtil.isWindows()
                ? com.integratedterminal.security.SecurityPolicy.validateForElevationWindows(shell.executable().toString(),
                        com.integratedterminal.security.SecurityPolicy.windowsTrustedRoots())
                : com.integratedterminal.security.SecurityPolicy.validateForElevationUnix(shell.executable());
        if (untrusted.isPresent()) {
            return new ElevationPlan(Mode.UNAVAILABLE, List.of(),
                    "For safety, administrator/root sessions only start shells that ordinary users cannot modify (system locations). "
                  + untrusted.get() + " Choose a system shell from the list (for example Bash, Zsh or System default), or open this shell without elevation.");
        }
        if (OsUtil.isWindows()) {
            String sysRoot = System.getenv("SystemRoot") == null ? "C:\\Windows" : System.getenv("SystemRoot");
            Path sudoExe = Path.of(sysRoot, "System32", "sudo.exe");
            Path ps = Path.of(sysRoot, "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
            int setting = readDword("SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Sudo", "Enabled", 0);   // missing = disabled
            int policy = readDword("SOFTWARE\\Policies\\Microsoft\\Windows\\Sudo", "Enabled", 3);           // missing = no cap
            return planWindows(shell, sudoExe.toString(), Files.isExecutable(sudoExe), setting, policy,
                    ps.toString(), Files.isExecutable(ps));
        }
        Path sudo = null;
        for (String s : SUDO_LOCATIONS) {
            Path p = Path.of(s);
            if (Files.isExecutable(p)) { sudo = p; break; }
        }
        if (sudo == null) {
            return new ElevationPlan(Mode.UNAVAILABLE, List.of(), "sudo was not found in a standard system location.");
        }
        List<String> argv = new ArrayList<>();
        argv.add(sudo.toString());
        argv.add("--");
        argv.addAll(shell.commandLine());
        return new ElevationPlan(Mode.EMBEDDED_SUDO, argv,
                "The shell is started through sudo inside this terminal tab. sudo will ask for your password in the terminal; "
              + "this extension never sees, stores or forwards it. Your sudoers policy decides whether elevation is allowed.");
    }

    /**
     * Windows elevation plan (pure function, unit-tested on every OS).
     * <ul>
     *  <li>Windows 11 24H2+ ships Microsoft's {@code sudo.exe}. When its machine setting and policy both allow Inline
     *      mode (registry value 3), {@code sudo --inline <shell>} runs the elevated shell in the current console, which
     *      is this tab's pseudo-console, after a normal UAC prompt. Burp never changes the sudo setting.</li>
     *  <li>Otherwise a separate UAC-elevated window is opened (Windows cannot host an elevated console in a
     *      non-elevated process).</li>
     * </ul>
     */
    public static ElevationPlan planWindows(ShellInfo shell, String sudoPath, boolean sudoExists, int settingMode,
                                            int policyMode, String powershellPath, boolean powershellExists) {
        int effective = Math.min(Math.min(settingMode, 3), Math.min(policyMode, 3));
        if (sudoExists && effective >= 3) {
            List<String> argv = new ArrayList<>();
            argv.add(sudoPath);
            argv.add("--inline");
            argv.addAll(shell.commandLine());
            return new ElevationPlan(Mode.EMBEDDED_SUDO, argv,
                    "The shell will start inside this tab through Windows' built-in sudo (Inline mode, which is enabled on this machine) "
                  + "after a UAC prompt. Burp never sees credentials and never changes the sudo setting.\n\n"
                  + "Microsoft warns that in Inline mode other programs running as your user may be able to send input to the elevated shell. "
                  + "Use this only on a machine you trust.");
        }
        String why;
        if (!sudoExists) why = "Windows sudo is not installed (it needs Windows 11 24H2 or later).";
        else if (effective <= 0) why = "Windows sudo is turned off.";
        else why = "Windows sudo is not set to Inline mode (it would open a separate window or block input).";
        String how = sudoExists
                ? "\n\nTo get elevated sessions inside Burp: Windows Settings > System > For developers > Enable sudo, "
                  + "then choose Inline (or run \"sudo config --enable normal\" in an administrator prompt). "
                  + "Microsoft documents security risks of Inline mode; Burp does not change this setting for you."
                : "";
        if (!powershellExists) {
            return new ElevationPlan(Mode.UNAVAILABLE, List.of(), why + " Windows PowerShell, needed to request UAC elevation, was not found.");
        }
        StringBuilder cmd = new StringBuilder("Start-Process -FilePath ").append(psQuote(shell.executable().toString()));
        if (!shell.args().isEmpty()) {
            StringBuilder a = new StringBuilder();
            for (String x : shell.args()) { if (a.length() > 0) a.append(','); a.append(psQuote(x)); }
            cmd.append(" -ArgumentList ").append(a);
        }
        cmd.append(" -Verb RunAs");
        List<String> argv = new ArrayList<>(List.of(powershellPath, "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden",
                "-Command", cmd.toString()));
        return new ElevationPlan(Mode.EXTERNAL_WINDOW, argv,
                why + " An elevated session therefore opens in a separate window after you approve the UAC prompt. "
              + "That window is not embedded in Burp and cannot be tracked or closed from here." + how);
    }

    private static int readDword(String key, String name, int fallback) {
        try {
            com.integratedterminal.utils.JnaBootstrap.ensureLoaded();
            return com.sun.jna.platform.win32.Advapi32Util.registryGetIntValue(
                    com.sun.jna.platform.win32.WinReg.HKEY_LOCAL_MACHINE, key, name);
        } catch (Throwable t) {
            return fallback;
        }
    }

    /** True when a root-owned process exists below the given session root process (best-effort verification). */
    public boolean observeRootDescendant(long pid) {
        try {
            return ProcessHandle.of(pid).map(h -> h.descendants()
                    .anyMatch(d -> d.info().user().map("root"::equals).orElse(false))).orElse(false);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Single-quotes a value for PowerShell by doubling embedded single quotes. */
    public static String psQuote(String s) {
        return "'" + s.replace("'", "''") + "'";
    }
}
