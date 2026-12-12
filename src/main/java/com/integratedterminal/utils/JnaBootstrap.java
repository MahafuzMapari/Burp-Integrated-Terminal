package com.integratedterminal.utils;

import java.util.HashMap;
import java.util.Map;

/**
 * Initialises this extension's own copy of JNA even when the host JVM has been told to use only a native
 * library from a fixed directory.
 *
 * <p>Burp Suite starts its JVM with {@code jna.boot.library.path} pointing at its own native folder and (as
 * observed on macOS) with {@code jna.noclasspath=true}. JNA then tries to load the library from that
 * folder; the JVM refuses to load the same native file in a second class loader, JNA swallows that failure,
 * and with {@code noclasspath} it gives up with "Unable to locate JNA native support library".
 *
 * <p>JNA reads those properties once, when its {@code Native} class initialises. This class therefore
 * overrides them for the duration of that single initialisation, so that JNA unpacks the library bundled in
 * this JAR to a unique temporary file, and then restores the host's original values immediately. If JNA is
 * already initialised in this class loader the call is a no-op.
 */
public final class JnaBootstrap {
    private static final String[] KEYS = {
        "jna.boot.library.path", "jna.boot.library.name", "jna.noclasspath", "jna.nosys", "jna.nounpack"
    };
    private static boolean ready;

    private JnaBootstrap() { }

    /** @throws UnsatisfiedLinkError / ExceptionInInitializerError when the native library cannot be loaded at all */
    public static synchronized void ensureLoaded() {
        if (ready) return;
        Map<String, String> saved = new HashMap<>();
        for (String k : KEYS) saved.put(k, System.getProperty(k));
        try {
            System.clearProperty("jna.boot.library.path");
            System.clearProperty("jna.boot.library.name");
            System.setProperty("jna.noclasspath", "false");
            System.setProperty("jna.nounpack", "false");
            System.setProperty("jna.nosys", "true");
            Class.forName("com.sun.jna.Native", true, JnaBootstrap.class.getClassLoader());
            ready = true;
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("JNA classes are missing from the extension JAR", e);
        } finally {
            for (Map.Entry<String, String> e : saved.entrySet()) {
                if (e.getValue() == null) System.clearProperty(e.getKey()); else System.setProperty(e.getKey(), e.getValue());
            }
        }
    }
}
