package dev.worldmirror.toolkit.gui;

import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import javax.swing.*;

final class RecoveryInputs extends JPanel {
    RecoveryInputs() {
        super(new GridBagLayout());
    }

    void busy(boolean busy) {
        for (var control : getComponents()) control.setEnabled(!busy);
    }

    void field(String label, JTextField field, String hint) {
        var c = new GridBagConstraints();
        c.insets = new Insets(3, 4, 3, 4);
        c.anchor = GridBagConstraints.WEST;
        c.gridy = getComponentCount() / 3;
        add(new JLabel(label), c);
        c.weightx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        add(field, c);
        c.weightx = 0;
        if (hint != null) {
            add(new JLabel(hint), c);
            return;
        }
        var button = new JButton("Browse…");
        button.addActionListener(e -> {
            var dialog = new JFileChooser();
            dialog.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            if (dialog.showOpenDialog(this) == JFileChooser.APPROVE_OPTION)
                field.setText(dialog.getSelectedFile().getAbsolutePath());
        });
        add(button, c);
    }
}
