package com.integratedterminal.ui;

import burp.api.montoya.ui.settings.SettingsPanel;

import javax.swing.JComponent;
import java.util.Set;

/** Registers the settings form in Burp's native settings window ({@code Settings} dialog). */
public final class TerminalSettingsPanel implements SettingsPanel {
    private final SettingsForm form;

    public TerminalSettingsPanel(SettingsForm form) { this.form = form; }

    @Override public JComponent uiComponent() { return form; }

    /** Lets Burp's settings search find this panel. */
    @Override public Set<String> keywords() {
        return Set.of("terminal", "shell", "console", "integrated terminal", "bash", "zsh", "powershell", "cmd",
                "font", "theme", "scrollback", "shortcut", "elevation", "sudo");
    }
}
