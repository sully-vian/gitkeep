package com.sully_vian.gitkeep.core;

import java.time.Instant;
import java.util.Comparator;
import java.util.Map;
import java.util.Objects;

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
     * The list's order, by path: notes never committed first (just written: the
     * app commits when the editor is left), by path, then the others, last
     * edited first, by path when edited at the same time.
     *
     * @param lastEdits when each note was last edited, by path, as from
     *                  {@link GitRepo#lastEdits}; a note missing from it was never
     *                  committed
     */
    public static Comparator<String> newestEditFirst(Map<String, Instant> lastEdits) {
        return (a, b) -> {
            Instant aEdit = lastEdits.get(a);
            Instant bEdit = lastEdits.get(b);
            if ((aEdit == null) != (bEdit == null)) {
                return aEdit == null ? -1 : 1;
            }
            if (aEdit != null && bEdit != null && !aEdit.equals(bEdit)) {
                return bEdit.compareTo(aEdit);
            }
            return a.compareTo(b);
        };
    }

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

    /**
     * The file name, extension included: "Standup.md" for
     * "work/meetings/Standup.md".
     */
    public String name() {
        return name(path);
    }

    /**
     * The folder: "work/meetings" for "work/meetings/Standup.md"; "" at the root.
     */
    public String tag() {
        return tag(path);
    }

    /** {@link #name()} of a path. */
    public static String name(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    /** {@link #tag()} of a path. */
    public static String tag(String path) {
        int slash = path.lastIndexOf('/');
        return slash == -1 ? "" : path.substring(0, slash);
    }

    /** The path of a note named name in the folder tag ("" for the root). */
    public static String path(String tag, String name) {
        return tag.isEmpty() ? name : tag + "/" + name;
    }
}
