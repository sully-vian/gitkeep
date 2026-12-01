package com.sully_vian.gitkeep.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
     * A path ends at the end of the line or at " -> ", as in Java's file
     * exceptions. Anything after it on the line, such as a reason after ": ",
     * may be taken as part of the path and hashed with it: a wrong hash, never
     * a title in the log.
     *
     * @param notesDir the notes folder, as the text writes it, without a final "/"
     */
    public static String scrub(String text, String notesDir) {
        Pattern path = Pattern.compile(Pattern.quote(notesDir + "/") + "(.*?)(?= -> |\r?$)", Pattern.MULTILINE);
        Matcher matcher = path.matcher(text);
        StringBuffer scrubbed = new StringBuffer();
        while (matcher.find()) {
            String found = matcher.group(1);
            matcher.appendReplacement(scrubbed, Matcher.quoteReplacement(hash(found == null ? "" : found)));
        }
        matcher.appendTail(scrubbed);
        return scrubbed.toString();
    }
}
