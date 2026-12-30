package dev.worldmirror.toolkit.gui;

import java.awt.Dimension;
import javax.swing.JFrame;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;

public final class WorldMirrorToolkitGui {
    private WorldMirrorToolkitGui() {}

    public static void main(String[] args) {
        SwingUtilities.invokeLater(WorldMirrorToolkitGui::show);
    }

    private static void show() {
        JFrame frame = new JFrame("World Mirror Toolkit");
        frame.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Nether replay recovery", new ReplayRepairPanel());
        tabs.addTab("Distant Horizons", new DhPanel());
        frame.setContentPane(tabs);
        frame.setMinimumSize(new Dimension(860, 550));
        frame.setSize(1024, 690);
        frame.setLocationByPlatform(true);
        frame.setVisible(true);
    }
}
