package com.integratedterminal.ui;

import com.integratedterminal.security.SecurityPolicy;
import com.integratedterminal.terminal.TerminalSession;

import javax.swing.JButton;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import java.awt.Component;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.Map;
import java.util.stream.Collectors;

/** Per-session start directory and environment variables. Changes apply the next time the shell starts. */
final class SessionOptionsDialog {
    private SessionOptionsDialog() { }

    static void show(Component parent, TerminalSession session) {
        JTextField dir = new JTextField(session.startDirectory(), 32);
        JButton browse = new JButton("Browse\u2026");
        browse.addActionListener(e -> {
            JFileChooser fc = new JFileChooser(session.startDirectory().isEmpty() ? null : new java.io.File(session.startDirectory()));
            fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            if (fc.showOpenDialog(parent) == JFileChooser.APPROVE_OPTION) dir.setText(fc.getSelectedFile().getAbsolutePath());
        });
        String existing = session.sessionEnvironment().entrySet().stream()
                .map(en -> en.getKey() + "=" + en.getValue()).collect(Collectors.joining("\n"));
        JTextArea env = new JTextArea(existing, 8, 40);

        JPanel p = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(4, 4, 4, 4); c.anchor = GridBagConstraints.WEST; c.fill = GridBagConstraints.HORIZONTAL;
        c.gridx = 0; c.gridy = 0; p.add(new JLabel("Start directory:"), c);
        c.gridx = 1; c.weightx = 1; p.add(dir, c);
        c.gridx = 2; c.weightx = 0; p.add(browse, c);
        c.gridx = 0; c.gridy = 1; c.gridwidth = 3;
        p.add(new JLabel("Environment variables for this session (NAME=VALUE, one per line):"), c);
        c.gridy = 2; c.weighty = 1; c.fill = GridBagConstraints.BOTH;
        p.add(new JScrollPane(env), c);
        c.gridy = 3; c.weighty = 0; c.fill = GridBagConstraints.HORIZONTAL;
        p.add(com.integratedterminal.utils.Dialogs.wrapped("Applies the next time this shell starts (use Restart). Values are visible to every program in the session.",
                com.integratedterminal.utils.Dialogs.em(parent) * 46, false, parent), c);

        while (true) {
            int r = JOptionPane.showConfirmDialog(parent, p, "Session options \u2013 " + session.name(),
                    JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
            if (r != JOptionPane.OK_OPTION) return;
            SecurityPolicy.EnvParseResult parsed = SecurityPolicy.parseEnvText(env.getText());
            if (!parsed.errors.isEmpty()) {
                JOptionPane.showMessageDialog(parent, String.join("\n", parsed.errors), "Invalid environment", JOptionPane.ERROR_MESSAGE);
                continue;
            }
            String err = session.setStartDirectory(dir.getText());
            if (err != null) {
                JOptionPane.showMessageDialog(parent, err, "Invalid directory", JOptionPane.ERROR_MESSAGE);
                continue;
            }
            Map<String, String> vars = parsed.vars;
            session.setSessionEnvironment(vars);
            return;
        }
    }

}
