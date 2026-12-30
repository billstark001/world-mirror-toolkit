package dev.worldmirror.toolkit.gui;

import dev.worldmirror.toolkit.dh.DhPosition;
import dev.worldmirror.toolkit.dh.DhTools;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import javax.swing.*;

/** These actions use closed worlds. DH itself runs separately in a user-selected game directory. */
final class DhPanel extends JPanel {
    private final RecoveryInputs inputs = new RecoveryInputs();
    private final JTextField world = new JTextField();
    private final JTextField dimension = new JTextField("minecraft:overworld");
    private final JTextField key = new JTextField();
    private final JTextField copy = new JTextField();
    private final JCheckBox json = new JCheckBox("Detailed JSON");
    private final JButton inspect = new JButton("Inspect");
    private final JButton prepare = new JButton("Prepare new instance…");
    private final JButton compare = new JButton("Compare");
    private final JTextArea output = new JTextArea();

    DhPanel() {
        super(new BorderLayout(8, 8));
        setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        inputs.field("Source world", world, null);
        inputs.field("Dimension", dimension, "Blank inspects all");
        inputs.field("FullData key (optional)", key, "detail,x,z");
        inputs.field("Test world for comparison", copy, null);
        var actions = new JPanel(new FlowLayout(FlowLayout.LEADING));
        actions.add(inspect);
        actions.add(prepare);
        actions.add(compare);
        actions.add(json);
        var header = new JPanel(new BorderLayout());
        header.add(inputs, BorderLayout.CENTER);
        header.add(actions, BorderLayout.SOUTH);
        add(header, BorderLayout.NORTH);
        output.setEditable(false);
        output.setText("Close both worlds first. Inspect reads a private snapshot.\n"
                + "Prepare copies the whole world and archives the selected dimension's DH database outside the copy.\n"
                + "Run DH in the new game directory, close the world, then compare the same FullData keys.");
        add(new JScrollPane(output), BorderLayout.CENTER);
        inspect.addActionListener(e -> read(false));
        compare.addActionListener(e -> read(true));
        prepare.addActionListener(e -> prepare());
    }

    private void read(boolean compareWorlds) {
        String source = world.getText().strip(), target = copy.getText().strip();
        String name = dimension.getText().strip(), at = key.getText().strip();
        boolean details = json.isSelected();
        runTask("Reading DH snapshots…", () -> {
            if (source.isEmpty())
                throw new IllegalArgumentException("Select the source world.");
            if (compareWorlds && (name.isEmpty() || target.isEmpty()))
                throw new IllegalArgumentException("Select a dimension and the test world.");
            var position = at.isEmpty() ? null : DhPosition.parse(at);
            var report = compareWorlds
                    ? DhTools.compare(Path.of(source), Path.of(target), name, position)
                    : DhTools.inspect(Path.of(source), name.isEmpty() ? null : name, position);
            return details ? report.json() : report.text();
        });
    }

    private void prepare() {
        String source = world.getText().strip(), name = dimension.getText().strip();
        if (source.isEmpty() || name.isEmpty()) {
            output.setText("Select a source world and one dimension to prepare.");
            return;
        }
        var chooser = new JFileChooser();
        chooser.setDialogTitle("New game directory outside existing saves");
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION)
            return;
        Path instance = chooser.getSelectedFile().toPath();
        String message = "Copy " + source + " into " + instance + "?\n"
                + "The entire DH cache for " + name + " will be stored outside the playable test world.";
        if (JOptionPane.showConfirmDialog(
                    this, message, "Prepare test instance", JOptionPane.OK_CANCEL_OPTION)
                != JOptionPane.OK_OPTION)
            return;
        runTask("Copying the world and preserving the selected database…", () -> {
            Path test = DhTools.prepare(Path.of(source), instance, name);
            SwingUtilities.invokeLater(() -> copy.setText(test.toString()));
            return "Prepared " + test + "\nBaseline saved in " + instance.resolve("dh-baseline")
                    + "\nRun DH in this new game directory, close the test world, then compare.";
        });
    }

    private void busy(boolean busy) {
        inputs.busy(busy);
        for (var control : new JComponent[] {inspect, prepare, compare, json}) control.setEnabled(!busy);
    }

    private void runTask(String message, Callable<String> work) {
        busy(true);
        output.setText(message);
        new SwingWorker<String, Void>() {
            @Override
            protected String doInBackground() throws Exception {
                return work.call();
            }
            @Override
            protected void done() {
                try {
                    output.setText(get());
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    output.setText("Interrupted.");
                } catch (ExecutionException failure) {
                    output.setText("Stopped. " + failure.getCause().getMessage());
                } finally {
                    output.setCaretPosition(0);
                    busy(false);
                }
            }
        }.execute();
    }
}
