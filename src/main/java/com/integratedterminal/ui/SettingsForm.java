package com.integratedterminal.ui;

import com.integratedterminal.config.ConfigurationManager;
import com.integratedterminal.config.TerminalSettings;
import com.integratedterminal.security.SecurityPolicy;
import com.integratedterminal.shell.ShellInfo;
import com.integratedterminal.utils.Dialogs;

import javax.swing.BorderFactory;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SpinnerNumberModel;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.HierarchyEvent;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * The terminal's configuration form. It is registered with Burp as a settings panel (Burp's native settings window) and,
 * only when that is unavailable, hosted in a fallback dialog. It reloads itself from the stored settings every time it
 * is shown, saves on <b>Apply</b>, and changes take effect in open terminals straight away.
 */
@SuppressWarnings("serial")
public final class SettingsForm extends JPanel {
    private final ConfigurationManager config;
    private final Supplier<List<ShellInfo>> shellSupplier;

    private final JComboBox<TerminalSettings.ThemeMode> theme = new JComboBox<>(TerminalSettings.ThemeMode.values());
    private final JComboBox<String> font;
    private final JSpinner fontSize = new JSpinner(new SpinnerNumberModel(13, 8, 48, 1));
    private final JComboBox<TerminalSettings.CursorStyle> cursor = new JComboBox<>(TerminalSettings.CursorStyle.values());
    private final JCheckBox blink = new JCheckBox("Blinking cursor");
    private final JSpinner scrollback = new JSpinner(new SpinnerNumberModel(10_000, SecurityPolicy.MIN_SCROLLBACK, SecurityPolicy.MAX_SCROLLBACK, 1000));
    private final JComboBox<ShellInfo> shell = new JComboBox<>();
    private final JTextField dir = new JTextField(28);
    private final JComboBox<TerminalSettings.EnvMode> envMode = new JComboBox<>(TerminalSettings.EnvMode.values());
    private final JTextField customShell = new JTextField(28);
    private final JTextField bg = new JTextField(8);
    private final JTextField fg = new JTextField(8);
    private final JCheckBox debug = new JCheckBox("Verbose diagnostics (never logs terminal content or environment)");
    private final DefaultTableModel shortcuts = new DefaultTableModel(new Object[] {"Action", "Shortcut"}, 0) {
        @Override public boolean isCellEditable(int r, int c) { return c == 1; }
    };
    private final JLabel status = new JLabel(" ");
    private String storedCustomShell = "";

    public SettingsForm(ConfigurationManager config, Supplier<List<ShellInfo>> shellSupplier) {
        super(new BorderLayout());
        this.config = config;
        this.shellSupplier = shellSupplier;
        font = new JComboBox<>(new DefaultComboBoxModel<>(com.integratedterminal.theme.ThemeManager.allFontFamilies()));
        font.setEditable(true);

        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Appearance", appearance());
        tabs.addTab("Shell", shellPanel());
        tabs.addTab("Shortcuts", shortcutsPanel());

        JButton apply = new JButton("Apply");
        JButton defaults = new JButton("Restore defaults");
        apply.setToolTipText("Save these settings and apply them to open terminals");
        defaults.setToolTipText("Reset the fields to the default values (press Apply to keep them)");
        apply.addActionListener(e -> apply());
        defaults.addActionListener(e -> restoreDefaults());
        JPanel bottom = new JPanel(new BorderLayout());
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        buttons.add(defaults);
        buttons.add(apply);
        status.setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 0));
        bottom.add(status, BorderLayout.CENTER);
        bottom.add(buttons, BorderLayout.EAST);

        JLabel title = new JLabel("Integrated Terminal");
        title.setFont(title.getFont().deriveFont(java.awt.Font.BOLD, title.getFont().getSize2D() + 3f));
        title.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        add(title, BorderLayout.NORTH);
        add(tabs, BorderLayout.CENTER);
        add(bottom, BorderLayout.SOUTH);

        refresh();
        addHierarchyListener(e -> {
            if ((e.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0 && isShowing()) refresh();
        });
    }

    /** Reloads every field from the stored settings and re-detects shells. */
    public void refresh() {
        TerminalSettings s = config.get();
        theme.setSelectedItem(s.theme);
        font.setSelectedItem(s.fontFamily);
        fontSize.setValue(s.fontSize);
        cursor.setSelectedItem(s.cursor);
        blink.setSelected(s.cursorBlink);
        scrollback.setValue(s.scrollback);
        List<ShellInfo> shells = shellSupplier.get();
        shell.setModel(new DefaultComboBoxModel<>(shells.toArray(new ShellInfo[0])));
        for (ShellInfo x : shells) if (x.id().equals(s.defaultShellId)) shell.setSelectedItem(x);
        dir.setText(s.defaultWorkingDir);
        envMode.setSelectedItem(s.envMode);
        customShell.setText(s.customShellPath);
        storedCustomShell = s.customShellPath;
        bg.setText(s.backgroundHex);
        fg.setText(s.foregroundHex);
        debug.setSelected(s.debugLogging);
        shortcuts.setRowCount(0);
        for (Map.Entry<String, String> e : s.shortcuts.entrySet()) shortcuts.addRow(new Object[] {e.getKey(), e.getValue()});
        status.setText(" ");
    }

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
        row(p, r++, "", Dialogs.wrapped("Each 1,000 lines uses about 0.7 MB of memory per open tab. All tabs together are limited to "
                + String.format("%,d", com.integratedterminal.terminal.ScrollbackBudget.TOTAL_LINES) + " lines; later tabs may receive fewer.",
                Dialogs.em(this) * 40, false, this));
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
        p.add(Dialogs.wrapped("Inherit-filtered passes Burp's environment minus JVM and preload variables. "
                + "Allowlist-only passes a minimal set. Changes apply to new sessions.", Dialogs.em(this) * 52, false, this), c);
        return p;
    }

    private JPanel shortcutsPanel() {
        JPanel p = new JPanel(new BorderLayout(0, 6));
        JTable t = new JTable(shortcuts);
        t.setRowHeight(Math.max(24, t.getFontMetrics(t.getFont()).getHeight() + 8));
        p.add(new JScrollPane(t), BorderLayout.CENTER);
        p.add(Dialogs.wrapped("Format: modifiers then key, e.g. ctrl shift T, alt PAGE_DOWN, F6. "
                + "Plain Ctrl+C always goes to the shell.", Dialogs.em(this) * 52, false, this), BorderLayout.SOUTH);
        int em = Dialogs.em(this);
        p.setPreferredSize(new Dimension(em * 52, t.getRowHeight() * 10));
        p.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        return p;
    }

    private JPanel grid() {
        JPanel p = new JPanel(new GridBagLayout());
        p.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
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
        status.setText("Defaults loaded. Press Apply to keep them.");
    }

    /** Validates the fields, asks for confirmation of a new custom shell, then saves. @return true when saved */
    public boolean apply() {
        TerminalSettings s = config.get();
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
        if (err != null) { error("Default working directory: " + err); return false; }
        if (!s.backgroundHex.isEmpty() && !s.backgroundHex.matches("^#?[0-9a-fA-F]{6}$")) { error("Background must look like #1e1e1e."); return false; }
        if (!s.foregroundHex.isEmpty() && !s.foregroundHex.matches("^#?[0-9a-fA-F]{6}$")) { error("Text colour must look like #d4d4d4."); return false; }

        if (!s.customShellPath.isEmpty() && !s.customShellPath.equals(storedCustomShell)) {
            try {
                String why = SecurityPolicy.validateExecutable(Path.of(s.customShellPath)).orElse(null);
                if (why != null) { error("Custom shell rejected: " + why); return false; }
            } catch (RuntimeException e) { error("Custom shell path is invalid."); return false; }
            if (!Dialogs.confirm(this, "Confirm custom shell", "Allow this program as a shell?",
                    "Terminal tabs will be able to run " + s.customShellPath + " as a shell with your privileges. Only continue if you trust this program.",
                    "Allow", JOptionPane.WARNING_MESSAGE)) return false;
        }

        s.shortcuts.clear();
        Set<KeyStroke> seen = new HashSet<>();
        for (int i = 0; i < shortcuts.getRowCount(); i++) {
            String action = shortcuts.getValueAt(i, 0).toString();
            String text = String.valueOf(shortcuts.getValueAt(i, 1)).trim();
            KeyStroke ks = KeyStroke.getKeyStroke(text);
            if (ks == null) { error("Shortcut for '" + action + "' is not valid: " + text); return false; }
            if (!seen.add(ks)) { error("Shortcut '" + text + "' is used more than once."); return false; }
            s.shortcuts.put(action, text);
        }
        config.save(ConfigurationManager.sanitize(s));
        storedCustomShell = config.get().customShellPath;
        status.setText("Saved. Open terminals were updated; scrollback and environment mode apply to new sessions.");
        return true;
    }

    private void error(String m) { Dialogs.message(this, "Cannot save settings", m, JOptionPane.ERROR_MESSAGE); }
}
