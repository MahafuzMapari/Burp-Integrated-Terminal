package com.integratedterminal.terminal;
import com.integratedterminal.config.*; import com.integratedterminal.theme.*;
import com.jediterm.core.util.TermSize; import com.jediterm.terminal.TtyConnector;
import java.io.*; import java.util.*; import java.util.concurrent.*; import java.nio.charset.*;
public class EmulatorFuzzTest {
  /** Feeds a byte array to the emulator, then a marker, then idles. */
  static final class Feed implements TtyConnector {
    final byte[] data; int pos; volatile boolean closed;
    Feed(byte[] d) { data = d; }
    public boolean init(com.jediterm.terminal.Questioner q) { return true; }
    public void close() { closed = true; }
    public String getName() { return "fuzz"; }
    public int read(char[] buf, int off, int len) throws IOException {
      if (pos >= data.length) { try { Thread.sleep(50); } catch (InterruptedException e) { throw new InterruptedIOException(); } return 0; }
      int n = Math.min(len, Math.min(4096, data.length - pos));
      String s = new String(data, pos, n, StandardCharsets.ISO_8859_1); pos += n; s.getChars(0, s.length(), buf, off); return s.length();
    }
    public void write(byte[] b) { }
    public void write(String s) { }
    public boolean isConnected() { return !closed; }
    public int waitFor() { return 0; }
    public boolean ready() { return pos < data.length; }
    public void resize(TermSize s) { }
  }
  public static void main(String[] a) throws Exception {
    int from = Integer.parseInt(a[0]), to = Integer.parseInt(a[1]), kb = Integer.parseInt(a[2]);
    List<String> failures = new ArrayList<>();
    Thread.setDefaultUncaughtExceptionHandler((t, e) -> { StringWriter w = new StringWriter(); e.printStackTrace(new PrintWriter(w)); lastCrash = w.toString(); });
    for (int seed = from; seed < to; seed++) {
      byte[] rnd = new byte[kb * 1024]; new Random(seed).nextBytes(rnd);
      byte[] all = concat(rnd, "\033c\033(B\017\ncheckpoint_reached\n".getBytes());
      lastCrash = null;
      TerminalEmulator em = new TerminalEmulator(new TerminalSettings(), new ThemeManager(() -> true));
      javax.swing.SwingUtilities.invokeAndWait(() -> { });
      Feed feed = new Feed(all);
      em.attachConnector(feed);
      long end = System.currentTimeMillis() + 20000; boolean ok = false;
      while (System.currentTimeMillis() < end) { if (em.exportText().contains("checkpoint_reached")) { ok = true; break; } if (lastCrash != null) break; Thread.sleep(50); }
      if (!ok) {
        StringBuilder alive = new StringBuilder();
        for (Thread t : Thread.getAllStackTraces().keySet()) if (t.getName().startsWith("TerminalEmulator")) alive.append(t.getName()).append(' ');
        String ex = em.exportText(); String tail = ex.substring(Math.max(0, ex.length() - 120)).replace("\n", "|");
        failures.add("seed " + seed + (lastCrash != null ? " CRASH: " + lastCrash.lines().limit(8).reduce("", (x, y) -> x + " | " + y.trim()) : " (no crash seen)")
            + " consumed=" + feed.pos + "/" + all.length + " emulatorThreads=[" + alive + "] screenTail=[" + tail + "]");
      }
      em.dispose();
    }
    System.out.println("[" + (failures.isEmpty() ? "PASS" : "FAIL") + "] E1 Seeded random binary output (" + kb + " KB each, seeds " + from + ".." + (to - 1)
        + ") never leaves the emulator unable to show later output: failures=" + failures.size());
    failures.forEach(System.out::println);
    System.exit(failures.isEmpty() ? 0 : 1);
  }
  static volatile String lastCrash;
  static byte[] concat(byte[] x, byte[] y) { byte[] r = Arrays.copyOf(x, x.length + y.length); System.arraycopy(y, 0, r, x.length, y.length); return r; }
}
