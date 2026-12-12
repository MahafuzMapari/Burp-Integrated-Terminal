package com.integratedterminal.utils;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Toolkit;
import java.awt.Window;

/**
 * Dialog helpers whose size follows the current font and the Burp window, not fixed pixel values, so dialogs stay
 * proportionate on HiDPI screens, with Burp's font-size setting changed, and in small windows.
 */
public final class Dialogs {
    private Dialogs() { }

    /** Width of the letter "M" in the component's font: the unit all dialog sizes are expressed in. */
    public static int em(Component c) {
        Font f = fontOf(c);
        FontMetrics fm = (c != null ? c : new JPanel()).getFontMetrics(f);
        return Math.max(6, fm.stringWidth("M"));
    }

    /**
     * Preferred text width: {@code fraction} of the owner window's width, kept between {@code minEm} and {@code maxEm}
     * character widths, and never wider than 90 % of the window (or screen when there is no window).
     */
    public static int widthFor(Component owner, double fraction, int minEm, int maxEm) {
        int em = em(owner);
        Window w = owner == null ? null : SwingUtilities.getWindowAncestor(owner);
        int base = w != null && w.getWidth() > 0 ? w.getWidth() : Toolkit.getDefaultToolkit().getScreenSize().width;
        int width = (int) (base * fraction);
        width = Math.max(minEm * em, Math.min(maxEm * em, width));
        return Math.min(width, (int) (base * 0.9));
    }

    /** A read-only, word-wrapped text block of exactly {@code widthPx} that is tall enough for its text. */
    public static JTextArea wrapped(String text, int widthPx, boolean bold, Component fontSource) {
        JTextArea a = new JTextArea(text);
        a.setEditable(false);
        a.setLineWrap(true);
        a.setWrapStyleWord(true);
        a.setOpaque(false);
        a.setBorder(null);
        Font f = fontOf(fontSource);
        a.setFont(bold ? f.deriveFont(Font.BOLD) : f);
        a.setSize(new Dimension(widthPx, 1));
        Dimension d = a.getPreferredSize();
        a.setPreferredSize(new Dimension(widthPx, d.height));
        return a;
    }

    /** Headline plus body, stacked, sized relative to the window and font. */
    public static JPanel messagePanel(Component owner, String headline, String body) {
        int w = widthFor(owner, 0.38, 36, 62);
        int gap = Math.max(6, em(owner) / 2);
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        if (headline != null && !headline.isEmpty()) {
            JComponent h = wrapped(headline, w, true, owner);
            h.setAlignmentX(Component.LEFT_ALIGNMENT);
            p.add(h);
            if (body != null && !body.isEmpty()) p.add(javax.swing.Box.createVerticalStrut(gap));
        }
        if (body != null && !body.isEmpty()) {
            JComponent b = wrapped(body, w, false, owner);
            b.setAlignmentX(Component.LEFT_ALIGNMENT);
            p.add(b);
        }
        p.setBorder(BorderFactory.createEmptyBorder(gap / 2, 0, gap / 2, 0));
        return p;
    }

    /** Two-button confirmation; the default (focused) button is Cancel. Returns true when {@code yes} was chosen. */
    public static boolean confirm(Component owner, String title, String headline, String body, String yes, int messageType) {
        Object[] options = {yes, "Cancel"};
        return JOptionPane.showOptionDialog(owner, messagePanel(owner, headline, body), title, JOptionPane.DEFAULT_OPTION,
                messageType, null, options, options[1]) == 0;
    }

    public static void message(Component owner, String title, String text, int messageType) {
        JOptionPane.showMessageDialog(owner, messagePanel(owner, null, text), title, messageType);
    }

    private static Font fontOf(Component c) {
        Font f = c == null ? null : c.getFont();
        if (f == null) f = UIManager.getFont("Label.font");
        return f != null ? f : new Font(Font.SANS_SERIF, Font.PLAIN, 12);
    }
}
