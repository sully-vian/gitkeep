package com.sully_vian.gitkeep;

import android.content.Context;
import android.util.Log;
import com.sully_vian.gitkeep.core.LogPaths;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.FileHandler;
import java.util.logging.Formatter;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import org.jspecify.annotations.Nullable;

/**
 * The app's log file, for troubleshooting: everything logged with
 * java.util.logging under com.sully_vian.gitkeep (app and core) goes to logcat
 * as usual, and also to files/logs/gitkeep.0.log (newest) and gitkeep.1.log
 * (older), at most {@link #FILE_LIMIT} bytes each.
 *
 * <p>
 * Never note content, credentials, nor note paths, which are titles: the app
 * logs a short hash of a path ("note 3f2a9c01"), and every line, in the file
 * and in logcat, goes through {@link LogPaths} for the paths in exception
 * messages. So the file can be shared.
 *
 * <p>
 * Not covered: a crash's stack trace, which Android itself also writes to
 * logcat after it is logged here.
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
        List<String> notesDirs = notesDirs(context);
        // logcat through LogPaths too, instead of Android's handler of the root logger
        APP.setUseParentHandlers(false);
        LogcatHandler logcat = new LogcatHandler(notesDirs);
        logcat.setLevel(Level.INFO);
        APP.addHandler(logcat);
        try {
            Path dir = dir(context);
            Files.createDirectories(dir);
            // %g: 0 for the current file, 1 for the previous one
            FileHandler file = new FileHandler(dir.resolve("gitkeep.%g.log").toString(),
                    FILE_LIMIT, FILE_COUNT, true);
            file.setFormatter(new LineFormatter(notesDirs));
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
     * The ways a path can name the notes folder: as the app builds it
     * ("/data/user/0/…/files/notes"), and with links resolved ("/data/data/…").
     */
    private static List<String> notesDirs(Context context) {
        List<String> dirs = new ArrayList<>();
        dirs.add(Notes.dir(context).toString());
        try {
            String real = context.getFilesDir().toPath().toRealPath().resolve("notes").toString();
            if (!dirs.contains(real)) {
                dirs.add(real);
            }
        } catch (IOException e) {
            // the first form only
        }
        return dirs;
    }

    /** A message, then the stack trace if any, safe for the logs. */
    private static String text(Formatter formatter, LogRecord record, List<String> notesDirs) {
        String text = LogPaths.scrub(formatter.formatMessage(record), notesDirs);
        Throwable error = record.getThrown();
        return error == null ? text : text + '\n' + LogPaths.trace(error, notesDirs);
    }

    /** The logger's last name: "NoteStore" for "com.sully_vian.gitkeep.core.NoteStore". */
    private static String source(LogRecord record) {
        String logger = record.getLoggerName();
        return logger == null ? "" : logger.substring(logger.lastIndexOf('.') + 1);
    }

    /** Writes to logcat, tagged with the logger's last name, as Android's own handler. */
    private static final class LogcatHandler extends Handler {

        private final Formatter formatter = new SimpleFormatter();
        private final List<String> notesDirs;

        LogcatHandler(List<String> notesDirs) {
            this.notesDirs = notesDirs;
        }

        @Override
        public void publish(@Nullable LogRecord record) {
            if (record == null || !isLoggable(record)) {
                return;
            }
            Log.println(priority(record.getLevel()), source(record), text(formatter, record, notesDirs));
        }

        private static int priority(Level level) {
            int value = level.intValue();
            if (value >= Level.SEVERE.intValue()) {
                return Log.ERROR;
            }
            if (value >= Level.WARNING.intValue()) {
                return Log.WARN;
            }
            if (value >= Level.INFO.intValue()) {
                return Log.INFO;
            }
            return value >= Level.FINE.intValue() ? Log.DEBUG : Log.VERBOSE;
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    }

    /**
     * One line per event, then the stack trace if any:
     * "2026-11-24 01:45:05.203 INFO    NoteStore  listed 12 notes (0 skipped)".
     */
    private static final class LineFormatter extends Formatter {

        private final List<String> notesDirs;

        LineFormatter(List<String> notesDirs) {
            this.notesDirs = notesDirs;
        }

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
                    + text(this, record, notesDirs)
                    + (record.getThrown() == null ? "\n" : "");
        }
    }
}
