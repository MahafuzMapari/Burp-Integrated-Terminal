package com.integratedterminal.shell;

import java.nio.file.Path;
import java.util.List;

/** A shell that has been detected and validated. Launched only as executable + argument array. */
public record ShellInfo(String id, String displayName, ShellKind kind, Path executable, List<String> args) {
    public ShellInfo {
        args = List.copyOf(args);
    }

    public List<String> commandLine() {
        java.util.ArrayList<String> c = new java.util.ArrayList<>();
        c.add(executable.toString());
        c.addAll(args);
        return c;
    }

    @Override public String toString() { return displayName; }
}
