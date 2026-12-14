package com.integratedterminal.utils;

import java.util.List;

/** Runs unload/cleanup steps so that one failing step never prevents the others, and every failure is logged. */
public final class Unloader {
    public record Step(String name, Runnable action) { }

    private Unloader() { }

    /** @return the number of steps that failed */
    public static int runAll(LoggingManager log, List<Step> steps) {
        int failed = 0;
        for (Step s : steps) {
            try {
                s.action().run();
            } catch (Throwable t) {
                failed++;
                log.error("Unload step failed: " + s.name(), t);
            }
        }
        return failed;
    }
}
