package com.integratedterminal;

import java.util.ArrayList;
import java.util.List;

/** Collects test outcomes and prints them as they happen. Status values: PASS, FAIL, INFO (observation / known limitation). */
public final class TestResults {
    private final List<String[]> rows = new ArrayList<>();
    private int pass, fail, info;

    public synchronized void check(String id, String name, boolean ok, String detail) {
        rows.add(new String[] {id, name, ok ? "PASS" : "FAIL", detail});
        if (ok) pass++; else fail++;
        System.out.println("[" + (ok ? "PASS" : "FAIL") + "] " + id + " " + name + (detail.isEmpty() ? "" : "  -- " + detail));
    }

    public synchronized void info(String id, String name, String detail) {
        rows.add(new String[] {id, name, "INFO", detail});
        info++;
        System.out.println("[INFO] " + id + " " + name + "  -- " + detail);
    }

    public int failures() { return fail; }

    public void summary() {
        System.out.println("\n=== SUMMARY: " + pass + " passed, " + fail + " failed, " + info + " informational ===");
        System.out.println("\n| ID | Test | Result | Detail |\n|---|---|---|---|");
        for (String[] r : rows) System.out.println("| " + r[0] + " | " + r[1] + " | " + r[2] + " | " + r[3].replace("|", "\\|").replace("\n", " ") + " |");
    }
}
