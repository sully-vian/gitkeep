package com.sully_vian.gitkeep.core;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Note paths as the logs write them. A path is a note's title ("work/Doctor
 * appointment.md"), and the log file is meant to be shared for
 * troubleshooting, so logs write a short hash of it instead: "note 3f2a9c01".
 * The same path always gives the same hash, so one note can be followed through
 * a log.
 */
public final class LogPaths {

    private LogPaths() {
    }

    /** "note 3f2a9c01": the first 8 hex digits of the path's SHA-256. */
    public static String hash(String path) {
        byte[] digest;
        try {
            digest = MessageDigest.getInstance("SHA-256").digest(path.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            // every Java and Android has SHA-256
            throw new IllegalStateException(e);
        }
        StringBuilder hex = new StringBuilder("note ");
        for (int i = 0; i < 4; i++) {
            hex.append(Character.forDigit((digest[i] >> 4) & 0xf, 16))
                    .append(Character.forDigit(digest[i] & 0xf, 16));
        }
        return hex.toString();
    }

    /** "[note 3f2a9c01, note 0b7e4d12]": each path hashed. */
    public static String hash(List<String> paths) {
        StringBuilder text = new StringBuilder("[");
        for (String path : paths) {
            if (text.length() > 1) {
                text.append(", ");
            }
            text.append(hash(path));
        }
        return text.append(']').toString();
    }

    /**
     * The text with every path inside the notes folder hashed, for messages not
     * written by the app: an exception's message holds the file's full path
     * ("/data/…/files/notes/work/a.md -> /data/…/files/notes/b.md").
     *
     * <p>
     * A path ends at a line break (LF or CR), or at " -> " followed by another
     * path in the notes folder, as in Java's file exceptions: a name holding
     * " -> " stays whole. Anything after it on the line, such as a reason after
     * ": ", may be taken as part of the path and hashed with it: a wrong hash,
     * never part of a name in the log. The one exception: a name with a line
     * break in it (possible for a file made on a computer) is hashed only up to
     * the break, and the rest of the name is logged.
     *
     * @param notesDir the notes folder, as the text writes it, without a final "/"
     */
    public static String scrub(String text, String notesDir) {
        return scrub(text, Collections.singletonList(notesDir));
    }

    /**
     * {@link #scrub(String, String)} for each way of writing the notes folder:
     * on Android, "/data/user/0/…" and "/data/data/…" are the same folder.
     */
    public static String scrub(String text, List<String> notesDirs) {
        if (notesDirs.isEmpty()) {
            return text;
        }
        Matcher matcher = pathPattern(notesDirs).matcher(text);
        StringBuffer scrubbed = new StringBuffer();
        while (matcher.find()) {
            String found = matcher.group(1);
            matcher.appendReplacement(scrubbed, Matcher.quoteReplacement(hash(found == null ? "" : found)));
        }
        matcher.appendTail(scrubbed);
        return scrubbed.toString();
    }

    /** A folder list and its pattern, kept since the folders never change. */
    private record Compiled(List<String> notesDirs, Pattern pattern) {
    }

    /** The last pattern compiled; logging threads share it. */
    private static volatile @Nullable Compiled lastCompiled;

    /** The pattern of a path in one of the folders, compiled once per folder list. */
    private static Pattern pathPattern(List<String> notesDirs) {
        Compiled last = lastCompiled;
        if (last != null && last.notesDirs().equals(notesDirs)) {
            return last.pattern();
        }
        StringBuilder folders = new StringBuilder();
        for (String notesDir : notesDirs) {
            if (folders.length() > 0) {
                folders.append('|');
            }
            folders.append(Pattern.quote(notesDir + "/"));
        }
        // a folder's path, then the note's path, up to a line break, the end, or
        // " -> " before another folder's path
        Pattern pattern = Pattern.compile("(?:" + folders + ")(.*?)(?=[\\r\\n]|\\z| -> (?:" + folders + "))",
                Pattern.DOTALL);
        // a copy: the caller's list may change afterwards
        lastCompiled = new Compiled(new ArrayList<>(notesDirs), pattern);
        return pattern;
    }

    /**
     * An error's stack trace, as printStackTrace writes it, safe for the logs:
     * the paths inside the notes folder are hashed ({@link #scrub}), and the
     * messages of JGit's exceptions are hidden. JGit names files from the
     * repository's root ("work/Doctor appointment.md"), which nothing tells
     * apart from other words; what failed stays in the exception's class and
     * stack.
     */
    public static String trace(Throwable error, List<String> notesDirs) {
        StringWriter out = new StringWriter();
        error.printStackTrace(new PrintWriter(out));
        String text = out.toString();
        List<String> hidden = new ArrayList<>(jgitMessages(error));
        // longest first: a message may contain a shorter one
        hidden.sort(Comparator.comparingInt(String::length).reversed());
        for (String message : hidden) {
            text = text.replace(message, HIDDEN);
        }
        return scrub(text, notesDirs);
    }

    /** What replaces a hidden message. */
    static final String HIDDEN = "(message hidden)";

    /** The messages of the JGit exceptions among the error, its causes and suppressed errors. */
    private static Set<String> jgitMessages(Throwable error) {
        Set<String> messages = new HashSet<>();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Throwable> todo = new ArrayDeque<>();
        todo.add(error);
        while (!todo.isEmpty()) {
            Throwable next = todo.remove();
            if (!seen.add(next)) {
                continue;
            }
            String message = next.getMessage();
            if (next.getClass().getName().startsWith("org.eclipse.jgit.") && message != null
                    && !message.isEmpty()) {
                messages.add(message);
            }
            Throwable cause = next.getCause();
            if (cause != null) {
                todo.add(cause);
            }
            Collections.addAll(todo, next.getSuppressed());
        }
        return messages;
    }
}
