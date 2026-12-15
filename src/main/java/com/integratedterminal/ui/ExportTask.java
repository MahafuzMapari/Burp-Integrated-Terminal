package com.integratedterminal.ui;

import com.integratedterminal.utils.SafeFiles;

import javax.swing.SwingWorker;
import java.nio.file.Path;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Exports terminal text to a file entirely off the Event Dispatch Thread: building the text from a large scrollback (up to
 * 200,000 lines) and writing the file both happen in {@code doInBackground()}, so Burp's UI never waits for either.
 */
public final class ExportTask {
    private ExportTask() { }

    /** @param onFailure called on the EDT with the cause when the export failed */
    public static SwingWorker<Void, Void> create(Supplier<String> text, Path target, boolean replace, Consumer<Throwable> onFailure) {
        return new SwingWorker<>() {
            @Override protected Void doInBackground() throws Exception {
                String content = text.get(); // may be tens of megabytes: built here, not on the EDT
                SafeFiles.writeOwnerOnly(target, content, replace);
                return null;
            }

            @Override protected void done() {
                try {
                    get();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    onFailure.accept(e);
                } catch (java.util.concurrent.ExecutionException e) {
                    onFailure.accept(e.getCause() != null ? e.getCause() : e);
                }
            }
        };
    }
}
