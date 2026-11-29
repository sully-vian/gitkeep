package com.sully_vian.gitkeep.core;

import java.util.Comparator;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * A note in memory: a file of the notes folder, nothing more. Its content is
 * never read by the app, only shown and edited.
 *
 * <p>
 * Immutable: to change a note, build a new one, e.g. with {@link #withContent}.
 *
 * @param path     where the file is, from the notes folder, with "/" between
 *                 folders: "work/meetings/Standup.md". The note's identity
 * @param content  the whole file
 * @param readOnly the file isn't valid UTF-8 (an image, another encoding): the
 *                 content shows it with replacement characters, and saving it
 *                 would lose what they replace, so it's never written
 */
public record Note(String path, String content, boolean readOnly) {

    /**
     * A file name made by the app: its creation time. Older versions added ".md",
     * and "-2" for a second note in the same second.
     */
    private static final Pattern TIMESTAMP_NAME = Pattern.compile("\\d{8}-\\d{6}(-\\d+)?(\\.md)?");

    /**
     * Newest first, by file name: names made by the app are creation times, so
     * they come first, newest first. Other notes follow, by path.
     *
     * <p>
     * Names are compared without their ".md", so that "20261116-200000-2"
     * (created after "20261116-200000" in the same second) comes first: with the
     * extension, "-" sorts before ".", and the order would be reversed.
     */
    public static final Comparator<Note> NEWEST_FIRST = (a, b) -> {
        boolean aTimestamp = a.hasTimestampName();
        boolean bTimestamp = b.hasTimestampName();
        if (aTimestamp != bTimestamp) {
            return aTimestamp ? -1 : 1;
        }
        if (aTimestamp) {
            return withoutExtension(b.name()).compareTo(withoutExtension(a.name()));
        }
        return a.path.compareTo(b.path);
    };

    /** @throws NullPointerException when anything is null */
    public Note {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(content, "content");
    }

    /** An editable note with the given content. */
    public Note(String path, String content) {
        this(path, content, false);
    }

    /** An empty note. */
    public Note(String path) {
        this(path, "");
    }

    /** This note with another content. */
    public Note withContent(String content) {
        return new Note(path, content, readOnly);
    }

    /** The file name, extension included: "Standup.md" for "work/meetings/Standup.md". */
    public String name() {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    /** The folder: "work/meetings" for "work/meetings/Standup.md"; "" at the root. */
    public String tag() {
        int slash = path.lastIndexOf('/');
        return slash == -1 ? "" : path.substring(0, slash);
    }

    /** Whether the file name is a creation time, as the app names notes. */
    private boolean hasTimestampName() {
        return TIMESTAMP_NAME.matcher(name()).matches();
    }

    private static String withoutExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot == -1 ? name : name.substring(0, dot);
    }
}
