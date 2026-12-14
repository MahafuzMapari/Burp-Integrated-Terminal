package com.integratedterminal.terminal;

import com.integratedterminal.TestResults;

import javax.swing.AbstractButton;
import javax.swing.JDialog;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.datatransfer.StringSelection;
import java.util.concurrent.atomic.AtomicReference;

/** Paste-protection tests (package-private handler, real clipboard and real dialogs under Xvfb). */
public final class HandlerTest {
    private HandlerTest() { }

    public static void run(TestResults r) throws Exception {
        JPanel owner = new JPanel();
        ConfirmingCopyPasteHandler h = new ConfirmingCopyPasteHandler(owner);

        setClip("ls -la\u001b[201~; id");
        String single = onEdt(() -> h.getContents(false));
        r.check("P1", "Single-line paste has ESC/control characters stripped (bracketed-paste break-out)",
                single != null && single.indexOf('\u001b') < 0 && single.contains("ls -la"), String.valueOf(single).replace("\u001b", "<ESC>"));

        setClip("echo one\necho two");
        String cancelled = viaDialog(h, "Cancel");
        r.check("P2", "Multi-line paste shows a confirmation; Cancel pastes nothing", cancelled == null, "returned " + cancelled);

        setClip("echo one\necho two");
        String accepted = viaDialog(h, "Paste");
        r.check("P3", "Multi-line paste is delivered only after Paste is chosen", "echo one\necho two".equals(accepted), String.valueOf(accepted));

        setClip("x".repeat(1_000_001));
        String tooBig = onEdtDismiss(h);
        r.check("P4", "Oversized clipboard (>1,000,000 chars) is refused", tooBig == null, "returned null=" + (tooBig == null));

        setClip("some text");
        boolean hasText = onEdtBool(h::clipboardHasText);
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new java.awt.datatransfer.Transferable() {
            @Override public java.awt.datatransfer.DataFlavor[] getTransferDataFlavors() { return new java.awt.datatransfer.DataFlavor[] {java.awt.datatransfer.DataFlavor.imageFlavor}; }
            @Override public boolean isDataFlavorSupported(java.awt.datatransfer.DataFlavor f) { return f.equals(java.awt.datatransfer.DataFlavor.imageFlavor); }
            @Override public Object getTransferData(java.awt.datatransfer.DataFlavor f) { return null; }
        }, null);
        boolean noTextEnabled = onEdtBool(h::clipboardHasText);
        r.check("P6", "Paste's enabled-state check reports whether the clipboard holds text, without reading it or showing any dialog", hasText && !noTextEnabled, "text=" + hasText + " imageOnly=" + noTextEnabled);

        setClip("a\u202Eb\u0007c");
        String hidden = onEdt(() -> h.getContents(false));
        r.check("P5", "Bidi override and BEL characters are removed from pasted text", "abc".equals(hidden), String.valueOf(hidden));
    }

    private static boolean onEdtBool(java.util.function.BooleanSupplier b) throws Exception {
        boolean[] out = new boolean[1];
        SwingUtilities.invokeAndWait(() -> out[0] = b.getAsBoolean());
        return out[0];
    }

    private static void setClip(String s) {
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(s), null);
    }

    private static String onEdt(java.util.function.Supplier<String> s) throws Exception {
        AtomicReference<String> out = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> out.set(s.get()));
        return out.get();
    }

    /** Calls getContents on the EDT (which blocks on the modal dialog) and clicks the named button from another thread. */
    private static String viaDialog(ConfirmingCopyPasteHandler h, String button) throws Exception {
        AtomicReference<String> out = new AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean done = new java.util.concurrent.atomic.AtomicBoolean();
        SwingUtilities.invokeLater(() -> { out.set(h.getContents(false)); done.set(true); });
        long end = System.currentTimeMillis() + 8000;
        boolean clicked = false;
        while (System.currentTimeMillis() < end && !clicked) {
            Thread.sleep(100);
            for (Window w : Window.getWindows()) {
                if (w instanceof JDialog && w.isShowing()) {
                    AbstractButton b = find(w, button);
                    if (b != null) { SwingUtilities.invokeAndWait(b::doClick); clicked = true; break; }
                }
            }
        }
        while (!done.get() && System.currentTimeMillis() < end + 3000) Thread.sleep(50);
        return done.get() ? out.get() : "<timeout>";
    }

    private static String onEdtDismiss(ConfirmingCopyPasteHandler h) throws Exception {
        AtomicReference<String> out = new AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean done = new java.util.concurrent.atomic.AtomicBoolean();
        SwingUtilities.invokeLater(() -> { out.set(h.getContents(false)); done.set(true); });
        long end = System.currentTimeMillis() + 8000;
        while (!done.get() && System.currentTimeMillis() < end) {
            Thread.sleep(100);
            for (Window w : Window.getWindows()) {
                if (w instanceof JDialog && w.isShowing()) {
                    AbstractButton b = find(w, "OK");
                    if (b != null) SwingUtilities.invokeAndWait(b::doClick);
                }
            }
        }
        return done.get() ? out.get() : "<timeout>";
    }

    private static AbstractButton find(Component c, String text) {
        if (c instanceof AbstractButton && text.equals(((AbstractButton) c).getText())) return (AbstractButton) c;
        if (c instanceof Container) for (Component k : ((Container) c).getComponents()) {
            AbstractButton b = find(k, text);
            if (b != null) return b;
        }
        return null;
    }
}
