package com.integratedterminal;

import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Reproduces the situation reported from Burp on macOS: the host JVM runs with jna.boot.library.path pointing
 * at the host's native folder and jna.noclasspath=true, and the host's own JNA copy (in another class loader)
 * has already loaded that library. The extension JAR, in its own isolated class loader, must still start a PTY,
 * and must leave the host's JNA properties untouched. Linux only. Run as a separate JVM (see run-tests.sh).
 */
public final class BurpJnaScenarioTest {
    public static void main(String[] a) throws Exception {
        Path jar = Path.of(a.length > 0 ? a[0] : "IntegratedTerminal.jar");
        Path montoya = Path.of(a.length > 1 ? a[1] : "libs/montoya-api-2026.7-compileonly.jar");
        Path jna = Path.of(a.length > 2 ? a[2] : "libs/jna-5.19.1.jar");
        String arch = System.getProperty("os.arch").contains("aarch64") ? "linux-aarch64" : "linux-x86-64";
        if (!System.getProperty("os.name").toLowerCase().contains("linux")) { System.out.println("[SKIP] Linux-only scenario"); return; }

        Path bootDir = Files.createTempDirectory("fake_burp_native");
        try (ZipFile z = new ZipFile(jna.toFile())) {
            ZipEntry e = z.getEntry("com/sun/jna/" + arch + "/libjnidispatch.so");
            try (InputStream in = z.getInputStream(e)) { Files.copy(in, bootDir.resolve("libjnidispatch.so"), StandardCopyOption.REPLACE_EXISTING); }
        }
        System.setProperty("jna.boot.library.path", bootDir.toString());
        System.setProperty("jna.noclasspath", "true");

        URLClassLoader hostJna = new URLClassLoader(new URL[] {jna.toUri().toURL()}, ClassLoader.getPlatformClassLoader());
        Class.forName("com.sun.jna.Native", true, hostJna); // the host's own JNA claims the boot-path library

        URLClassLoader ext = new URLClassLoader(new URL[] {jar.toUri().toURL(), montoya.toUri().toURL()}, ClassLoader.getPlatformClassLoader());
        Class<?> logC = Class.forName("com.integratedterminal.utils.LoggingManager", true, ext);
        Class<?> pmC = Class.forName("com.integratedterminal.process.ProcessManager", true, ext);
        Object lm = logC.getConstructor(Class.forName("burp.api.montoya.logging.Logging", true, ext)).newInstance((Object) null);
        Object pm = pmC.getConstructor(logC).newInstance(lm);
        Method start = pmC.getMethod("start", UUID.class, List.class, Path.class, Map.class, int.class, int.class);

        boolean started = false; String detail;
        try {
            Process p = (Process) start.invoke(pm, UUID.randomUUID(), List.of("/bin/echo", "PTY_OK"), Path.of("/tmp"), new HashMap<String, String>(), 80, 24);
            started = p.waitFor() == 0; detail = "exit=0";
        } catch (InvocationTargetException ex) {
            Throwable r = ex; while (r.getCause() != null) r = r.getCause();
            detail = r.toString();
        }
        boolean restored = bootDir.toString().equals(System.getProperty("jna.boot.library.path")) && "true".equals(System.getProperty("jna.noclasspath"));
        System.out.println("[" + (started ? "PASS" : "FAIL") + "] J1 PTY starts although the host JVM forces JNA to its own native folder and a host JNA already loaded it -- " + detail);
        System.out.println("[" + (restored ? "PASS" : "FAIL") + "] J2 Host JNA system properties are restored after the bootstrap");
        System.exit(started && restored ? 0 : 1);
    }
}
