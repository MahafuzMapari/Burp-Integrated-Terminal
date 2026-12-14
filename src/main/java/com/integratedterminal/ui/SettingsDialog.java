package com.integratedterminal.ui;

import com.integratedterminal.config.ConfigurationManager;
import com.integratedterminal.shell.ShellInfo;

import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Window;
import java.util.List;
import java.util.function.Supplier;

/** Fallback only: hosts the settings form in a dialog when Burp's native settings panel is unavailable. */
@SuppressWarnings("serial")
final class SettingsDialog extends JDialog {
    SettingsDialog(Window owner, ConfigurationManager config, Supplier<List<ShellInfo>> shells) {
        super(owner, "Terminal settings", ModalityType.APPLICATION_MODAL);
        JButton close = new JButton("Close");
        close.addActionListener(e -> dispose());
        JPanel south = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        south.add(close);
        setLayout(new BorderLayout());
        add(new SettingsForm(config, shells), BorderLayout.CENTER);
        add(south, BorderLayout.SOUTH);
        pack();
        setLocationRelativeTo(owner);
    }
}
