package com.sully_vian.gitkeep.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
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

import org.eclipse.jgit.diff.RawText;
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

    /** A new note's file name: "20261117-143052". */
    private static final DateTimeFormatter NAME_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final Path dir;

    public NoteStore(Path dir) {
        this.dir = dir;
    }

    /**
     * The paths of every note of the folder, at any depth, sorted. Nothing is
     * read: a folder may hold large files (photos, PDFs), and the list shows
     * none of their content; {@link #read} reads one note. A subfolder that
     * can't be read is left out rather than failing the whole list. Symbolic
     * links aren't followed, nor taken for notes. A missing folder has no notes.
     *
     * @throws IOException when the notes folder itself can't be listed
     */
    public List<String> list() throws IOException {
        if (!Files.isDirectory(dir)) {
            LOG.info("no notes folder yet: " + dir);
            return new ArrayList<>();
        }
        NoteFinder finder = new NoteFinder();
        Files.walkFileTree(dir, finder);
        List<String> paths = finder.paths;
        Collections.sort(paths);
        LOG.info("listed " + paths.size() + " notes");
        return paths;
    }

    /**
     * Collects the paths of the notes while walking the folder. An entry or a
     * subfolder that can't be read is skipped and logged: one bad folder must
     * not hide the other notes. The notes folder itself failing is an error:
     * an empty list would look like no notes at all.
     */
    final class NoteFinder extends SimpleFileVisitor<Path> {

        final List<String> paths = new ArrayList<>();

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

        /** A file or folder that can't be opened at all. */
        @Override
        public FileVisitResult visitFileFailed(Path file, IOException e) throws IOException {
            if (file.equals(dir)) {
                throw e;
            }
            LOG.log(Level.WARNING, "skipped an unreadable entry", e);
            return FileVisitResult.CONTINUE;
        }

        /**
         * A folder whose entries stopped being readable partway: the entries read
         * so far are kept. The default would rethrow, failing the whole list.
         */
        @Override
        public FileVisitResult postVisitDirectory(Path folder, @Nullable IOException e) throws IOException {
            if (e != null && folder.equals(dir)) {
                throw e;
            }
            if (e != null) {
                LOG.log(Level.WARNING, "skipped the rest of an unreadable folder", e);
            }
            return FileVisitResult.CONTINUE;
        }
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
     * Reads one note. A binary file is refused from its first bytes, so that a
     * large photo or PDF is never read whole.
     *
     * @param path the note's path, e.g. "work/Standup.md"
     * @throws IllegalArgumentException when the path isn't one of a note of
     *                                  this folder (e.g. "../x", ".x", "a/.b/c")
     * @throws NotTextException         when the file isn't UTF-8 text
     * @throws IOException              when the file can't be read
     */
    public Note read(String path) throws IOException {
        Path file = resolve(path);
        try (InputStream in = Files.newInputStream(file)) {
            if (RawText.isBinary(in)) {
                throw new NotTextException(path);
            }
        }
        try {
            return new Note(path, decodeUtf8(Files.readAllBytes(file)));
        } catch (CharacterCodingException e) {
            throw new NotTextException(path);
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
     *                                  of this folder
     * @throws IOException              when the file can't be written; the old
     *                                  file, if any, is then unchanged
     */
    public void write(Note note) throws IOException {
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
            LOG.info("wrote " + note.path());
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
     * @throws IOException              when the file can't be deleted; once it
     *                                  is, a folder that can't be removed is
     *                                  only logged
     */
    public void delete(String path) throws IOException {
        Path file = resolve(path);
        if (Files.deleteIfExists(file)) {
            LOG.info("deleted " + path);
            tidyFolders(file.getParent(), dir);
        }
    }

    /**
     * After a move or a delete that succeeded: removes the folders left empty,
     * and only logs a failure, since the note did move.
     */
    private void tidyFolders(@Nullable Path folder, Path upTo) {
        try {
            removeEmptyFolders(folder, upTo);
        } catch (IOException e) {
            LOG.log(Level.WARNING, "empty folder not removed", e);
        }
    }

    /**
     * Removes the folder and its parents while empty, up to {@code upTo}
     * included, never the notes folder.
     */
    private void removeEmptyFolders(@Nullable Path folder, Path upTo) throws IOException {
        for (Path f = folder; f != null && !f.equals(dir) && f.startsWith(upTo); f = f.getParent()) {
            try (DirectoryStream<Path> entries = Files.newDirectoryStream(f)) {
                if (entries.iterator().hasNext()) {
                    return;
                }
            }
            Files.delete(f);
        }
    }

    /** Why a name can't be used. */
    public enum NameProblem {
        EMPTY,
        /** "/" separates folders: it can't be in a name. */
        SLASH,
        /**
         * The NUL character ends a name in the file system, which refuses it; it
         * can only come from pasted text.
         */
        NUL,
        /** A name starting with "." would make the note hidden. */
        HIDDEN,
        /**
         * More than the 255 bytes (UTF-8) a file name can have on Linux and Android.
         */
        TOO_LONG,
        /** Another file or folder of the same folder has this name (case-sensitive). */
        TAKEN
    }

    /** The longest file name Linux and Android accept, in bytes. */
    private static final int MAX_NAME_BYTES = 255;

    /**
     * Why a name can't be given to a note of a folder, or null when it can.
     *
     * @param tag  the folder, "" for the root
     * @param name the file name, extension included
     */
    public @Nullable NameProblem checkName(String tag, String name) {
        NameProblem problem = checkName(name);
        if (problem != null) {
            return problem;
        }
        if (!tag.isEmpty() && !isNotePath(tag)) {
            throw new IllegalArgumentException("not a note folder");
        }
        return Files.exists(dir.resolve(tag.isEmpty() ? name : tag + "/" + name), LinkOption.NOFOLLOW_LINKS)
                ? NameProblem.TAKEN
                : null;
    }

    /**
     * The rules that don't depend on the folder; null when the name follows them.
     */
    static @Nullable NameProblem checkName(String name) {
        if (name.isEmpty()) {
            return NameProblem.EMPTY;
        }
        if (name.contains("/")) {
            return NameProblem.SLASH;
        }
        if (name.indexOf('\0') >= 0) {
            return NameProblem.NUL;
        }
        if (name.startsWith(".")) {
            return NameProblem.HIDDEN;
        }
        if (name.getBytes(StandardCharsets.UTF_8).length > MAX_NAME_BYTES) {
            return NameProblem.TOO_LONG;
        }
        return null;
    }

    /**
     * A new note's first path, at the root: its creation time,
     * "YYYYMMDD-HHMMSS", without extension. Null when that name is taken (a note
     * created in the same second): the new note is then refused, never named
     * otherwise.
     *
     * <p>
     * The time is read as written in {@code createdAt}, in its own offset, not
     * converted: a note created at 23:30 local time is named 23:30 wherever the
     * name is read.
     *
     * <p>
     * The name is free when this returns; write the note right away.
     */
    public @Nullable String newPath(OffsetDateTime createdAt) {
        String name = NAME_FORMAT.format(createdAt);
        return checkName("", name) == null ? name : null;
    }

    /**
     * Moves a note: a new name, a new folder, or both. Creates the folders it
     * needs, and removes those it leaves empty. Never replaces anything.
     *
     * @throws IllegalArgumentException   when a path isn't one of a note of this
     *                                    folder
     * @throws FileAlreadyExistsException when {@code to} is taken
     * @throws IOException                when the file can't be moved; it's then
     *                                    where it was, and the folders made for
     *                                    it are removed. Once it moved, a folder
     *                                    that can't be removed is only logged
     */
    public void move(String from, String to) throws IOException {
        Path source = resolve(from);
        Path target = resolve(to);
        Note destination = new Note(to);
        NameProblem problem = checkName(destination.name());
        if (problem != null) {
            throw new IllegalArgumentException("not a note name: " + problem);
        }
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new FileAlreadyExistsException("note path taken");
        }
        Path targetFolder = Objects.requireNonNull(target.getParent());
        // the highest folder this move creates, to remove only those on failure
        Path created = null;
        for (Path f = targetFolder; !f.equals(dir)
                && !Files.exists(f, LinkOption.NOFOLLOW_LINKS); f = Objects.requireNonNull(f.getParent())) {
            created = f;
        }
        Files.createDirectories(targetFolder);
        try {
            // without REPLACE_EXISTING: fails rather than replace a file that
            // appeared since the check
            Files.move(source, target);
        } catch (IOException e) {
            if (created != null) {
                try {
                    removeEmptyFolders(targetFolder, created);
                } catch (IOException cleanup) {
                    e.addSuppressed(cleanup);
                }
            }
            throw e;
        }
        LOG.info("moved " + from + " to " + to);
        tidyFolders(source.getParent(), dir);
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
