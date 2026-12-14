package com.integratedterminal.terminal;

import com.integratedterminal.security.SecurityPolicy;
import com.integratedterminal.utils.Dialogs;
import com.jediterm.terminal.TerminalCopyPasteHandler;

import javax.swing.BorderFactory;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;

/**
 * Clipboard bridge for the terminal. Pasted text is stripped of control characters (so it cannot break out
 * of bracketed paste) and multi-line or very large pastes require an explicit confirmation with a preview.
 */
final class ConfirmingCopyPasteHandler implements TerminalCopyPasteHandler {
    private final Component owner;

    ConfirmingCopyPasteHandler(Component owner) { this.owner = owner; }

    @Override
    public void setContents(String text, boolean useSystemSelectionClipboardIfAvailable) {
        try {
            clipboard(useSystemSelectionClipboardIfAvailable).setContents(new StringSelection(text), null);
        } catch (IllegalStateException ignored) { /* clipboard busy: copy silently fails */ }
    }

    @Override
    public String getContents(boolean useSystemSelectionClipboardIfAvailable) {
        String raw;
        try {
            Clipboard c = clipboard(useSystemSelectionClipboardIfAvailable);
            if (!c.isDataFlavorAvailable(DataFlavor.stringFlavor)) return null;
            raw = (String) c.getData(DataFlavor.stringFlavor);
        } catch (Exception e) {
            return null;
        }
        if (raw == null || raw.isEmpty()) return null;
        if (raw.length() > SecurityPolicy.MAX_PASTE_CHARS) {
            {
                JOptionPane.showMessageDialog(owner, "The clipboard content is too large to paste (limit "
                        + SecurityPolicy.MAX_PASTE_CHARS + " characters).", "Paste blocked", JOptionPane.WARNING_MESSAGE);
            }
            return null;
        }
        SecurityPolicy.PasteResult r = SecurityPolicy.sanitizePaste(raw);
        if (r.text.isEmpty()) return null;
        if (SecurityPolicy.pasteNeedsConfirmation(r.text) && !confirm(r)) return null;
        return r.text;
    }

    /**
     * Cheap "is there text to paste?" check used for the Paste action's enabled state. It never reads the content,
     * so it can run any number of times (menu building, key handling) without showing the paste warning.
     */
    boolean clipboardHasText() {
        try {
            return clipboard(false).isDataFlavorAvailable(DataFlavor.stringFlavor);
        } catch (IllegalStateException e) {
            return true; // clipboard busy: leave Paste enabled; the real paste re-checks
        }
    }

    private boolean confirm(SecurityPolicy.PasteResult r) {
        if (!SwingUtilities.isEventDispatchThread()) return false; // never prompt off the EDT; refuse instead
        String text = r.text;
        int lines = 1;
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) == '\n') lines++;
        String preview = text.length() > 4000 ? text.substring(0, 4000) + "\n… (truncated preview)" : text;
        int width = Dialogs.widthFor(owner, 0.5, 44, 90);
        Font mono = new Font(Font.MONOSPACED, Font.PLAIN, owner.getFont() != null ? owner.getFont().getSize() : 12);
        JTextArea area = new JTextArea(preview);
        area.setEditable(false);
        area.setFont(mono);
        int lineH = area.getFontMetrics(mono).getHeight();
        JPanel p = new JPanel(new BorderLayout(0, Math.max(6, Dialogs.em(owner) / 2)));
        String note = r.removedChars > 0 ? " (" + r.removedChars + " control/hidden characters were removed)" : "";
        p.add(Dialogs.messagePanel(owner, "Paste " + lines + " line(s), " + text.length() + " characters into the terminal?",
                "Pasted text is typed into the running shell, and newlines may execute commands." + note), BorderLayout.NORTH);
        JScrollPane sp = new JScrollPane(area);
        sp.setPreferredSize(new Dimension(width, lineH * 12 + 8));
        sp.setBorder(BorderFactory.createLineBorder(java.awt.Color.GRAY));
        p.add(sp, BorderLayout.CENTER);
        Object[] options = {"Paste", "Cancel"};
        int choice = JOptionPane.showOptionDialog(owner, p, "Confirm paste", JOptionPane.DEFAULT_OPTION,
                JOptionPane.WARNING_MESSAGE, null, options, options[1]);
        // Modal dialogs can leave keyboard focus with nobody (observed without a window manager); give it back to the terminal.
        SwingUtilities.invokeLater(owner::requestFocusInWindow);
        return choice == 0;
    }

    private static Clipboard clipboard(boolean selection) {
        Toolkit tk = Toolkit.getDefaultToolkit();
        Clipboard c = selection ? tk.getSystemSelection() : null;
        return c != null ? c : tk.getSystemClipboard();
    }
}
