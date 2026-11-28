package com.lanlink.transfer;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.Timer;
import javax.swing.border.EmptyBorder;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;

/**
 * Small "Transfers" window. A Swing timer polls each transfer's Future every 200 ms:
 * while {@code isDone()} is false it shows the live progress; once it is true, {@code get()}
 * returns immediately, so the event thread never blocks on a transfer.
 */
public final class TransferWindow {
    private final JDialog dialog;
    private final JPanel rows = new JPanel();
    private final List<Row> running = new ArrayList<>();
    private final Consumer<String> onFinished;
    private final Timer timer;

    private static final class Row {
        final FileTransferClient.Transfer transfer;
        final JProgressBar bar = new JProgressBar(0, 100);
        final JLabel status = new JLabel("Queued");
        Row(FileTransferClient.Transfer transfer) { this.transfer = transfer; }
    }

    /** @param onFinished receives a one-line summary for the chat when a transfer ends */
    public TransferWindow(JFrame owner, Consumer<String> onFinished) {
        this.onFinished = onFinished;
        dialog = new JDialog(owner, "SYNQ transfers", false);
        rows.setLayout(new BoxLayout(rows, BoxLayout.Y_AXIS));
        rows.setBorder(new EmptyBorder(10, 12, 10, 12));
        JScrollPane scroll = new JScrollPane(rows);
        scroll.setBorder(null);
        dialog.setContentPane(scroll);
        dialog.setSize(520, 360);
        dialog.setLocationRelativeTo(owner);
        timer = new Timer(200, e -> refresh());
        timer.start();
    }

    public void track(FileTransferClient.Transfer transfer) {
        Row row = new Row(transfer);
        JPanel panel = new JPanel(new BorderLayout(6, 4));
        panel.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, new Color(0xD0D7DC)), new EmptyBorder(6, 0, 8, 0)));
        String arrow = transfer.direction() == FileTransferClient.Direction.UPLOAD ? "Sending to " : "Receiving from ";
        JLabel title = new JLabel(String.format("%s%s:  %s  (%.1f MB)", arrow, transfer.peerName(), transfer.fileName(), transfer.size() / 1048576.0));
        title.setFont(title.getFont().deriveFont(Font.BOLD));
        row.bar.setStringPainted(true);
        row.status.setFont(row.status.getFont().deriveFont(11f));
        panel.add(title, BorderLayout.NORTH);
        panel.add(row.bar, BorderLayout.CENTER);
        panel.add(row.status, BorderLayout.SOUTH);
        panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, panel.getPreferredSize().height + 10));
        rows.add(panel);
        rows.add(Box.createVerticalStrut(4));
        rows.revalidate();
        running.add(row);
        if (!dialog.isVisible()) dialog.setVisible(true);
    }

    private void refresh() {
        for (Row row : new ArrayList<>(running)) {
            FileTransferClient.Transfer transfer = row.transfer;
            if (!transfer.future().isDone()) { // still running: show progress, never call get() here
                row.bar.setValue(transfer.percent());
                row.status.setText(transfer.phase());
                continue;
            }
            running.remove(row);
            String summary;
            try {
                TransferResult result = transfer.future().get(); // completed, so this does not block
                row.bar.setValue(result.ok() ? 100 : transfer.percent());
                row.status.setText((result.ok() ? "Done: " : "Failed: ") + result.message() + "  (" + result.millis() + " ms, " + result.thread() + ")");
                row.status.setForeground(result.ok() ? new Color(0x1E8E5A) : new Color(0xC0392B));
                summary = (transfer.direction() == FileTransferClient.Direction.UPLOAD ? "Sent " : "Received ") + transfer.fileName()
                        + (transfer.direction() == FileTransferClient.Direction.UPLOAD ? " to " : " from ") + transfer.peerName()
                        + (result.ok() ? " - " + result.message() : " - FAILED: " + result.message());
            } catch (ExecutionException ex) {
                row.status.setText("Failed: " + ex.getCause().getMessage());
                row.status.setForeground(new Color(0xC0392B));
                summary = "Transfer of " + transfer.fileName() + " failed: " + ex.getCause().getMessage();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
            onFinished.accept(summary);
        }
    }

    public void close() {
        timer.stop();
        dialog.dispose();
    }
}
