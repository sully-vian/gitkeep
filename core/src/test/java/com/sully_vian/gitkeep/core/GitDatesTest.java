package com.sully_vian.gitkeep.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;

import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.ObjectId;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitDatesTest {

    @TempDir
    Path dir;

    @TempDir
    Path otherDir;

    private final TestGit.StepClock clock = new TestGit.StepClock(TestGit.T0);

    @BeforeAll
    static void isolate() {
        TestGit.isolate();
    }

    @AfterAll
    static void restore() {
        TestGit.restore();
    }

    private GitRepo open() throws IOException, GitAPIException {
        return GitRepo.open(dir, TestGit.NAME, TestGit.EMAIL, clock);
    }

    private Path datesFile() {
        return dir.resolve(".git").resolve(GitRepo.DATES_FILE);
    }

    /** The dates of a walk of the whole history, without the saved ones. */
    private Map<String, GitDates.FileDates> walkedFromScratch() throws Exception {
        Files.deleteIfExists(datesFile());
        try (GitRepo fresh = open()) {
            return fresh.dates();
        }
    }

    /** Commits a new file each time: as many commits as asked. */
    private void commitMany(GitRepo repo, String prefix, int count) throws Exception {
        for (int i = 0; i < count; i++) {
            write(prefix + i + ".md", i + "\n");
            commitLater(repo, clock);
        }
    }

    private void write(String name, String text) throws IOException {
        Path file = dir.resolve(name);
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.write(file, text.getBytes(StandardCharsets.UTF_8));
    }

    /** Moves the clock, then commits. */
    private static Instant commitLater(GitRepo repo, TestGit.StepClock clock) throws Exception {
        Instant at = clock.advance(60);
        assertNotNull(repo.commit());
        return at;
    }

    @Test
    void addedAndLastEdited() throws Exception {
        try (GitRepo repo = open()) {
            write("a.md", "1\n");
            write("b.md", "1\n");
            Instant added = commitLater(repo, clock);
            write("a.md", "2\n");
            Instant edited = commitLater(repo, clock);

            Map<String, GitDates.FileDates> dates = repo.dates();
            assertEquals(new GitDates.FileDates(added, edited), dates.get("a.md"));
            assertEquals(new GitDates.FileDates(added, added), dates.get("b.md"));
            // the setup commit's files too
            assertEquals(new GitDates.FileDates(TestGit.T0, TestGit.T0), dates.get(GitRepo.ATTRIBUTES));
            assertEquals(4, dates.size());

            assertEquals(edited, repo.lastEdits().get("a.md"));
        }
    }

    @Test
    void uncommittedFilesHaveNoDates() throws Exception {
        try (GitRepo repo = open()) {
            write("a.md", "1\n");
            assertFalse(repo.lastEdits().containsKey("a.md"));
        }
    }

    @Test
    void deletedFilesAreForgotten() throws Exception {
        try (GitRepo repo = open()) {
            write("a.md", "1\n");
            commitLater(repo, clock);
            Files.delete(dir.resolve("a.md"));
            commitLater(repo, clock);
            assertFalse(repo.dates().containsKey("a.md"));

            write("a.md", "again\n");
            Instant again = commitLater(repo, clock);
            assertEquals(new GitDates.FileDates(again, again), repo.dates().get("a.md"));
        }
    }

    @Test
    void filesInFoldersHaveDates() throws Exception {
        try (GitRepo repo = open()) {
            write("work/meetings/Standup.md", "1\n");
            Instant added = commitLater(repo, clock);
            write("work/meetings/Standup.md", "2\n");
            Instant edited = commitLater(repo, clock);
            Map<String, GitDates.FileDates> dates = repo.dates();
            assertEquals(new GitDates.FileDates(added, edited), dates.get("work/meetings/Standup.md"));
            assertFalse(dates.containsKey("work"));
            assertFalse(dates.containsKey("work/meetings"));
        }
    }

    private static final String LONG_TEXT = "first line\nsecond line\nthird line\nfourth line\n";

    @Test
    void renamedFilesKeepTheirAddedDate() throws Exception {
        try (GitRepo repo = open()) {
            write("todo.txt", LONG_TEXT);
            Instant added = commitLater(repo, clock);
            Files.createDirectories(dir.resolve("work"));
            Files.move(dir.resolve("todo.txt"), dir.resolve("work/todo.txt"));
            Instant moved = commitLater(repo, clock);
            Files.move(dir.resolve("work/todo.txt"), dir.resolve("work/Todo list"));
            write("work/Todo list", LONG_TEXT + "fifth line\n");
            Instant renamed = commitLater(repo, clock);

            Map<String, GitDates.FileDates> dates = repo.dates();
            assertFalse(dates.containsKey("todo.txt"));
            assertFalse(dates.containsKey("work/todo.txt"));
            assertEquals(new GitDates.FileDates(added, renamed), dates.get("work/Todo list"));
            assertNotEquals(moved, renamed);
        }
    }

    @Test
    void readFailingPartwayIsReadAgainFromScratch() throws Exception {
        try (GitRepo repo = open()) {
            write("todo.txt", LONG_TEXT);
            Instant added = commitLater(repo, clock);
            // read up to the add: the next read starts after it
            repo.readDates();
            Files.createDirectories(dir.resolve("work"));
            Files.move(dir.resolve("todo.txt"), dir.resolve("work/todo.txt"));
            Instant moved = commitLater(repo, clock);
            write("b.md", "1\n");
            commitLater(repo, clock);

            // the last commit's tree can't be read: the read fails after the
            // rename was read
            ObjectId tree = Objects.requireNonNull(repo.repository().resolve("HEAD^{tree}"));
            String name = tree.name();
            Path object = dir.resolve(".git/objects").resolve(name.substring(0, 2)).resolve(name.substring(2));
            byte[] saved = Files.readAllBytes(object);
            Files.delete(object);
            assertThrows(IOException.class, repo::readDates);

            Files.write(object, saved);
            repo.readDates();
            // not the rename's time, from replaying the rename without its old
            // path
            assertEquals(new GitDates.FileDates(added, moved), repo.dates().get("work/todo.txt"));
        }
        Map<String, GitDates.FileDates> reread;
        try (GitRepo repo = open()) {
            reread = repo.dates();
        }
        assertEquals(walkedFromScratch(), reread);
    }

    @Test
    void movedOverAnotherFileIsAnEdit() throws Exception {
        try (GitRepo repo = open()) {
            write("a.md", LONG_TEXT);
            Instant aAdded = commitLater(repo, clock);
            write("b.md", "other\n");
            commitLater(repo, clock);
            // b's content replaces a's: as for git without break detection, a
            // was edited and b deleted
            Files.move(dir.resolve("b.md"), dir.resolve("a.md"), StandardCopyOption.REPLACE_EXISTING);
            Instant moved = commitLater(repo, clock);

            Map<String, GitDates.FileDates> dates = repo.dates();
            assertEquals(new GitDates.FileDates(aAdded, moved), dates.get("a.md"));
            assertFalse(dates.containsKey("b.md"));
        }
    }

    @Test
    void cacheMatchesFreshWalk() throws Exception {
        Map<String, GitDates.FileDates> cached;
        try (GitRepo repo = open()) {
            write("a.md", "1\n");
            write("b.md", "1\n");
            commitLater(repo, clock);
            // read once: later updates only walk the new commits
            repo.dates();
            write("a.md", "2\n");
            Files.delete(dir.resolve("b.md"));
            write("c.md", "1\n");
            commitLater(repo, clock);
            write("c.md", "2\n");
            commitLater(repo, clock);
            write("work/d.md", LONG_TEXT);
            commitLater(repo, clock);
            Files.move(dir.resolve("work/d.md"), dir.resolve("e.md"));
            commitLater(repo, clock);
            cached = repo.dates();
        }
        // a walk of the whole history, without the saved dates
        Files.delete(datesFile());
        try (GitRepo repo = open()) {
            assertEquals(repo.dates(), cached);
        }
    }

    @Test
    void savedDatesAreKeptForTheNextOpen() throws Exception {
        Instant added;
        try (GitRepo repo = open()) {
            write("a.md", "1\n");
            added = commitLater(repo, clock);
            repo.dates();
        }
        try (GitRepo repo = open()) {
            // read from the file, before any walk
            assertEquals(added, repo.lastEdits().get("a.md"));
        }
    }

    @Test
    void savedDatesOfAnotherHistoryAreReadAgain() throws Exception {
        try (GitRepo other = GitRepo.open(otherDir, TestGit.NAME, TestGit.EMAIL, clock)) {
            Files.write(otherDir.resolve("other.md"), "x\n".getBytes(StandardCharsets.UTF_8));
            commitLater(other, clock);
            other.dates();
        }
        try (GitRepo repo = open()) {
            write("a.md", "1\n");
            commitLater(repo, clock);
        }
        // e.g. a history replaced by a first sync
        Files.copy(otherDir.resolve(".git").resolve(GitRepo.DATES_FILE), datesFile(),
                StandardCopyOption.REPLACE_EXISTING);
        Map<String, GitDates.FileDates> dates;
        try (GitRepo repo = open()) {
            // forgotten: few commits to read again
            assertTrue(repo.updateDates());
            dates = repo.dates();
        }
        assertFalse(dates.containsKey("other.md"));
        assertEquals(walkedFromScratch(), dates);
    }

    @Test
    void unreadableSavedDatesAreReadAgain() throws Exception {
        try (GitRepo repo = open()) {
            write("a.md", "1\n");
            commitLater(repo, clock);
        }
        Files.write(datesFile(), "not dates".getBytes(StandardCharsets.UTF_8));
        Map<String, GitDates.FileDates> dates;
        try (GitRepo repo = open()) {
            assertTrue(repo.lastEdits().isEmpty());
            dates = repo.dates();
        }
        assertTrue(dates.containsKey("a.md"));
        assertEquals(walkedFromScratch(), dates);
    }

    @Test
    void fewNewCommitsAreReadAtOnce() throws Exception {
        try (GitRepo repo = open()) {
            repo.dates();
            write("a.md", "1\n");
            Instant added = commitLater(repo, clock);
            assertTrue(repo.updateDates());
            assertEquals(added, repo.lastEdits().get("a.md"));
        }
    }

    @Test
    void manyNewCommitsAreLeftForReadDates() throws Exception {
        try (GitRepo repo = open()) {
            commitMany(repo, "n", GitRepo.FEW_COMMITS + 5);
            assertFalse(repo.updateDates());
            assertFalse(repo.lastEdits().containsKey("n0.md"));

            repo.readDates();
            assertTrue(repo.lastEdits().containsKey("n0.md"));
            assertTrue(repo.lastEdits().containsKey("n" + (GitRepo.FEW_COMMITS + 4) + ".md"));
            // nothing left
            assertTrue(repo.updateDates());
        }
    }
}
