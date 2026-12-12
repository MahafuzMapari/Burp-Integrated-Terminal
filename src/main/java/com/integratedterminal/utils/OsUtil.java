package com.integratedterminal.utils;

import java.util.Locale;

/** Minimal operating-system detection. */
public final class OsUtil {
    public enum Family { WINDOWS, MAC, LINUX, OTHER }

    private static final Family CURRENT = detect();

    private OsUtil() { }

    private static Family detect() {
        String n = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (n.contains("win")) return Family.WINDOWS;
        if (n.contains("mac") || n.contains("darwin")) return Family.MAC;
        if (n.contains("linux") || n.contains("nix") || n.contains("bsd")) return Family.LINUX;
        return Family.OTHER;
    }

    public static Family family() { return CURRENT; }
    public static boolean isWindows() { return CURRENT == Family.WINDOWS; }
    public static boolean isMac() { return CURRENT == Family.MAC; }
    public static boolean isUnixLike() { return CURRENT != Family.WINDOWS; }
}
