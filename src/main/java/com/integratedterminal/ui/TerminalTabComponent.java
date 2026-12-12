package com.integratedterminal.ui;

import com.integratedterminal.privilege.PrivilegeLevel;
import com.integratedterminal.terminal.TerminalSession;

import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import java.awt.Color;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

/** Tab header: state dot, name, shell badge, elevated badge and a close button. */
@SuppressWarnings("serial")
final class TerminalTabComponent extends JPanel {
    interface Actions {
        void select(TerminalSession s);
        void rename(TerminalSession s);
        void close(TerminalSession s);
        void popup(TerminalSession s, Component invoker, int x, int y);
    }

    private static final class Dot implements Icon {
        Color color = Color.GRAY;
        @Override public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(color);
            g2.fillOval(x, y, 9, 9);
            g2.dispose();
        }
        @Override public int getIconWidth() { return 10; }
        @Override public int getIconHeight() { return 10; }
    }

    private final TerminalSession session;
    private final Dot dot = new Dot();
    private final JLabel label = new JLabel();
    private final JLabel shellBadge = new JLabel();
    private final JLabel elevatedBadge = new JLabel();

    TerminalTabComponent(TerminalSession session, Actions actions) {
        super(new FlowLayout(FlowLayout.LEFT, 5, 0));
        this.session = session;
        setOpaque(false);
        label.setIcon(dot);
        label.setIconTextGap(6);
        shellBadge.setFont(shellBadge.getFont().deriveFont(Font.PLAIN, 10f));
        shellBadge.setForeground(Color.GRAY);
        elevatedBadge.setOpaque(true);
        elevatedBadge.setBackground(new Color(0xb3261e));
        elevatedBadge.setForeground(Color.WHITE);
        elevatedBadge.setFont(elevatedBadge.getFont().deriveFont(Font.BOLD, 9f));
        elevatedBadge.setBorder(BorderFactory.createEmptyBorder(1, 4, 1, 4));
        elevatedBadge.setVisible(false);

        JButton close = new JButton("\u00d7");
        close.setToolTipText("Close this terminal");
        close.setFocusable(false);
        close.setBorder(BorderFactory.createEmptyBorder(0, 4, 0, 4));
        close.setContentAreaFilled(false);
        close.getAccessibleContext().setAccessibleName("Close terminal tab");
        close.addActionListener(e -> actions.close(session));

        add(label);
        add(shellBadge);
        add(elevatedBadge);
        add(close);

        MouseAdapter m = new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e) { handle(e); }
            @Override public void mouseReleased(MouseEvent e) { handle(e); }
            @Override public void mouseClicked(MouseEvent e) {
                if (e.getButton() == MouseEvent.BUTTON2) actions.close(session);
                else if (e.getButton() == MouseEvent.BUTTON1 && e.getClickCount() == 2) actions.rename(session);
            }
            private void handle(MouseEvent e) {
                if (e.isPopupTrigger()) actions.popup(session, e.getComponent(), e.getX(), e.getY());
                else if (e.getID() == MouseEvent.MOUSE_PRESSED && e.getButton() == MouseEvent.BUTTON1) actions.select(session);
            }
        };
        addMouseListener(m);
        label.addMouseListener(m);
        shellBadge.addMouseListener(m);
        elevatedBadge.addMouseListener(m);
        refresh();
    }

    void refresh() {
        label.setText(session.name());
        shellBadge.setText(session.shell().kind().name().toLowerCase().replace('_', ' '));
        PrivilegeLevel p = session.privilege();
        elevatedBadge.setVisible(p.isElevated());
        elevatedBadge.setText(p == PrivilegeLevel.ELEVATED_VERIFIED ? "ELEVATED" : "ELEVATED?");
        elevatedBadge.setToolTipText(p == PrivilegeLevel.ELEVATED_VERIFIED
                ? "Elevated session (a root-owned process was observed)"
                : "Elevation requested; not yet confirmed. Authenticate in the terminal."
                  + (com.integratedterminal.utils.OsUtil.isWindows() ? " On Windows, run: whoami /groups  and look for 'High Mandatory Level'." : ""));
        String stateText;
        switch (session.state()) {
            case NEW: dot.color = Color.GRAY; stateText = "not started"; break;
            case STARTING: dot.color = new Color(0xe0a000); stateText = "starting"; break;
            case RUNNING:
                dot.color = session.isBusy() ? new Color(0x2f81f7) : new Color(0x2ea043);
                stateText = session.isBusy() ? "running a command" : "idle"; break;
            case FAILED: dot.color = new Color(0xb3261e); stateText = "failed to start"; break;
            default: dot.color = Color.DARK_GRAY; stateText = "ended"; break;
        }
        String tip = session.name() + " \u2013 " + session.shell().displayName() + " \u2013 " + stateText
                + (p.isElevated() ? " \u2013 elevated" : "");
        setToolTipText(tip);
        getAccessibleContext().setAccessibleName(tip);
        repaint();
    }
}
