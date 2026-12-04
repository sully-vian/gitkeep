package com.sully_vian.gitkeep;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.logging.FileHandler;
import java.util.logging.Formatter;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import org.jspecify.annotations.Nullable;

import android.content.Context;

/**
 * The app's log file, for troubleshooting: everything logged with
 * java.util.logging under com.sully_vian.gitkeep (app and core) goes to logcat
 * as usual, and also to files/logs/gitkeep.0.log (newest) and gitkeep.1.log
 * (older), at most {@link #FILE_LIMIT} bytes each.
 *
 * <p>
 * Never note content nor credentials. Note paths are logged as they are.
 */
final class Logs {

    private static final int FILE_LIMIT = 512 * 1024;
    private static final int FILE_COUNT = 2;

    /**
     * Kept here: java.util.logging only holds loggers weakly, and a collected
     * logger would lose the file handler.
     */
    private static final Logger APP = Logger.getLogger("com.sully_vian.gitkeep");

    private Logs() {
    }

    /** The folder of the log files: files/logs. */
    static Path dir(Context context) {
        return context.getFilesDir().toPath().resolve("logs");
    }

    /**
     * Starts writing the log file, and logs crashes to it. Call once, when the
     * app starts. If the file can't be opened, logs still go to logcat.
     */
    static void init(Context context) {
        try {
            Path dir = dir(context);
            Files.createDirectories(dir);
            // %g: 0 for the current file, 1 for the previous one
            FileHandler file = new FileHandler(dir.resolve("gitkeep.%g.log").toString(),
                    FILE_LIMIT, FILE_COUNT, true);
            file.setFormatter(new LineFormatter());
            file.setLevel(Level.INFO);
            APP.addHandler(file);
        } catch (IOException e) {
            APP.log(Level.SEVERE, "log file not opened", e);
        }

        // a crash is logged first, then handled as usual (the app closes)
        Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            APP.log(Level.SEVERE, "crash in thread " + thread.getName(), error);
            if (previous != null) {
                previous.uncaughtException(thread, error);
            }
        });
    }

    /**
     * One line per event, then the stack trace if any:
     *
     * <pre>
     * 2026-11-24 01:45:05.203 INFO    NoteStore  listed 12 notes (0 skipped)
     * </pre>
     */
    private static final class LineFormatter extends Formatter {

        private static final DateTimeFormatter TIME = DateTimeFormatter
                .ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
                .withZone(ZoneId.systemDefault());

        @Override
        public String format(LogRecord record) {
            return TIME.format(Instant.ofEpochMilli(record.getMillis()))
                    + ' '
                    + String.format("%-7s", record.getLevel().getName())
                    + ' '
                    + source(record)
                    + "  "
                    + formatMessage(record)
                    + '\n'
                    + trace(record.getThrown());
        }

        /**
         * The logger's last name: "NoteStore" for
         * "com.sully_vian.gitkeep.core.NoteStore".
         */
        private static String source(LogRecord record) {
            String logger = record.getLoggerName();
            return logger == null ? "" : logger.substring(logger.lastIndexOf('.') + 1);
        }

        /** The stack trace, as printStackTrace writes it, or "" without an error. */
        private static String trace(@Nullable Throwable error) {
            if (error == null) {
                return "";
            }
            StringWriter out = new StringWriter();
            error.printStackTrace(new PrintWriter(out));
            return out.toString();
        }
    }
}
