package dev.worldmirror.toolkit.gui;

import dev.worldmirror.toolkit.anvil.ReplayRepair;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;
import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;

/** Only a reviewed plan can create a new directory. The service checks its fingerprint under lock. */
final class ReplayRepairPanel extends JPanel {
    private final RecoveryInputs inputs = new RecoveryInputs();
    private final JTextField save = new JTextField();
    private final JTextField export = new JTextField();
    private final JTextField backup = new JTextField();
    private final JTextField area = new JTextField();
    private final JCheckBox infer =
            new JCheckBox("Estimate plains-only air sections from the Nether layer below");
    private final JButton preview = new JButton("Preview");
    private final JButton publish = new JButton("Create repaired copy…");
    private final JLabel summary = new JLabel("Close the world before previewing. The source stays intact.");
    private final Results results = new Results();
    private final ReplayRepair repair = new ReplayRepair();
    private ReplayRepair.Plan reviewed;

    ReplayRepairPanel() {
        super(new BorderLayout(8, 8));
        setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        inputs.field("Mirror folder", save, null);
        inputs.field("New analysis export (optional)", export, null);
        inputs.field("Earlier mirror backup (optional)", backup, null);
        inputs.field("Chunk bounds (optional)", area, "minX,minZ,maxX,maxZ");
        area.setToolTipText("Inclusive minX,minZ,maxX,maxZ");
        var actions = new JPanel(new FlowLayout(FlowLayout.LEADING));
        actions.add(infer);
        actions.add(preview);
        actions.add(publish);
        var header = new JPanel(new BorderLayout());
        header.add(inputs, BorderLayout.CENTER);
        header.add(actions, BorderLayout.SOUTH);
        add(header, BorderLayout.NORTH);
        var table = new JTable(results);
        table.setAutoCreateRowSorter(true);
        table.getColumnModel().getColumn(0).setPreferredWidth(90);
        table.getColumnModel().getColumn(1).setPreferredWidth(90);
        table.getColumnModel().getColumn(2).setPreferredWidth(210);
        table.getColumnModel().getColumn(3).setPreferredWidth(490);
        add(new JScrollPane(table), BorderLayout.CENTER);
        add(summary, BorderLayout.SOUTH);
        preview.addActionListener(e -> withInput(this::preview));
        publish.addActionListener(e -> withInput(this::publish));
        publish.setEnabled(false);
        var edits = new DocumentListener() {
            public void insertUpdate(DocumentEvent e) {
                discardPreview();
            }
            public void removeUpdate(DocumentEvent e) {
                discardPreview();
            }
            public void changedUpdate(DocumentEvent e) {
                discardPreview();
            }
        };
        for (var field : List.of(save, export, backup, area)) field.getDocument().addDocumentListener(edits);
        infer.addItemListener(e -> discardPreview());
    }

    private void discardPreview() {
        if (reviewed == null)
            return;
        reviewed = null;
        results.set(List.of());
        publish.setEnabled(false);
        summary.setText("Inputs changed. Preview again.");
    }

    private static Path path(JTextField field) {
        return field.getText().isBlank() ? null
                                         : Path.of(field.getText().strip()).toAbsolutePath().normalize();
    }

    private void withInput(Consumer<ReplayRepair.Options> action) {
        try {
            if (path(save) == null)
                throw new IllegalArgumentException("Choose a mirror folder.");
            ReplayRepair.Bounds bounds = null;
            if (!area.getText().isBlank()) {
                String[] parts = area.getText().split(",", -1);
                if (parts.length != 4)
                    throw new IllegalArgumentException("Enter minX,minZ,maxX,maxZ in chunks.");
                int[] n = java.util.Arrays.stream(parts).mapToInt(p -> Integer.parseInt(p.strip())).toArray();
                bounds = new ReplayRepair.Bounds(n[0], n[1], n[2], n[3]);
            }
            action.accept(new ReplayRepair.Options(
                    path(save), path(export), path(backup), bounds, infer.isSelected()));
        } catch (IllegalArgumentException invalid) {
            failed(invalid);
        }
    }

    private void preview(ReplayRepair.Options options) {
        reviewed = null;
        results.set(List.of());
        runTask("Checking replay evidence…", () -> repair.plan(options), plan -> {
            reviewed = plan;
            results.set(plan.chunks());
            summary.setText(
                    "%d chunks · %d source-backed sections · %d estimated sections · %d skipped chunks"
                            .formatted(plan.changedChunks(), plan.changedSections() - plan.inferredSections(),
                                    plan.inferredSections(), plan.chunks().size() - plan.changedChunks()));
        });
    }

    private void publish(ReplayRepair.Options options) {
        var plan = reviewed;
        if (plan == null || !plan.options().equals(options))
            throw new IllegalArgumentException("Inputs changed. Preview again.");
        var dialog = new JFileChooser();
        dialog.setDialogTitle("New directory outside game save folders");
        if (dialog.showSaveDialog(this) != JFileChooser.APPROVE_OPTION)
            return;
        Path output = dialog.getSelectedFile().toPath();
        String message = "Create a separate copy in " + output + "?\n" + summary.getText();
        if (plan.inferredSections() != 0)
            message += "\nEstimated biomes may differ from the original recording.";
        if (JOptionPane.showConfirmDialog(this, message, "Confirm recovery", JOptionPane.OK_CANCEL_OPTION)
                != JOptionPane.OK_OPTION)
            return;
        runTask("Verifying and writing a separate copy…", () -> repair.execute(plan, output), path -> {
            reviewed = null;
            summary.setText("Verified copy saved in " + path);
        });
    }

    private void failed(Throwable failure) {
        summary.setText("Recovery stopped. Review the inputs and preview again.");
        reviewed = null;
        publish.setEnabled(false);
        JOptionPane.showMessageDialog(
                this, failure.getMessage(), "Recovery stopped", JOptionPane.ERROR_MESSAGE);
    }

    private <T> void runTask(String message, Callable<T> work, Consumer<T> doneAction) {
        inputs.busy(true);
        infer.setEnabled(false);
        preview.setEnabled(false);
        publish.setEnabled(false);
        summary.setText(message);
        new SwingWorker<T, Void>() {
            @Override
            protected T doInBackground() throws Exception {
                return work.call();
            }

            @Override
            protected void done() {
                try {
                    doneAction.accept(get());
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    failed(interrupted);
                } catch (ExecutionException failure) {
                    failed(failure.getCause());
                } finally {
                    inputs.busy(false);
                    infer.setEnabled(true);
                    preview.setEnabled(true);
                    publish.setEnabled(reviewed != null && reviewed.changedChunks() > 0);
                }
            }
        }.execute();
    }

    private static final class Results extends AbstractTableModel {
        private static final String[] COLUMNS = {
                "Chunk X, Z", "Source", "Section Y", "Evidence / skip reason"};
        private List<ReplayRepair.Entry> rows = List.of();

        void set(List<ReplayRepair.Entry> entries) {
            rows = entries;
            fireTableDataChanged();
        }

        public int getRowCount() {
            return rows.size();
        }
        public int getColumnCount() {
            return COLUMNS.length;
        }
        public String getColumnName(int column) {
            return COLUMNS[column];
        }
        public Object getValueAt(int row, int column) {
            var entry = rows.get(row);
            return switch (column) {
                case 0 -> entry.x() + ", " + entry.z();
                case 1 -> entry.source();
                case 2 -> entry.sections();
                default -> entry.reason();
            };
        }
    }
}
