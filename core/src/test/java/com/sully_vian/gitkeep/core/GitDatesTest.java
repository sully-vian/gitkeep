package com.sully_vian.gitkeep.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.jgit.api.errors.GitAPIException;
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

    /** Runs a task at once, on the calling thread. */
    private static final Executor HERE = Runnable::run;

    /** For a slow thread that must not be used. */
    private static final Executor NEVER = task -> fail("walked on the slow thread");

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
            repo.updateDates(NEVER, HERE, () -> fail("no walk to wait for"));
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
            repo.updateDates(NEVER, HERE, () -> fail("no walk to wait for"));
            assertEquals(added, repo.lastEdits().get("a.md"));
        }
    }

    @Test
    void manyNewCommitsAreReadOnTheSlowThread() throws Exception {
        try (GitRepo repo = open()) {
            commitMany(repo, "n", GitRepo.FEW_COMMITS + 5);
            ArrayDeque<Runnable> slow = new ArrayDeque<>();
            ArrayDeque<Runnable> main = new ArrayDeque<>();
            AtomicInteger walked = new AtomicInteger();
            repo.updateDates(slow::add, main::add, walked::incrementAndGet);
            // asked again while the walk runs: nothing more
            repo.updateDates(slow::add, main::add, walked::incrementAndGet);
            assertEquals(1, slow.size());
            assertFalse(repo.lastEdits().containsKey("n0.md"));

            slow.remove().run();
            assertEquals(0, walked.get());
            main.remove().run();
            assertEquals(1, walked.get());
            assertTrue(repo.lastEdits().containsKey("n0.md"));
            assertTrue(repo.lastEdits().containsKey("n" + (GitRepo.FEW_COMMITS + 4) + ".md"));
            assertTrue(main.isEmpty());
            assertTrue(slow.isEmpty());
        }
    }

    @Test
    void commitsMadeDuringALongWalk() throws Exception {
        ExecutorService slow = Executors.newSingleThreadExecutor();
        BlockingQueue<Runnable> main = new LinkedBlockingQueue<>();
        Map<String, GitDates.FileDates> dates;
        try (GitRepo repo = open()) {
            commitMany(repo, "before", GitRepo.FEW_COMMITS * 3);
            AtomicInteger walked = new AtomicInteger();
            repo.updateDates(slow, main::add, walked::incrementAndGet);
            // the main thread keeps committing while the other one walks: edits,
            // adds, deletes
            for (int i = 0; i < 30; i++) {
                write("before" + i + ".md", "edited " + i + "\n");
                write("during" + i + ".md", i + "\n");
                if (i % 5 == 0) {
                    Files.delete(dir.resolve("before" + (i + 30) + ".md"));
                }
                commitLater(repo, clock);
            }
            Runnable end = main.poll(60, TimeUnit.SECONDS);
            assertNotNull(end, "the walk didn't end");
            end.run();
            assertEquals(1, walked.get());
            // then the commits made meanwhile, in one or more catch-ups
            while (!repo.lastEdits().containsKey("during29.md")) {
                repo.updateDates(slow, main::add, walked::incrementAndGet);
                Runnable next = main.poll(60, TimeUnit.SECONDS);
                if (next != null) {
                    next.run();
                }
            }
            dates = repo.dates();
        } finally {
            slow.shutdownNow();
        }
        assertEquals(walkedFromScratch(), dates);
    }
}
