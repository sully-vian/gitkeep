package com.sully_vian.gitkeep.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.jspecify.annotations.Nullable;

/**
 * The notes of one folder: every file in it is a note, at any depth, except
 * hidden ones (a name starting with ".", or anything inside a folder whose name
 * does: ".git", temp files). A note's path is where its file is, from the
 * folder, with "/" between folders.
 *
 * <p>
 * Files are read and written as they are: the content is the whole file, as
 * UTF-8, and nothing is added to it.
 *
 * <p>
 * Blocking file I/O: call it off the main thread.
 *
 * <p>
 * Logs name no note: a note's path is its name, i.e. its title.
 */
public final class NoteStore {

    private static final Logger LOG = Logger.getLogger(NoteStore.class.getName());

    private static final String EXTENSION = ".md";

    /** A new note's file name, without extension: "20261117-143052". */
    private static final DateTimeFormatter NAME_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");


    private final Path dir;

    public NoteStore(Path dir) {
        this.dir = dir;
    }

    /**
     * Reads every note of the folder, at any depth, sorted by path. A file that
     * can't be read (I/O error) is left out rather than failing the whole list.
     * Symbolic links aren't followed, nor taken for notes. A missing folder has
     * no notes.
     *
     * @throws IOException when the folder itself can't be listed
     */
    public List<Note> list() throws IOException {
        if (!Files.isDirectory(dir)) {
            LOG.info("no notes folder yet: " + dir);
            return new ArrayList<>();
        }
        List<String> paths = new ArrayList<>();
        Files.walkFileTree(dir, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path folder, BasicFileAttributes attributes) {
                return folder.equals(dir) || !isHidden(folder) ? FileVisitResult.CONTINUE
                        : FileVisitResult.SKIP_SUBTREE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (attributes.isRegularFile() && !isHidden(file)) {
                    paths.add(pathOf(file));
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                // one unreadable folder must not hide the other notes
                LOG.log(Level.WARNING, "skipped an unreadable entry", e);
                return FileVisitResult.CONTINUE;
            }
        });
        Collections.sort(paths);

        List<Note> notes = new ArrayList<>();
        for (String path : paths) {
            try {
                notes.add(read(path));
            } catch (IOException e) {
                // left out: one bad file must not hide the other notes
                LOG.log(Level.WARNING, "skipped an unreadable note", e);
            }
        }
        LOG.info("listed " + notes.size() + " notes (" + (paths.size() - notes.size()) + " skipped)");
        return notes;
    }

    private static boolean isHidden(Path file) {
        Path name = file.getFileName();
        return name != null && name.toString().startsWith(".");
    }

    /** "work/meetings/Standup.md": from the folder, "/" between folders. */
    private String pathOf(Path file) {
        StringBuilder path = new StringBuilder();
        for (Path part : dir.relativize(file)) {
            if (path.length() > 0) {
                path.append('/');
            }
            path.append(part);
        }
        return path.toString();
    }

    /**
     * Reads one note. A file that isn't valid UTF-8 is read with replacement
     * characters, as a read-only note.
     *
     * @param path the note's path, e.g. "work/Standup.md"
     * @throws IllegalArgumentException when the path isn't one of a note of
     *                                  this folder (e.g. "../x", ".x", "a/.b/c")
     * @throws IOException              when the file can't be read
     */
    public Note read(String path) throws IOException {
        byte[] bytes = Files.readAllBytes(resolve(path));
        try {
            return new Note(path, decodeUtf8(bytes));
        } catch (CharacterCodingException e) {
            return new Note(path, new String(bytes, StandardCharsets.UTF_8), true);
        }
    }

    /**
     * Writes a note's content to its file, exactly, creating its folders if
     * needed, and replacing the file if it exists.
     *
     * <p>
     * Atomic: the text goes to a hidden temp file in the same folder, forced to
     * the disk, then renamed over the note. A crash or a full disk leaves either
     * the old file or the new one, never half a note. The temp file starts with
     * "." so that {@link #list()} never takes it for a note.
     *
     * @throws IllegalArgumentException when the note's path isn't one of a note
     *                                  of this folder, or the note is read-only
     * @throws IOException              when the file can't be written; the old
     *                                  file, if any, is then unchanged
     */
    public void write(Note note) throws IOException {
        if (note.readOnly()) {
            throw new IllegalArgumentException("read-only note, not valid UTF-8");
        }
        Path file = resolve(note.path());
        byte[] bytes = note.content().getBytes(StandardCharsets.UTF_8);

        Path folder = Objects.requireNonNull(file.getParent());
        Files.createDirectories(folder);
        Path temp = Files.createTempFile(folder, ".", ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE);
            LOG.info("wrote a note");
        } finally {
            // only still there when something failed
            Files.deleteIfExists(temp);
        }
    }

    /**
     * Deletes a note's file, then the folders it leaves empty. Deleting a note
     * that doesn't exist does nothing.
     *
     * @throws IllegalArgumentException when the path isn't one of a note of this
     *                                  folder
     * @throws IOException              when the file can't be deleted
     */
    public void delete(String path) throws IOException {
        Path file = resolve(path);
        if (Files.deleteIfExists(file)) {
            LOG.info("deleted a note");
            removeEmptyFolders(file.getParent());
        }
    }

    /** Removes the folder and its parents, up to the notes folder, while empty. */
    private void removeEmptyFolders(@Nullable Path folder) throws IOException {
        for (Path f = folder; f != null && !f.equals(dir) && f.startsWith(dir); f = f.getParent()) {
            try (DirectoryStream<Path> entries = Files.newDirectoryStream(f)) {
                if (entries.iterator().hasNext()) {
                    return;
                }
            }
            Files.delete(f);
        }
    }

    /**
     * A free file name for a new note: its creation time, "YYYYMMDD-HHMMSS.md",
     * then "-2", "-3"… before the extension when that name is taken (by any file
     * or folder).
     *
     * <p>
     * The time is read as written in {@code createdAt}, in its own offset, not
     * converted: a note created at 23:30 local time is named 23:30 wherever the
     * name is read.
     *
     * <p>
     * The name is free when this returns; write the note right away.
     */
    public String newPath(OffsetDateTime createdAt) {
        String base = NAME_FORMAT.format(createdAt);
        String name = base + EXTENSION;
        for (int suffix = 2; Files.exists(dir.resolve(name)); suffix++) {
            name = base + "-" + suffix + EXTENSION;
        }
        return name;
    }

    /**
     * A note's path: names separated by "/", none empty or hidden. So nothing
     * absolute, nothing like "../x" or "a//b", and nothing hidden.
     */
    static boolean isNotePath(String path) {
        for (String name : path.split("/", -1)) {
            if (name.isEmpty() || name.startsWith(".")) {
                return false;
            }
        }
        return true;
    }

    /** The file of a note, refusing anything outside the folder or hidden. */
    private Path resolve(String path) {
        if (!isNotePath(path)) {
            // not logged with the path: it may be a note's name
            throw new IllegalArgumentException("not a note path");
        }
        return dir.resolve(path);
    }

    /** Strict: invalid UTF-8 throws instead of being replaced with '�'. */
    private static String decodeUtf8(byte[] bytes) throws CharacterCodingException {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        return decoder.decode(ByteBuffer.wrap(bytes)).toString();
    }
}
