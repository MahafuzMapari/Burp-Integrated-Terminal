package com.integratedterminal.shell;

import com.integratedterminal.config.TerminalSettings;
import com.integratedterminal.security.SecurityPolicy;
import com.integratedterminal.utils.OsUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Detects installed shells. Only absolute, validated executables are ever returned. */
public class ShellDetector {
    private volatile List<String> rejections = List.of();

    /** Why existing shell programs were not offered during the last {@link #detect} (for user-visible diagnostics). */
    public List<String> lastRejections() { return rejections; }

    /** Plain-language description of the prerequisite for this operating system. */
    public String describeRequirement() {
        if (OsUtil.isWindows()) {
            return "Integrated Terminal needs a shell installed on this computer: Command Prompt (cmd.exe in the Windows System32 folder) "
                 + "or Windows PowerShell (System32\\WindowsPowerShell\\v1.0\\powershell.exe). PowerShell 7+ (pwsh.exe in Program Files) is optional.";
        }
        return "Integrated Terminal needs a shell installed on this computer: bash or zsh (or another shell listed in /etc/shells), "
             + "for example /bin/bash, /usr/bin/bash, /bin/zsh or /bin/sh. The shell must be a regular executable that is not writable by other users.";
    }

    public List<ShellInfo> detect(TerminalSettings settings) {
        List<String> rejected = new ArrayList<>();
        rejectionSink.set(rejected);
        Map<String, ShellInfo> found = new LinkedHashMap<>();
        if (OsUtil.isWindows()) detectWindows(found); else detectUnix(found);
        addCustom(settings, found);
        rejections = List.copyOf(rejected);
        rejectionSink.remove();
        return new ArrayList<>(found.values());
    }

    public ShellInfo pickDefault(TerminalSettings settings, List<ShellInfo> shells) {
        if (shells.isEmpty()) return null;
        for (ShellInfo s : shells) if (s.id().equals(settings.defaultShellId)) return s;
        // Prefer the platform's native default when nothing is configured.
        if (OsUtil.isWindows()) {
            for (ShellInfo s : shells) if (s.kind() == ShellKind.WINDOWS_POWERSHELL) return s;
        } else {
            for (ShellInfo s : shells) if (s.kind() == ShellKind.SYSTEM_DEFAULT) return s;
        }
        return shells.get(0);
    }

    // ---- Windows -------------------------------------------------------------------------------

    private void detectWindows(Map<String, ShellInfo> out) {
        String sysRoot = envOr("SystemRoot", "C:\\Windows");
        Path cmd = null;
        String comspec = System.getenv("COMSPEC");
        if (comspec != null && comspec.toLowerCase().endsWith("cmd.exe")) cmd = Path.of(comspec);
        if (cmd == null || SecurityPolicy.validateExecutable(cmd).isPresent()) cmd = Path.of(sysRoot, "System32", "cmd.exe");
        add(out, "cmd", "Command Prompt (cmd)", ShellKind.CMD, cmd, List.of());

        add(out, "powershell", "Windows PowerShell", ShellKind.WINDOWS_POWERSHELL,
                Path.of(sysRoot, "System32", "WindowsPowerShell", "v1.0", "powershell.exe"), List.of("-NoLogo"));

        List<Path> pwsh = new ArrayList<>();
        String pf = System.getenv("ProgramFiles");
        if (pf != null) {
            pwsh.add(Path.of(pf, "PowerShell", "7", "pwsh.exe"));
            pwsh.add(Path.of(pf, "PowerShell", "7-preview", "pwsh.exe"));
        }
        String path = System.getenv("PATH");
        if (path != null) {
            for (String dir : path.split(java.io.File.pathSeparator)) {
                if (dir.isBlank()) continue;
                try { pwsh.add(Path.of(dir.strip(), "pwsh.exe")); } catch (RuntimeException ignored) { /* bad PATH entry */ }
            }
        }
        for (Path p : pwsh) {
            if (p.isAbsolute() && SecurityPolicy.validateExecutable(p).isEmpty()) {
                add(out, "pwsh", "PowerShell 7+", ShellKind.POWERSHELL_7, p, List.of("-NoLogo"));
                break;
            }
        }
    }

    // ---- Linux / macOS -------------------------------------------------------------------------

    private void detectUnix(Map<String, ShellInfo> out) {
        List<String> args = OsUtil.isMac() ? List.of("-l") : List.of();
        List<Path> listed = readEtcShells();
        Path bash = firstValid(listed, "bash", "/bin/bash", "/usr/bin/bash", "/usr/local/bin/bash", "/opt/homebrew/bin/bash");
        Path zsh = firstValid(listed, "zsh", "/bin/zsh", "/usr/bin/zsh", "/usr/local/bin/zsh", "/opt/homebrew/bin/zsh");
        if (bash != null) add(out, "bash", "Bash", ShellKind.BASH, bash, args);
        if (zsh != null) add(out, "zsh", "Zsh", ShellKind.ZSH, zsh, args);

        Path def = null;
        String env = System.getenv("SHELL");
        if (env != null && !env.isBlank()) {
            try { def = Path.of(env); } catch (RuntimeException ignored) { /* invalid */ }
        }
        if (def == null || SecurityPolicy.validateExecutable(def).isPresent()) {
            def = firstValid(listed, "sh", "/bin/sh", "/usr/bin/sh");
        }
        if (def != null) add(out, "default", "System default (" + def.getFileName() + ")", ShellKind.SYSTEM_DEFAULT, def, args);
    }

    private List<Path> readEtcShells() {
        List<Path> r = new ArrayList<>();
        Path f = Path.of("/etc/shells");
        if (!Files.isReadable(f)) return r;
        try {
            for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
                String t = line.strip();
                if (t.isEmpty() || t.startsWith("#")) continue;
                try { Path p = Path.of(t); if (p.isAbsolute()) r.add(p); } catch (RuntimeException ignored) { /* skip */ }
            }
        } catch (IOException | RuntimeException ignored) { /* fall back to well-known paths */ }
        return r;
    }

    private Path firstValid(List<Path> listed, String name, String... fallbacks) {
        for (Path p : listed) {
            if (p.getFileName() != null && p.getFileName().toString().equals(name)) {
                var err = SecurityPolicy.validateExecutable(p);
                if (err.isEmpty()) return p;
                reject(p, err.get());
            }
        }
        for (String s : fallbacks) {
            Path p = Path.of(s);
            var err = SecurityPolicy.validateExecutable(p);
            if (err.isEmpty()) return p;
            reject(p, err.get());
        }
        return null;
    }

    // ---- common --------------------------------------------------------------------------------

    private void addCustom(TerminalSettings s, Map<String, ShellInfo> out) {
        if (s.customShellPath == null || s.customShellPath.isBlank()) return;
        try {
            Path p = Path.of(s.customShellPath);
            var err = SecurityPolicy.validateExecutable(p);
            if (err.isEmpty()) {
                out.put("custom", new ShellInfo("custom", "Custom (" + p.getFileName() + ")", ShellKind.CUSTOM, p, List.of()));
            } else {
                reject(p, "custom shell refused: " + err.get());
            }
        } catch (RuntimeException ignored) { /* invalid custom path is simply not offered */ }
    }

    private final ThreadLocal<List<String>> rejectionSink = new ThreadLocal<>();

    private void reject(Path p, String reason) {
        List<String> sink = rejectionSink.get();
        if (sink != null && Files.exists(p)) sink.add(p + ": " + reason); // only report programs that exist but were refused
    }

    private void add(Map<String, ShellInfo> out, String id, String name, ShellKind kind, Path p, List<String> args) {
        var err = SecurityPolicy.validateExecutable(p);
        if (err.isEmpty()) out.put(id, new ShellInfo(id, name, kind, p, args));
        else reject(p, err.get());
    }

    private static String envOr(String k, String d) { String v = System.getenv(k); return v == null || v.isBlank() ? d : v; }
}
