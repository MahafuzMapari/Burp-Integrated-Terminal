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
public class ProcessManager {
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

    /**
     * Completes when the process exits (exit code), without blocking any UI thread. The returned future <b>never</b>
     * completes exceptionally: if waiting fails for any reason (unexpected runtime exception, interrupted thread, the
     * worker pool already shut down) the error is logged and the future completes with the sentinel exit code {@code -1},
     * so every session is guaranteed to reach a terminal state.
     */
    public CompletableFuture<Integer> awaitExit(UUID sessionId, PtyProcess p) {
        try {
            return CompletableFuture.supplyAsync(() -> {
                        try {
                            return p.waitFor();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return -1;
                        }
                    }, pool)
                    .exceptionally(t -> {
                        log.error("Waiting for a terminal process failed", t);
                        return -1;
                    })
                    .whenComplete((code, t) -> live.remove(sessionId, p));
        } catch (java.util.concurrent.RejectedExecutionException e) { // pool already shut down (unloading)
            log.error("Could not wait for a terminal process", e);
            live.remove(sessionId, p);
            return CompletableFuture.completedFuture(-1);
        }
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
        if (OsUtil.family() == OsUtil.Family.LINUX) {
            // O(1) on Linux: the kernel lists a task's children directly (needs CONFIG_PROC_CHILDREN, common).
            // A non-empty list is definitive; for an empty list or a missing file we fall back to the portable scan.
            try {
                long pid = p.pid();
                String kids = Files.readString(Path.of("/proc", Long.toString(pid), "task", Long.toString(pid), "children"));
                if (!kids.isBlank()) return true;
                return false;
            } catch (IOException | RuntimeException ignored) { /* fall through to the portable path */ }
        }
        try {
            return ProcessHandle.of(p.pid()).map(h -> h.children().findAny().isPresent()).orElse(false);
        } catch (RuntimeException e) {
            return false;
        }
    }

    public int liveCount() { return live.size(); }

    /** Ids of sessions that currently have a managed process (diagnostics and tests). */
    public java.util.Set<UUID> liveIds() { return java.util.Set.copyOf(live.keySet()); }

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

    /**
     * Stops the process and all descendants. Order matters:
     * <ol>
     *   <li>close the PTY: the kernel then hangs up the session, which makes an interactive shell exit within milliseconds and
     *       makes it hang up its background jobs (interactive shells <em>ignore</em> the SIGTERM that {@code destroy()} sends);</li>
     *   <li>{@code destroy()} for the shell and every descendant found beforehand (SIGTERM, covers programs that survive a hang-up);</li>
     *   <li>after a grace period, a forced kill.</li>
     * </ol>
     * A process that has been killed but not yet reaped by its parent (a zombie) is treated as gone.
     * @return the number of processes that could not be stopped
     */
    static int killTree(PtyProcess p) {
        List<ProcessHandle> kids;
        try {
            kids = ProcessHandle.of(p.pid()).map(h -> h.descendants().collect(Collectors.toList())).orElse(List.of());
        } catch (RuntimeException e) {
            kids = List.of();
        }
        closeQuietly(p.getOutputStream());
        closeQuietly(p.getInputStream());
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
        int survivors = alive(p) ? 1 : 0;
        for (ProcessHandle k : kids) if (alive(k)) survivors++;
        return survivors;
    }

    private static void closeQuietly(java.io.Closeable c) {
        try { if (c != null) c.close(); } catch (IOException | RuntimeException ignored) { /* the process is being stopped anyway */ }
    }

    private static boolean alive(PtyProcess p) {
        return p.isAlive() && !isZombie(p.pid());
    }

    private static boolean alive(ProcessHandle h) {
        return h.isAlive() && !isZombie(h.pid());
    }

    /** Linux only: state 'Z' in /proc/&lt;pid&gt;/stat. A zombie has exited and only waits for its parent to collect it. */
    private static boolean isZombie(long pid) {
        if (OsUtil.family() != OsUtil.Family.LINUX) return false;
        try {
            String stat = Files.readString(Path.of("/proc", Long.toString(pid), "stat"));
            int close = stat.lastIndexOf(')');
            return close > 0 && close + 2 < stat.length() && stat.charAt(close + 2) == 'Z';
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static boolean anyAlive(PtyProcess p, List<ProcessHandle> kids) {
        if (alive(p)) return true;
        for (ProcessHandle k : kids) if (alive(k)) return true;
        return false;
    }

    private static void waitUntilDead(PtyProcess p, List<ProcessHandle> kids, long millis) {
        // Only runs while a tab is being closed. Back off from 10 ms to 100 ms: quick exits are noticed within 10 ms and a slow
        // one costs about a dozen wakeups instead of dozens. (Idle sessions never poll: they block in waitFor().)
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        long pause = 10;
        while (anyAlive(p, kids) && System.nanoTime() < end) {
            try { Thread.sleep(pause); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
            pause = Math.min(pause * 2, 100);
        }
    }
}
