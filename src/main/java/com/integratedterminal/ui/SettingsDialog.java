package com.integratedterminal.ui;

import com.integratedterminal.config.ConfigurationManager;
import com.integratedterminal.config.TerminalSettings;
import com.integratedterminal.security.SecurityPolicy;
import com.integratedterminal.shell.ShellInfo;

import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.KeyStroke;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GraphicsEnvironment;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Modal settings editor. Returns a validated copy of the settings or null when cancelled. */
@SuppressWarnings("serial")
final class SettingsDialog extends JDialog {
    private final TerminalSettings working;
    private TerminalSettings result;

    private final JComboBox<TerminalSettings.ThemeMode> theme = new JComboBox<>(TerminalSettings.ThemeMode.values());
    private final JComboBox<String> font;
    private final JSpinner fontSize;
    private final JComboBox<TerminalSettings.CursorStyle> cursor = new JComboBox<>(TerminalSettings.CursorStyle.values());
    private final JCheckBox blink = new JCheckBox("Blinking cursor");
    private final JSpinner scrollback;
    private final JComboBox<ShellInfo> shell;
    private final JTextField dir = new JTextField(28);
    private final JComboBox<TerminalSettings.EnvMode> envMode = new JComboBox<>(TerminalSettings.EnvMode.values());
    private final JTextField customShell = new JTextField(28);
    private final JTextField bg = new JTextField(8);
    private final JTextField fg = new JTextField(8);
    private final JCheckBox debug = new JCheckBox("Verbose diagnostics (never logs terminal content or environment)");
    private final DefaultTableModel shortcuts = new DefaultTableModel(new Object[] {"Action", "Shortcut"}, 0) {
        @Override public boolean isCellEditable(int r, int c) { return c == 1; }
    };
    private final String originalCustomShell;

    SettingsDialog(Window owner, TerminalSettings current, List<ShellInfo> shells) {
        super(owner, "Terminal settings", ModalityType.APPLICATION_MODAL);
        this.working = current.copy();
        this.originalCustomShell = current.customShellPath;

        String[] families = GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames();
        font = new JComboBox<>(new DefaultComboBoxModel<>(families));
        font.setEditable(true);
        font.setSelectedItem(current.fontFamily);
        fontSize = new JSpinner(new SpinnerNumberModel(current.fontSize, 8, 48, 1));
        scrollback = new JSpinner(new SpinnerNumberModel(current.scrollback, SecurityPolicy.MIN_SCROLLBACK, SecurityPolicy.MAX_SCROLLBACK, 1000));
        shell = new JComboBox<>(shells.toArray(new ShellInfo[0]));
        for (ShellInfo s : shells) if (s.id().equals(current.defaultShellId)) shell.setSelectedItem(s);
        theme.setSelectedItem(current.theme);
        cursor.setSelectedItem(current.cursor);
        blink.setSelected(current.cursorBlink);
        dir.setText(current.defaultWorkingDir);
        envMode.setSelectedItem(current.envMode);
        customShell.setText(current.customShellPath);
        bg.setText(current.backgroundHex);
        fg.setText(current.foregroundHex);
        debug.setSelected(current.debugLogging);
        for (Map.Entry<String, String> e : current.shortcuts.entrySet()) shortcuts.addRow(new Object[] {e.getKey(), e.getValue()});

        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Appearance", appearance());
        tabs.addTab("Shell", shellPanel());
        tabs.addTab("Shortcuts", shortcutsPanel());

        JButton ok = new JButton("Save");
        JButton cancel = new JButton("Cancel");
        JButton defaults = new JButton("Restore defaults");
        ok.addActionListener(e -> onSave());
        cancel.addActionListener(e -> dispose());
        defaults.addActionListener(e -> restoreDefaults());
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        buttons.add(defaults); buttons.add(cancel); buttons.add(ok);
        getRootPane().setDefaultButton(ok);

        setLayout(new BorderLayout());
        add(tabs, BorderLayout.CENTER);
        add(buttons, BorderLayout.SOUTH);
        pack();
        setLocationRelativeTo(owner);
    }

    TerminalSettings showDialog() { setVisible(true); return result; }

    private JPanel appearance() {
        JPanel p = grid();
        int r = 0;
        row(p, r++, "Theme:", theme);
        row(p, r++, "Font family:", font);
        row(p, r++, "Font size:", fontSize);
        row(p, r++, "Cursor:", cursor);
        row(p, r++, "", blink);
        row(p, r++, "Background (#RRGGBB, empty = theme):", bg);
        row(p, r++, "Text colour (#RRGGBB, empty = theme):", fg);
        row(p, r++, "Scrollback lines (new sessions):", scrollback);
        return p;
    }

    private JPanel shellPanel() {
        JPanel p = grid();
        int r = 0;
        row(p, r++, "Default shell:", shell);
        JPanel dirRow = new JPanel(new BorderLayout(4, 0));
        dirRow.add(dir, BorderLayout.CENTER);
        JButton b = new JButton("Browse\u2026");
        b.addActionListener(e -> {
            JFileChooser fc = new JFileChooser();
            fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) dir.setText(fc.getSelectedFile().getAbsolutePath());
        });
        dirRow.add(b, BorderLayout.EAST);
        row(p, r++, "Default working directory:", dirRow);
        row(p, r++, "Environment inheritance:", envMode);
        row(p, r++, "Custom shell (absolute path):", customShell);
        row(p, r++, "", debug);
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0; c.gridy = r; c.gridwidth = 2; c.insets = new Insets(8, 4, 4, 4); c.anchor = GridBagConstraints.WEST;
        p.add(com.integratedterminal.utils.Dialogs.wrapped("Inherit-filtered passes Burp's environment minus JVM and preload variables. "
                + "Allowlist-only passes a minimal set. Changes apply to new sessions.", com.integratedterminal.utils.Dialogs.em(this) * 52, false, this), c);
        return p;
    }

    private JPanel shortcutsPanel() {
        JPanel p = new JPanel(new BorderLayout(0, 6));
        JTable t = new JTable(shortcuts);
        t.setRowHeight(Math.max(24, t.getFontMetrics(t.getFont()).getHeight() + 8));
        p.add(new JScrollPane(t), BorderLayout.CENTER);
        p.add(com.integratedterminal.utils.Dialogs.wrapped("Format: modifiers then key, e.g. ctrl shift T, alt PAGE_DOWN, F6. "
                + "Plain Ctrl+C always goes to the shell.", com.integratedterminal.utils.Dialogs.em(this) * 52, false, this), BorderLayout.SOUTH);
        int em = com.integratedterminal.utils.Dialogs.em(this);
        p.setPreferredSize(new Dimension(em * 52, t.getRowHeight() * 12));
        p.setBorder(javax.swing.BorderFactory.createEmptyBorder(8, 8, 8, 8));
        return p;
    }

    private JPanel grid() {
        JPanel p = new JPanel(new GridBagLayout());
        p.setBorder(javax.swing.BorderFactory.createEmptyBorder(8, 8, 8, 8));
        return p;
    }

    private void row(JPanel p, int y, String label, Component c) {
        GridBagConstraints g = new GridBagConstraints();
        g.gridx = 0; g.gridy = y; g.anchor = GridBagConstraints.WEST; g.insets = new Insets(4, 4, 4, 8);
        p.add(new JLabel(label), g);
        g.gridx = 1; g.weightx = 1; g.fill = GridBagConstraints.HORIZONTAL; g.insets = new Insets(4, 0, 4, 4);
        p.add(c, g);
    }

    private void restoreDefaults() {
        TerminalSettings d = new TerminalSettings();
        theme.setSelectedItem(d.theme); font.setSelectedItem(d.fontFamily); fontSize.setValue(d.fontSize);
        cursor.setSelectedItem(d.cursor); blink.setSelected(d.cursorBlink); scrollback.setValue(d.scrollback);
        bg.setText(""); fg.setText(""); dir.setText(""); envMode.setSelectedItem(d.envMode); customShell.setText("");
        debug.setSelected(false);
        shortcuts.setRowCount(0);
        for (Map.Entry<String, String> e : d.shortcuts.entrySet()) shortcuts.addRow(new Object[] {e.getKey(), e.getValue()});
    }

    private void onSave() {
        TerminalSettings s = working.copy();
        s.theme = (TerminalSettings.ThemeMode) theme.getSelectedItem();
        Object f = font.getSelectedItem();
        s.fontFamily = f == null ? "" : f.toString().trim();
        s.fontSize = (Integer) fontSize.getValue();
        s.cursor = (TerminalSettings.CursorStyle) cursor.getSelectedItem();
        s.cursorBlink = blink.isSelected();
        s.scrollback = (Integer) scrollback.getValue();
        ShellInfo sh = (ShellInfo) shell.getSelectedItem();
        s.defaultShellId = sh == null ? "" : sh.id();
        s.defaultWorkingDir = dir.getText().trim();
        s.envMode = (TerminalSettings.EnvMode) envMode.getSelectedItem();
        s.customShellPath = customShell.getText().trim();
        s.backgroundHex = bg.getText().trim();
        s.foregroundHex = fg.getText().trim();
        s.debugLogging = debug.isSelected();

        String err = SecurityPolicy.validateWorkingDirectory(s.defaultWorkingDir).orElse(null);
        if (err != null) { error("Default working directory: " + err); return; }
        if (!s.backgroundHex.isEmpty() && !s.backgroundHex.matches("^#?[0-9a-fA-F]{6}$")) { error("Background must look like #1e1e1e."); return; }
        if (!s.foregroundHex.isEmpty() && !s.foregroundHex.matches("^#?[0-9a-fA-F]{6}$")) { error("Text colour must look like #d4d4d4."); return; }

        if (!s.customShellPath.isEmpty() && !s.customShellPath.equals(originalCustomShell)) {
            try {
                String why = SecurityPolicy.validateExecutable(Path.of(s.customShellPath)).orElse(null);
                if (why != null) { error("Custom shell rejected: " + why); return; }
            } catch (RuntimeException e) { error("Custom shell path is invalid."); return; }
            int c = JOptionPane.showConfirmDialog(this,
                    "Terminal tabs will be able to run\n" + s.customShellPath + "\nas a shell with your privileges. Only continue if you trust this program.",
                    "Confirm custom shell", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
            if (c != JOptionPane.OK_OPTION) return;
        }

        s.shortcuts.clear();
        Set<KeyStroke> seen = new HashSet<>();
        for (int i = 0; i < shortcuts.getRowCount(); i++) {
            String action = shortcuts.getValueAt(i, 0).toString();
            String text = String.valueOf(shortcuts.getValueAt(i, 1)).trim();
            KeyStroke ks = KeyStroke.getKeyStroke(text);
            if (ks == null) { error("Shortcut for '" + action + "' is not valid: " + text); return; }
            if (!seen.add(ks)) { error("Shortcut '" + text + "' is used more than once."); return; }
            s.shortcuts.put(action, text);
        }
        result = ConfigurationManager.sanitize(s);
        dispose();
    }

    private void error(String m) { JOptionPane.showMessageDialog(this, m, "Cannot save settings", JOptionPane.ERROR_MESSAGE); }
}
