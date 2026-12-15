# PERFORMANCE.md

**Scope and honesty.** All numbers were measured on a small Linux sandbox (**1 vCPU**, 4 GB RAM, software-rendered virtual display, JDK 21), running the extension in its own test JVM, **not inside Burp Suite and not on Windows or macOS**. On this machine "% of one core" is also "% of the whole computer", which makes it a demanding case; a typical multi-core laptop will show a lower share. Treat the figures as relative evidence, not guarantees. Raw output: `docs/perf-output-linux.txt`. Reproduce with `bash build.sh && bash run-tests.sh` (and the `PerfTest` / `MemTest` classes in `src/test`).

## Summary
| Question | Result |
|---|---|
| Does it burden Burp when I am not using it? | **No.** 16 open, idle tabs while you are on another Burp tab: **0.33 %** of one core (0.27 % with nothing started) |
| Cost while the terminal is on screen and idle | **about 1.1 to 1.9 %** of one core (cursor blink + repaint timer of the one visible terminal) |
| Does heavy output freeze Burp's UI? | UI-thread delay while 4 tabs flood output: **p99 about 1 to 6 ms**; occasional single stalls up to **7 to 110 ms** across runs on this 1-core machine. Flooding itself uses nearly a whole core for parsing, as expected |
| Memory per tab | **about 700 bytes per scrollback line**: 10,000 lines (default) is about 6 MB; 200,000 lines is about 137 MB |
| Can many tabs exhaust Burp's heap? | **No.** All tabs share a **300,000-line scrollback budget (about 210 MB worst case)** |
| Leaks when opening/closing tabs? | **None measured:** 40 cycles left heap, threads, file descriptors and child processes unchanged |
| Shutdown | about **90 ms** with 16 running tabs; no shell survived (3 clean runs) |

## 1. Idle cost (each row = 15 s, shells idle at a prompt)
| Started tabs | CPU, % of one core | Heap after GC | JVM threads | Open fds |
|---|---|---|---|---|
| 0 (default tab not started) | 0.27 | 4 MB | 11 | 33 |
| 1 | 1.87 | 5 MB | 20 | 36 |
| 4 | 1.73 | 5 MB | 32 | 45 |
| 8 | 1.20 | 5 MB | 48 | 57 |
| 16 | 1.13 | 6 MB | 79 | 81 |
| **16, user on another Burp tab** | **0.33** | 6 MB | 79 | 81 |

Each tab costs about 4 threads (reader, process waiter, JediTerm helpers) and 3 file descriptors; heap is dominated by scrollback, not by the tab itself.

## 2. What was found and fixed (before to after)
| Finding | Before | After |
|---|---|---|
| JediTerm runs a 50 frames/s Swing timer for **every** terminal, even hidden ones. With 16 tabs that is about 800 UI-thread events per second while you are in another Burp tab. | idle CPU 1.5 to 2.7 % regardless of what was on screen | timer **paused whenever the terminal is not showing**, resumed with a repaint; visible terminal capped at 30 fps; hidden: 0.33 % (tests D26, D27 prove pause/resume and that hidden output is still captured) |
| Status poller scanned the whole process table per tab per second | 2.5 ms per call (479 processes), i.e. 40 ms/s at 16 tabs | **0.01 ms** per call on Linux (reads `/proc/<pid>/task/<pid>/children`); other OSes use the portable scan; cadence is 1 s for the visible tab, 4 s for other tabs, 15 s while the extension tab is hidden |
| UI stall under a 4-tab output flood | p99 4.6 ms, worst 74.5 ms | p99 0.7 to 6 ms, worst 7 to 110 ms (varies run to run; not a clear improvement, just no regression) |
| Scrollback memory could reach about 137 MB per tab (about 2.2 GB for 16 tabs) | unbounded by tab count | shared 300,000-line budget; a tab always gets at least 1,000 lines; status bar and Settings explain when a tab was limited (tests A25, D28) |
| Installed-font enumeration (seconds on machines with hundreds of fonts) could block the UI thread on the first session | on the UI thread | prefetched on a background thread at load |

**Output guard cost.** The `OutputGuard` state machine examines every output character. In the 60 MB single-tab flood the run time went from about 7.0 s to about 7.8 s (about 10 %); idle cost is unchanged. In return, an endless unterminated control string no longer grows memory (5 to 7 MB heap after more than 500 million characters, versus 219 MB and rising in 8 s before).

**Round 2 measurements.** Idle process-wait threads (8 idle tabs, 10 s): 0 microseconds of CPU, so idle sessions do not poll. Killing a shell with background jobs: 1,568 ms before, 11 to 14 ms after (PTY hang-up first, zombies not waited for). Kill button 6 to 8 ms, Restart 22 to 32 ms. Exporting a 200,000-line scrollback runs entirely on a background thread (building the text on the UI thread would take about 50 to 120 ms here). The status poll's error path is throttled to one log line per minute.

## 3. Scrollback memory (60 MB of 64-character lines pushed through one tab)
| Scrollback setting | Extra heap | Bytes per line |
|---|---|---|
| 1,000 | about 0 MB | n/a |
| 10,000 (default) | 6 MB | about 630 |
| 50,000 | 33 MB | about 690 |
| 200,000 (maximum) | 137 MB | about 720 |

## 4. Heavy output
Four tabs ran `yes` continuously for 20 s on a single-core machine: the JVM used about 96 % of the core to parse the output (it must, to keep every tab's screen correct), the UI thread stayed responsive (p99 about 6 ms in the final run), and CPU fell to about 1 % six seconds after the floods were interrupted. On a multi-core machine the parsing runs on separate emulator threads, so the UI thread is less contended.

## 5. Leak check
40 cycles of "create tab, start shell, close tab" (after a 3-cycle warm-up): heap 5 to 4 MB, threads 18 to 18, file descriptors 33 to 33, child processes 0 to 0.

## 6. Not measured / limits of this data
Real Burp (its own heap, other extensions, GPU rendering); Windows and macOS (process listing and ConPTY cost differ; on those systems the status poll still uses the portable scan, about 2 to 10 ms per call, so it runs at most once per second for the visible tab only); hours-long endurance; very wide windows (memory per line grows with width). If Burp feels slow, closing unused tabs and keeping scrollback modest are the two levers that matter.
