package com.sully_vian.gitkeep.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class NoteStoreTest {

    private static final Path FIXTURES = TestFiles.fixturesDir();

    @TempDir
    Path dir;

    private void file(String path, String text) throws IOException {
        Path file = dir.resolve(path);
        Files.createDirectories(Objects.requireNonNull(file.getParent()));
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    // --- list

    @Test
    void emptyFolder() throws IOException {
        assertTrue(new NoteStore(dir).list().isEmpty());
    }

    @Test
    void missingFolderHasNoNotes() throws IOException {
        assertTrue(new NoteStore(dir.resolve("missing")).list().isEmpty());
    }

    @Test
    void listsEveryFixtureAsItIs() throws IOException {
        List<String> paths = TestFiles.fixturePaths();
        for (String path : paths) {
            Path copy = dir.resolve(path);
            Files.createDirectories(Objects.requireNonNull(copy.getParent()));
            Files.copy(FIXTURES.resolve(path), copy);
        }

        NoteStore store = new NoteStore(dir);
        assertEquals(paths, store.list());
        List<String> readOnly = new ArrayList<>();
        for (String path : paths) {
            Note note = store.read(path);
            if (note.readOnly()) {
                readOnly.add(note.path());
            } else {
                // the whole file, header included
                assertEquals(Files.readString(FIXTURES.resolve(note.path())), note.content());
            }
        }
        // the files that aren't UTF-8: an image, and text in another encoding
        assertEquals(List.of("français/Latin-1.txt", "photos/pixel.png"), readOnly);
    }

    @Test
    void folderFailingPartwayKeepsTheOtherNotes() throws IOException {
        NoteStore store = new NoteStore(dir);
        NoteStore.NoteFinder finder = store.new NoteFinder();
        // what walkFileTree reports when a folder's entries fail partway
        assertEquals(FileVisitResult.CONTINUE,
                finder.postVisitDirectory(dir.resolve("work"), new IOException("entries failed")));
        assertEquals(FileVisitResult.CONTINUE, finder.postVisitDirectory(dir.resolve("work"), null));
        assertEquals(FileVisitResult.CONTINUE,
                finder.visitFileFailed(dir.resolve("work"), new IOException("not readable")));
    }

    @Test
    void notesFolderFailingIsAnError() {
        NoteStore store = new NoteStore(dir);
        NoteStore.NoteFinder finder = store.new NoteFinder();
        // an empty list would look like no notes at all
        assertThrows(IOException.class, () -> finder.visitFileFailed(dir, new IOException("not readable")));
        assertThrows(IOException.class, () -> finder.postVisitDirectory(dir, new IOException("entries failed")));
    }

    @Test
    void unreadableNotesFolderIsAnError() throws IOException {
        Files.createDirectory(dir.resolve("notes"), PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString("-wx------")));
        assertThrows(IOException.class, () -> new NoteStore(dir.resolve("notes")).list());
    }

    @Test
    void listReadsNothing() throws IOException {
        // a file that can't be read is still listed: only opening it fails
        file("secret.md", "x");
        Files.setPosixFilePermissions(dir.resolve("secret.md"), PosixFilePermissions.fromString("-w-------"));
        NoteStore store = new NoteStore(dir);
        assertEquals(List.of("secret.md"), store.list());
        assertThrows(IOException.class, () -> store.read("secret.md"));
    }

    @Test
    void everyFileAtAnyDepthIsANote() throws IOException {
        file("b.md", "");
        file("todo.txt", "");
        file("Ideas", "");
        file("work/Standup.md", "");
        file("work/meetings/Standup.md", "");
        file("home/Standup.md", "");
        assertEquals(List.of("Ideas", "b.md", "home/Standup.md", "todo.txt", "work/Standup.md",
                "work/meetings/Standup.md"), new NoteStore(dir).list());
    }

    @Test
    void hiddenFilesAndFoldersAreNotNotes() throws IOException {
        file("note", "");
        file(".gitattributes", "");
        file(".git/HEAD", "");
        file("work/.a.tmp", "");
        file("work/.hidden/inside.md", "");
        Files.createDirectory(dir.resolve("empty"));
        assertEquals(List.of("note"), new NoteStore(dir).list());
    }

    @Test
    void symbolicLinksAreNotNotes() throws IOException {
        file("real", "x");
        file("folder/inside", "x");
        Files.createSymbolicLink(dir.resolve("link"), dir.resolve("real"));
        Files.createSymbolicLink(dir.resolve("linked-folder"), dir.resolve("folder"));
        assertEquals(List.of("folder/inside", "real"), new NoteStore(dir).list());
    }

    @Test
    void invalidUtf8IsReadReadOnly() throws IOException {
        file("a", "fine");
        Files.write(dir.resolve("photo.jpg"), new byte[] { 'x', (byte) 0xFF, (byte) 0xC3 });
        NoteStore store = new NoteStore(dir);
        assertEquals(List.of("a", "photo.jpg"), store.list());
        assertFalse(store.read("a").readOnly());
        assertTrue(store.read("photo.jpg").readOnly());
    }

    @Test
    void fileInsteadOfFolderHasNoNotes() throws IOException {
        file("not-a-folder", "");
        assertTrue(new NoteStore(dir.resolve("not-a-folder")).list().isEmpty());
    }

    // --- read

    @Test
    void readsTheWholeFile() throws IOException {
        String text = "---\ntitle: \"Hello\"\n---\n\nBody\r\nno final newline";
        file("work/Hello.md", text);
        Note note = new NoteStore(dir).read("work/Hello.md");
        assertEquals("work/Hello.md", note.path());
        assertEquals(text, note.content());
        assertFalse(note.readOnly());
    }

    @Test
    void readsUnicode() throws IOException {
        file("été 📝", "été 📝\n");
        assertEquals("été 📝\n", new NoteStore(dir).read("été 📝").content());
    }

    @Test
    void missingNoteFails() {
        assertThrows(IOException.class, () -> new NoteStore(dir).read("missing.md"));
    }

    @Test
    void invalidUtf8IsReadOnly() throws IOException {
        Files.write(dir.resolve("a.md"), new byte[] { 'x', (byte) 0xFF });
        Note note = new NoteStore(dir).read("a.md");
        assertTrue(note.readOnly());
        assertEquals("x\uFFFD", note.content());
    }

    @ParameterizedTest
    @ValueSource(strings = { "", "/a", "../a.md", "a/../b", "a//b", "a/", ".hidden.md", "work/.a", ".git/HEAD" })
    void pathOutsideTheNotesIsRefused(String path) {
        assertThrows(IllegalArgumentException.class, () -> new NoteStore(dir).read(path));
    }

    // --- write

    /** Every file and folder under the notes folder, hidden ones included. */
    private List<String> allFiles() throws IOException {
        try (Stream<Path> files = Files.walk(dir)) {
            return files.filter(f -> !f.equals(dir)).map(f -> dir.relativize(f).toString()).sorted().toList();
        }
    }

    @Test
    void writesTheContentExactly() throws IOException {
        String text = "---\ntitle: x\n---\nÉté 📝\r\nno final newline";
        new NoteStore(dir).write(new Note("a.md", text));
        assertArrayEquals(text.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(dir.resolve("a.md")));
    }

    @Test
    void writtenNoteReadsBack() throws IOException {
        NoteStore store = new NoteStore(dir);
        Note note = new Note("Ideas", "Body\n");
        store.write(note);
        assertEquals(note, store.read("Ideas"));
    }

    @Test
    void writeCreatesTheFolders() throws IOException {
        Path notes = dir.resolve("notes");
        new NoteStore(notes).write(new Note("work/meetings/a.md", "x"));
        assertTrue(Files.isRegularFile(notes.resolve("work/meetings/a.md")));
    }

    @Test
    void writeReplacesTheFile() throws IOException {
        NoteStore store = new NoteStore(dir);
        store.write(new Note("work/a.md", "old\n"));
        store.write(new Note("work/a.md", "new\n"));
        assertEquals("new\n", store.read("work/a.md").content());
        assertEquals(List.of("work", "work/a.md"), allFiles());
    }

    @Test
    void readOnlyNoteIsNeverWritten() throws IOException {
        Files.write(dir.resolve("photo.jpg"), new byte[] { (byte) 0xFF });
        NoteStore store = new NoteStore(dir);
        Note photo = store.read("photo.jpg");
        assertThrows(IllegalArgumentException.class, () -> store.write(photo));
        assertArrayEquals(new byte[] { (byte) 0xFF }, Files.readAllBytes(dir.resolve("photo.jpg")));
    }

    @Test
    void failedWriteLeavesNoTempFile() throws IOException {
        // a folder where the note's file should be: the final rename fails
        file("a.md/inside", "");
        assertThrows(IOException.class, () -> new NoteStore(dir).write(new Note("a.md", "x")));
        assertEquals(List.of("a.md", "a.md/inside"), allFiles());
    }

    @ParameterizedTest
    @ValueSource(strings = { "../a.md", ".hidden.md", "a/.b" })
    void writeOutsideTheNotesIsRefused(String path) throws IOException {
        assertThrows(IllegalArgumentException.class, () -> new NoteStore(dir).write(new Note(path, "x")));
        assertTrue(allFiles().isEmpty());
    }

    // --- delete

    @Test
    void deleteRemovesTheFile() throws IOException {
        file("a.md", "");
        file("b.md", "");
        new NoteStore(dir).delete("a.md");
        assertEquals(List.of("b.md"), allFiles());
    }

    @Test
    void deleteRemovesTheFoldersLeftEmpty() throws IOException {
        file("work/meetings/a.md", "");
        file("work/b.md", "");
        NoteStore store = new NoteStore(dir);
        store.delete("work/meetings/a.md");
        assertEquals(List.of("work", "work/b.md"), allFiles());
        store.delete("work/b.md");
        assertTrue(allFiles().isEmpty());
        // the notes folder itself stays
        assertTrue(Files.isDirectory(dir));
    }

    @Test
    void folderWithHiddenFilesIsKept() throws IOException {
        file("work/a.md", "");
        file("work/.keep", "");
        new NoteStore(dir).delete("work/a.md");
        assertEquals(List.of("work", "work/.keep"), allFiles());
    }

    @Test
    void deleteMissingNoteDoesNothing() throws IOException {
        new NoteStore(dir).delete("missing.md");
        assertTrue(allFiles().isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = { "../a.md", ".hidden.md", "a/.b" })
    void deleteOutsideTheNotesIsRefused(String path) {
        assertThrows(IllegalArgumentException.class, () -> new NoteStore(dir).delete(path));
    }

    // --- names

    @Test
    void freeNameIsFine() throws IOException {
        file("work/a.md", "");
        NoteStore store = new NoteStore(dir);
        assertNull(store.checkName("", "Groceries.md"));
        assertNull(store.checkName("work", "b.md"));
        // a name taken in another folder is free here
        assertNull(store.checkName("", "a.md"));
        assertNull(store.checkName("home", "a.md"));
        // anything else is allowed, as on Linux
        assertNull(store.checkName("", "a b\\c:*?\"<>|. "));
    }

    @Test
    void nameProblems() throws IOException {
        file("work/a.md", "");
        NoteStore store = new NoteStore(dir);
        assertEquals(NoteStore.NameProblem.EMPTY, store.checkName("", ""));
        assertEquals(NoteStore.NameProblem.SLASH, store.checkName("", "a/b"));
        // refused before the folder is looked at: Path refuses it with an unchecked
        // exception
        assertEquals(NoteStore.NameProblem.NUL, store.checkName("", "a\0b"));
        assertEquals(NoteStore.NameProblem.NUL, store.checkName("work", "a\0b"));
        assertEquals(NoteStore.NameProblem.HIDDEN, store.checkName("", ".a"));
        assertEquals(NoteStore.NameProblem.HIDDEN, store.checkName("", ".."));
        assertEquals(NoteStore.NameProblem.TOO_LONG, store.checkName("", "é".repeat(128)));
        assertNull(store.checkName("", "a".repeat(255)));
        assertEquals(NoteStore.NameProblem.TAKEN, store.checkName("work", "a.md"));
        // a folder takes the name too
        assertEquals(NoteStore.NameProblem.TAKEN, store.checkName("", "work"));
    }

    @Test
    void namesAreCaseSensitive() throws IOException {
        file("Todo.md", "");
        assertNull(new NoteStore(dir).checkName("", "todo.md"));
    }

    // --- move

    @Test
    void moveRenames() throws IOException {
        file("a.md", "x");
        NoteStore store = new NoteStore(dir);
        store.move("a.md", "b.txt");
        assertEquals(List.of("b.txt"), allFiles());
        assertEquals("x", store.read("b.txt").content());
    }

    @Test
    void moveToAnotherFolderCreatesItAndRemovesTheEmptyOne() throws IOException {
        file("work/a.md", "x");
        NoteStore store = new NoteStore(dir);
        store.move("work/a.md", "home/lists/a.md");
        assertEquals(List.of("home", "home/lists", "home/lists/a.md"), allFiles());
    }

    @Test
    void moveNeverReplaces() throws IOException {
        file("a.md", "a");
        file("b.md", "b");
        NoteStore store = new NoteStore(dir);
        assertThrows(FileAlreadyExistsException.class, () -> store.move("a.md", "b.md"));
        assertEquals("a", store.read("a.md").content());
        assertEquals("b", store.read("b.md").content());
    }

    @Test
    void moveOntoAFolderIsRefused() throws IOException {
        file("a.md", "a");
        file("work/b.md", "b");
        assertThrows(FileAlreadyExistsException.class, () -> new NoteStore(dir).move("a.md", "work"));
    }

    @Test
    void failedMoveLeavesNoNewFolder() throws IOException {
        file("a.md", "a");
        NoteStore store = new NoteStore(dir);
        assertThrows(IOException.class, () -> store.move("missing.md", "work/b.md"));
        assertEquals(List.of("a.md"), allFiles());
    }

    @Test
    void failedMoveKeepsFoldersThatExisted() throws IOException {
        file("a.md", "a");
        // an empty folder made elsewhere, e.g. on a computer
        Files.createDirectories(dir.resolve("archive/2026"));
        NoteStore store = new NoteStore(dir);
        assertThrows(IOException.class, () -> store.move("missing.md", "archive/2026/new/b.md"));
        assertEquals(List.of("a.md", "archive", "archive/2026"), allFiles());
    }

    /**
     * The folder left empty can't be removed (its parent is read-only), but the
     * note did move: no error, or the caller would think it's still there.
     */
    @Test
    void moveAndDeleteSucceedWhenTheOldFolderStays() throws IOException {
        file("p/a/x.md", "x");
        file("p/c/z.md", "z");
        Files.createDirectories(dir.resolve("p/b"));
        Path parent = dir.resolve("p");
        Files.setPosixFilePermissions(parent, PosixFilePermissions.fromString("r-x------"));
        try {
            NoteStore store = new NoteStore(dir);
            store.move("p/a/x.md", "p/b/y.md");
            assertEquals("x", store.read("p/b/y.md").content());
            store.delete("p/c/z.md");
            assertFalse(Files.exists(dir.resolve("p/c/z.md")));
        } finally {
            Files.setPosixFilePermissions(parent, PosixFilePermissions.fromString("rwx------"));
        }
        assertTrue(Files.isDirectory(dir.resolve("p/a")));
    }

    @ParameterizedTest
    @ValueSource(strings = { "../b", ".b", "work/.b", "" })
    void moveOutsideTheNotesIsRefused(String to) throws IOException {
        file("a.md", "a");
        assertThrows(IllegalArgumentException.class, () -> new NoteStore(dir).move("a.md", to));
        assertEquals(List.of("a.md"), allFiles());
    }

    @Test
    void moveTooLongIsRefused() throws IOException {
        file("a.md", "a");
        assertThrows(IllegalArgumentException.class, () -> new NoteStore(dir).move("a.md", "é".repeat(128)));
    }

    // --- newPath

    private static final OffsetDateTime CREATED = OffsetDateTime.parse("2026-11-17T14:30:52+01:00");

    @Test
    void newPathIsTheCreationTimeWithoutExtension() {
        assertEquals("20261117-143052", new NoteStore(dir).newPath(CREATED));
    }

    @Test
    void newPathPadsWithZeros() {
        OffsetDateTime early = OffsetDateTime.parse("2026-01-02T03:04:05+01:00");
        assertEquals("20260102-030405", new NoteStore(dir).newPath(early));
    }

    @Test
    void newPathKeepsTheOffsetsLocalTime() {
        // 23:30 in New York is already the next day in UTC: the name keeps 23:30
        OffsetDateTime evening = OffsetDateTime.parse("2026-11-17T23:30:00-05:00");
        assertEquals("20261117-233000", new NoteStore(dir).newPath(evening));
    }

    @Test
    void newPathInMissingFolder() {
        assertEquals("20261117-143052", new NoteStore(dir.resolve("missing")).newPath(CREATED));
    }

    @Test
    void takenNewPathIsRefused() throws IOException {
        file("20261117-143052", "");
        assertNull(new NoteStore(dir).newPath(CREATED));
    }

    @Test
    void sameTimeWithAnExtensionIsAnotherName() throws IOException {
        file("20261117-143052.md", "");
        assertEquals("20261117-143052", new NoteStore(dir).newPath(CREATED));
    }

    @Test
    void newPathIsAValidNotePath() throws IOException {
        NoteStore store = new NoteStore(dir);
        String path = Objects.requireNonNull(store.newPath(CREATED));
        store.write(new Note(path, "x"));
        assertEquals("x", store.read(path).content());
    }
}
