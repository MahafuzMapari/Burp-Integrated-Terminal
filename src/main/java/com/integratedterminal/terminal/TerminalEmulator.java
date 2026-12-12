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

    public TerminalEmulator(TerminalSettings settings, ThemeManager themes) {
        this.themes = themes;
        this.provider = new SafeSettings(settings, themes);
        this.widget = new Widget(provider);
        applyColorsAndCursor(settings);
    }

    public JComponent component() { return widget.getComponent(); }

    public void attach(PtyProcess process) {
        connector = new GuardedPtyConnector(process);
        widget.setTtyConnector(connector);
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
        GuardedPtyConnector c = connector;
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
    }

    @SuppressWarnings("serial")
    static final class SafePanel extends TerminalPanel {
        SafePanel(SettingsProvider sp, TerminalTextBuffer tb, StyleState ss) { super(sp, tb, ss); }

        // Invoked from the TerminalPanel constructor; must only capture 'this'.
        @Override protected com.jediterm.terminal.TerminalCopyPasteHandler createCopyPasteHandler() {
            return new ConfirmingCopyPasteHandler(this);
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
