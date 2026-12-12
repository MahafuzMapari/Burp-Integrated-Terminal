package com.integratedterminal.process;

import com.integratedterminal.utils.LoggingManager;
import com.integratedterminal.utils.OsUtil;
import com.pty4j.PtyProcess;
import com.pty4j.PtyProcessBuilder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * Owns every child process of the extension. Processes are only ever started from an argument array
 * (never through string concatenation), only when a caller passes an explicit launch request, and are
 * always cleaned up together with their descendants.
 */
public final class ProcessManager {
    private final LoggingManager log;
    private final Map<UUID, PtyProcess> live = new ConcurrentHashMap<>();
    private final java.util.Set<CompletableFuture<Integer>> pendingKills = ConcurrentHashMap.newKeySet();
    private final ExecutorService pool;
    private final Thread shutdownHook = new Thread(this::killAllNow, "IT-shutdown-hook");
    private volatile boolean closed;

    public ProcessManager(LoggingManager log) {
        this.log = log;
        AtomicInteger n = new AtomicInteger();
        this.pool = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "IT-process-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        try { Runtime.getRuntime().addShutdownHook(shutdownHook); } catch (IllegalStateException | SecurityException ignored) { /* JVM already exiting */ }
    }

    /** Starts a PTY-backed process. {@code argv[0]} must already have been validated by the caller. */
    public PtyProcess start(UUID sessionId, List<String> argv, Path cwd, Map<String, String> env, int cols, int rows) throws IOException {
        if (closed) throw new IOException("The extension is unloading.");
        com.integratedterminal.utils.JnaBootstrap.ensureLoaded();
        if (argv == null || argv.isEmpty()) throw new IOException("No command given.");
        if (cwd == null || !Files.isDirectory(cwd)) throw new IOException("The working directory does not exist.");
        PtyProcessBuilder b = new PtyProcessBuilder(argv.toArray(new String[0]))
                .setEnvironment(env)
                .setDirectory(cwd.toString())
                .setInitialColumns(cols)
                .setInitialRows(rows)
                .setConsole(false)
                .setRedirectErrorStream(true);
        if (OsUtil.isWindows()) b.setUseWinConPty(true);
        PtyProcess p = b.start();
        PtyProcess previous = live.put(sessionId, p);
        if (previous != null && previous != p) killTree(previous);
        log.debug("Started a terminal process for a session.");
        return p;
    }

    /** Completes when the process exits (exit code), without blocking any UI thread. */
    public CompletableFuture<Integer> awaitExit(UUID sessionId, PtyProcess p) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                int code = p.waitFor();
                live.remove(sessionId, p);
                return code;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return -1;
            }
        }, pool);
    }

    /** Terminates the session's process tree; completes with the number of processes that could not be stopped. */
    public CompletableFuture<Integer> terminate(UUID sessionId) {
        PtyProcess p = live.remove(sessionId);
        if (p == null) return CompletableFuture.completedFuture(0);
        CompletableFuture<Integer> f = CompletableFuture.supplyAsync(() -> killTree(p), pool);
        pendingKills.add(f);
        f.whenComplete((r, t) -> pendingKills.remove(f));
        return f;
    }

    public boolean hasChildProcesses(PtyProcess p) {
        try {
            return ProcessHandle.of(p.pid()).map(h -> h.children().findAny().isPresent()).orElse(false);
        } catch (RuntimeException e) {
            return false;
        }
    }

    public int liveCount() { return live.size(); }

    /** Runs a short-lived launcher (used for the Windows UAC hand-off). Output is discarded. */
    public CompletableFuture<Integer> runLauncher(List<String> argv, long timeoutSeconds) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                Process p = new ProcessBuilder(argv)
                        .redirectErrorStream(true)
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        .redirectInput(ProcessBuilder.Redirect.from(nullDevice()))
                        .start();
                if (!p.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                    p.destroyForcibly();
                    return -2;
                }
                return p.exitValue();
            } catch (IOException e) {
                return -1;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return -1;
            }
        }, pool);
    }

    private static java.io.File nullDevice() {
        return new java.io.File(OsUtil.isWindows() ? "NUL" : "/dev/null");
    }

    /** Stops every managed process and the worker pool. Called from the extension unloading handler. */
    public void shutdown() {
        closed = true;
        killAllNow();
        // Let kills that were already queued by session.close() finish before the pool is stopped.
        try {
            CompletableFuture.allOf(pendingKills.toArray(new CompletableFuture<?>[0])).get(6, TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            log.warn("Some processes were still terminating when the extension unloaded.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        pool.shutdownNow();
        try { Runtime.getRuntime().removeShutdownHook(shutdownHook); } catch (IllegalStateException | SecurityException ignored) { /* exiting */ }
    }

    /** Kills every live process tree in parallel so that unloading is not delayed by one slow process. */
    private void killAllNow() {
        java.util.List<Thread> workers = new java.util.ArrayList<>();
        for (Map.Entry<UUID, PtyProcess> e : live.entrySet()) {
            if (live.remove(e.getKey(), e.getValue())) {
                Thread t = new Thread(() -> killTree(e.getValue()), "IT-kill");
                t.setDaemon(true);
                t.start();
                workers.add(t);
            }
        }
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        for (Thread t : workers) {
            long left = TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime());
            if (left <= 0) break;
            try { t.join(left); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); return; }
        }
    }

    /** Graceful stop of the process and all descendants, escalating to a forced kill. Returns survivors. */
    static int killTree(PtyProcess p) {
        List<ProcessHandle> kids;
        try {
            kids = ProcessHandle.of(p.pid()).map(h -> h.descendants().collect(Collectors.toList())).orElse(List.of());
        } catch (RuntimeException e) {
            kids = List.of();
        }
        try { p.destroy(); } catch (RuntimeException ignored) { /* already gone */ }
        for (ProcessHandle k : kids) {
            try { k.destroy(); } catch (RuntimeException ignored) { /* not permitted or gone */ }
        }
        waitUntilDead(p, kids, 1500);
        if (anyAlive(p, kids)) {
            try { p.destroyForcibly(); } catch (RuntimeException ignored) { /* ignore */ }
            for (ProcessHandle k : kids) {
                try { k.destroyForcibly(); } catch (RuntimeException ignored) { /* ignore */ }
            }
            waitUntilDead(p, kids, 700);
        }
        int survivors = p.isAlive() ? 1 : 0;
        for (ProcessHandle k : kids) if (k.isAlive()) survivors++;
        return survivors;
    }

    private static boolean anyAlive(PtyProcess p, List<ProcessHandle> kids) {
        if (p.isAlive()) return true;
        for (ProcessHandle k : kids) if (k.isAlive()) return true;
        return false;
    }

    private static void waitUntilDead(PtyProcess p, List<ProcessHandle> kids, long millis) {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        while (anyAlive(p, kids) && System.nanoTime() < end) {
            try { Thread.sleep(40); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
        }
    }
}
