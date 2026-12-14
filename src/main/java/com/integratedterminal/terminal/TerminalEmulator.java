package com.integratedterminal.terminal;

import com.integratedterminal.config.TerminalSettings;
import com.integratedterminal.theme.ThemeManager;
import com.jediterm.terminal.CursorShape;
import com.jediterm.terminal.HyperlinkStyle;
import com.jediterm.terminal.TerminalColor;
import com.jediterm.terminal.TextStyle;
import com.jediterm.terminal.emulator.ColorPalette;
import com.jediterm.terminal.model.JediTerminal;
import com.jediterm.terminal.model.LinesStorage;
import com.jediterm.terminal.model.StyleState;
import com.jediterm.terminal.model.TerminalTextBuffer;
import com.jediterm.terminal.ui.JediTermWidget;
import com.jediterm.terminal.ui.TerminalAction;
import com.jediterm.terminal.ui.TerminalPanel;
import com.jediterm.terminal.ui.settings.DefaultSettingsProvider;
import com.jediterm.terminal.ui.settings.SettingsProvider;
import com.pty4j.PtyProcess;

import javax.swing.JComponent;
import java.awt.Color;
import java.awt.Font;
import java.io.IOException;

/**
 * One emulator per session: a JediTerm widget fed by a PTY. JediTerm is used as the VT/xterm parser, so
 * terminal output is never interpreted by our own code. Hardening decisions, verified against the JediTerm
 * source for the pinned version:
 * <ul>
 *  <li>no clipboard-write escape sequence (OSC 52) exists, so output cannot touch the clipboard;</li>
 *  <li>no hyperlink filter is installed, so OSC 8 / URL text is never made clickable;</li>
 *  <li>no application-title or custom-command listener is registered, so titles cannot rename tabs;</li>
 *  <li>device-status replies are fixed strings (see SECURITY.md);</li>
 *  <li>paste goes through {@link ConfirmingCopyPasteHandler}; middle-click paste and copy-on-select are off.</li>
 * </ul>
 */
public final class TerminalEmulator {
    private final ThemeManager themes;
    private final SafeSettings provider;
    private final Widget widget;
    private volatile GuardedPtyConnector connector;
    private volatile com.jediterm.terminal.TtyConnector tty;

    public TerminalEmulator(TerminalSettings settings, ThemeManager themes) {
        this.themes = themes;
        this.provider = new SafeSettings(settings, themes);
        this.widget = new Widget(provider);
        applyColorsAndCursor(settings);
    }

    public JComponent component() { return widget.getComponent(); }

    public void attach(PtyProcess process) {
        GuardedPtyConnector c = new GuardedPtyConnector(process);
        connector = c;
        attachConnector(c);
    }

    /** Package-private so tests can feed recorded or random output through the real emulator without a shell. */
    void attachConnector(com.jediterm.terminal.TtyConnector c) {
        com.jediterm.terminal.TtyConnector guarded = new GuardingTtyConnector(c); // bounds untrusted control strings (see OutputGuard)
        tty = guarded;
        widget.setTtyConnector(guarded);
        widget.start();
    }

    public void focus() { widget.requestFocusInWindow(); }

    /** Sends the interrupt character to the foreground process (explicit user action only). */
    public void interrupt() throws IOException {
        GuardedPtyConnector c = connector;
        if (c != null && c.isConnected()) c.interrupt();
    }

    /** Clears the display and scrollback locally. Nothing is written to the shell. */
    public void clear() { widget.getTerminalPanel().clearBuffer(); }

    public void showSearch() {
        String find = provider.getFindActionPresentation().getName();
        for (TerminalAction a : widget.getActions()) {
            if (find.equals(a.getName())) {
                try { a.actionPerformed(null); } catch (RuntimeException ignored) { /* search UI unavailable */ }
                return;
            }
        }
    }

    /** Returns the scrollback plus screen as plain text with control characters removed. */
    public String exportText() {
        TerminalTextBuffer b = widget.getTerminalTextBuffer();
        StringBuilder sb = new StringBuilder();
        b.lock();
        try {
            LinesStorage h = b.getHistoryLinesStorage();
            for (int i = 0; i < h.getSize(); i++) sb.append(h.get(i).getText()).append('\n');
            sb.append(b.getScreenLines());
        } finally {
            b.unlock();
        }
        StringBuilder out = new StringBuilder(sb.length());
        for (int i = 0; i < sb.length(); i++) {
            char c = sb.charAt(i);
            if (c == '\n' || c == '\t' || (c >= 0x20 && c != 0x7f)) out.append(c);
        }
        return out.toString();
    }

    /** Applies theme, font and cursor changes to a live terminal. Scrollback size applies to new sessions. */
    public void applySettings(TerminalSettings s) {
        provider.update(s);
        widget.safePanel().refreshFont();
        applyColorsAndCursor(s);
        widget.getComponent().repaint();
    }

    private void applyColorsAndCursor(TerminalSettings s) {
        ((JediTerminal) widget.getTerminal()).getStyleState().setDefaultStyle(
                new TextStyle(provider.getDefaultForeground(), provider.getDefaultBackground()));
        widget.getTerminalPanel().repaint();
        CursorShape shape;
        switch (s.cursor) {
            case UNDERLINE: shape = s.cursorBlink ? CursorShape.BLINK_UNDERLINE : CursorShape.STEADY_UNDERLINE; break;
            case BAR: shape = s.cursorBlink ? CursorShape.BLINK_VERTICAL_BAR : CursorShape.STEADY_VERTICAL_BAR; break;
            default: shape = s.cursorBlink ? CursorShape.BLINK_BLOCK : CursorShape.STEADY_BLOCK; break;
        }
        widget.getTerminalPanel().setCursorShape(shape);
        widget.getComponent().setBackground(themes.palette(s).background);
    }

    /** Stops the emulator threads and releases the widget. Does not kill the process (ProcessManager does). */
    public void dispose() {
        try { widget.close(); } catch (RuntimeException ignored) { /* already closed */ }
        com.jediterm.terminal.TtyConnector c = tty;
        if (c != null) { try { c.close(); } catch (RuntimeException ignored) { /* already closed */ } }
    }

    // ---- nested JediTerm customisations -------------------------------------------------------

    static final class SafeSettings extends DefaultSettingsProvider {
        private volatile TerminalSettings s;
        private volatile ThemeManager.Palette palette;
        private volatile ColorPalette jediPalette;
        private final ThemeManager themes;

        SafeSettings(TerminalSettings settings, ThemeManager themes) {
            this.themes = themes;
            update(settings);
        }

        void update(TerminalSettings settings) {
            this.s = settings;
            this.palette = themes.palette(settings);
            this.jediPalette = ThemeManager.toJediPalette(palette);
        }

        private static TerminalColor tc(Color c) { return TerminalColor.rgb(c.getRed(), c.getGreen(), c.getBlue()); }

        @Override public ColorPalette getTerminalColorPalette() { return jediPalette; }
        @Override public Font getTerminalFont() { return themes.font(s); }
        @Override public float getTerminalFontSize() { return s.fontSize; }
        @Override public TerminalColor getDefaultForeground() { return tc(palette.foreground); }
        @Override public TerminalColor getDefaultBackground() { return tc(palette.background); }
        /** Deprecated in JediTerm but still used for cell rendering, so it must follow the theme too. */
        @SuppressWarnings("deprecation")
        @Override public TextStyle getDefaultStyle() { return new TextStyle(getDefaultForeground(), getDefaultBackground()); }
        @Override public TextStyle getSelectionColor() { return new TextStyle(tc(palette.selectionFg), tc(palette.selectionBg)); }
        @Override public TextStyle getFoundPatternColor() { return new TextStyle(tc(palette.foundFg), tc(palette.foundBg)); }
        @Override public TextStyle getHyperlinkColor() { return new TextStyle(tc(palette.foreground), tc(palette.background)); }
        @Override public HyperlinkStyle.HighlightMode getHyperlinkHighlightingMode() { return HyperlinkStyle.HighlightMode.NEVER; }
        // JediTerm binds plain Ctrl+L (clear), Ctrl+F (find) and Ctrl+Up/Down on non-macOS. Those keys belong to the
        // shell and to programs such as vim, so every built-in action uses Ctrl+Shift (or Cmd on macOS) instead.
        private static javax.swing.KeyStroke ks(int key, boolean macMeta) {
            int mods = macMeta ? java.awt.event.InputEvent.META_DOWN_MASK
                    : java.awt.event.InputEvent.CTRL_DOWN_MASK | java.awt.event.InputEvent.SHIFT_DOWN_MASK;
            return javax.swing.KeyStroke.getKeyStroke(key, mods);
        }
        private static boolean mac() { return com.integratedterminal.utils.OsUtil.isMac(); }
        @Override public com.jediterm.terminal.ui.TerminalActionPresentation getClearBufferActionPresentation() {
            return new com.jediterm.terminal.ui.TerminalActionPresentation("Clear Buffer", ks(java.awt.event.KeyEvent.VK_K, mac()));
        }
        @Override public com.jediterm.terminal.ui.TerminalActionPresentation getFindActionPresentation() {
            return new com.jediterm.terminal.ui.TerminalActionPresentation("Find", ks(java.awt.event.KeyEvent.VK_F, mac()));
        }
        @Override public com.jediterm.terminal.ui.TerminalActionPresentation getLineUpActionPresentation() {
            return new com.jediterm.terminal.ui.TerminalActionPresentation("Line Up", ks(java.awt.event.KeyEvent.VK_UP, mac()));
        }
        @Override public com.jediterm.terminal.ui.TerminalActionPresentation getLineDownActionPresentation() {
            return new com.jediterm.terminal.ui.TerminalActionPresentation("Line Down", ks(java.awt.event.KeyEvent.VK_DOWN, mac()));
        }
        @Override public boolean copyOnSelect() { return false; }
        @Override public boolean pasteOnMiddleMouseClick() { return false; }
        @Override public boolean emulateX11CopyPaste() { return false; }
        @Override public boolean audibleBell() { return false; }
        @Override public boolean enableMouseReporting() { return true; }
        @Override public int caretBlinkingMs() { return s.cursorBlink ? 505 : 0; }
        @Override public int getBufferMaxLinesCount() { return s.scrollback; }
        @Override public boolean scrollToBottomOnTyping() { return true; }
        /** 30 frames/s is smooth for text and costs 40 % fewer UI-thread timer events than JediTerm's default of 50. */
        @Override public int maxRefreshRate() { return 30; }
    }

    @SuppressWarnings("serial")
    static final class SafePanel extends TerminalPanel {
        private String pasteActionName;

        SafePanel(SettingsProvider sp, TerminalTextBuffer tb, StyleState ss) {
            super(sp, tb, ss);
            pasteActionName = sp.getPasteActionPresentation().getName();
            // JediTerm runs a repaint/blink timer for every terminal, visible or not. Hidden terminals (other tabs, or the
            // whole extension tab while the user works elsewhere in Burp) would keep waking the UI thread, so the timer is
            // paused while the panel is not showing and resumed (with a repaint) when it is shown again.
            addHierarchyListener(e -> {
                if ((e.getChangeFlags() & java.awt.event.HierarchyEvent.SHOWING_CHANGED) != 0) syncTimerWithVisibility();
            });
            javax.swing.SwingUtilities.invokeLater(this::syncTimerWithVisibility);
        }

        /** Reflection on a private JediTerm field; if it ever fails the timer simply keeps running (safe default). */
        private javax.swing.Timer repaintTimer() {
            try {
                java.lang.reflect.Field f = TerminalPanel.class.getDeclaredField("myRepaintTimer");
                f.setAccessible(true);
                return (javax.swing.Timer) f.get(this);
            } catch (ReflectiveOperationException | RuntimeException e) {
                return null;
            }
        }

        void syncTimerWithVisibility() {
            javax.swing.Timer t = repaintTimer();
            if (t == null) return;
            if (isShowing()) {
                if (!t.isRunning()) { t.start(); repaint(); }
            } else if (t.isRunning()) {
                t.stop();
            }
        }

        boolean isRepaintTimerRunning() {
            javax.swing.Timer t = repaintTimer();
            return t != null && t.isRunning();
        }

        private ConfirmingCopyPasteHandler pasteHandler; // assigned from createCopyPasteHandler(), which the super constructor calls

        // Invoked from the TerminalPanel constructor; must only capture 'this'.
        @Override protected com.jediterm.terminal.TerminalCopyPasteHandler createCopyPasteHandler() {
            pasteHandler = new ConfirmingCopyPasteHandler(this);
            return pasteHandler;
        }

        /**
         * JediTerm decides whether "Paste" is enabled by reading the clipboard through the paste handler, and it does so
         * before running the action, for the keyboard shortcut as well as the menu. The handler is the security check for
         * real pastes, so the enabled-state must not go through it (the user would be asked twice, and cancelling the
         * first question would leak the key press to the shell). Paste's enabled-state is replaced by a check that does
         * not read the content; the handler is then reached only when text is actually being pasted.
         */
        @Override public java.util.List<com.jediterm.terminal.ui.TerminalAction> getActions() {
            java.util.List<com.jediterm.terminal.ui.TerminalAction> actions = super.getActions();
            ConfirmingCopyPasteHandler h = pasteHandler;
            if (h != null && pasteActionName != null) {
                for (com.jediterm.terminal.ui.TerminalAction a : actions) {
                    if (pasteActionName.equals(a.getName())) a.withEnabledSupplier(h::clipboardHasText);
                }
            }
            return actions;
        }

                void refreshFont() { reinitFontAndResize(); }
    }

    @SuppressWarnings("serial")
    static final class Widget extends JediTermWidget {
        Widget(SettingsProvider sp) { super(80, 24, sp); }

        @Override
        protected TerminalPanel createTerminalPanel(SettingsProvider sp, StyleState ss, TerminalTextBuffer tb) {
            return new SafePanel(sp, tb, ss);
        }

        SafePanel safePanel() { return (SafePanel) getTerminalPanel(); }
    }
}
