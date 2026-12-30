package com.sully_vian.gitkeep.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitRepoTest {

    @TempDir
    Path dir;

    @BeforeAll
    static void isolate() {
        TestGit.isolate();
    }

    @AfterAll
    static void restore() {
        TestGit.restore();
    }

    private GitRepo open() throws IOException, GitAPIException {
        return GitRepo.open(dir, TestGit.NAME, TestGit.EMAIL, TestGit.clock(TestGit.T0));
    }

    private static List<RevCommit> log(GitRepo repo) throws IOException, GitAPIException {
        List<RevCommit> commits = new ArrayList<>();
        for (RevCommit commit : Git.wrap(repo.repository()).log().call()) {
            commits.add(commit);
        }
        return commits;
    }

    private String read(String name) throws IOException {
        return new String(Files.readAllBytes(dir.resolve(name)), StandardCharsets.UTF_8);
    }

    // --- open

    @Test
    void createsRepositoryWithSetupCommit() throws Exception {
        try (GitRepo repo = open()) {
            Repository repository = repo.repository();
            assertEquals(GitRepo.BRANCH, repository.getBranch());
            assertEquals(dir.toFile(), repository.getWorkTree());

            List<RevCommit> commits = log(repo);
            assertEquals(1, commits.size());
            RevCommit setup = commits.get(0);
            assertEquals(GitRepo.SETUP_MESSAGE, setup.getFullMessage());
            assertEquals(TestGit.NAME, setup.getAuthorIdent().getName());
            assertEquals(TestGit.EMAIL, setup.getAuthorIdent().getEmailAddress());
            assertEquals(TestGit.T0, setup.getAuthorIdent().getWhen().toInstant());

            assertTrue(Git.wrap(repository).status().call().isClean());
        }
        assertEquals(GitRepo.ATTRIBUTES_TEXT, read(GitRepo.ATTRIBUTES));
        assertEquals(GitRepo.IGNORE_TEXT, read(GitRepo.IGNORE));
    }

    @Test
    void createsMissingFolder() throws Exception {
        dir = dir.resolve("notes");
        try (GitRepo repo = open()) {
            assertEquals(1, log(repo).size());
        }
        assertTrue(Files.isDirectory(dir.resolve(".git")));
    }

    @Test
    void reopeningAddsNoCommit() throws Exception {
        try (GitRepo repo = open()) {
            assertEquals(1, log(repo).size());
        }
        try (GitRepo repo = open()) {
            assertEquals(1, log(repo).size());
            assertTrue(Git.wrap(repo.repository()).status().call().isClean());
        }
    }

    @Test
    void existingNotesAreNotCommittedByOpen() throws Exception {
        Files.write(dir.resolve("a.md"), "a\n".getBytes(StandardCharsets.UTF_8));
        try (GitRepo repo = open()) {
            assertEquals(1, log(repo).size());
            assertEquals(1, Git.wrap(repo.repository()).status().call().getUntracked().size());
        }
    }

    @Test
    void writesBackMissingSetupFiles() throws Exception {
        open().close();
        Files.delete(dir.resolve(GitRepo.ATTRIBUTES));
        try (GitRepo repo = open()) {
            assertEquals(GitRepo.ATTRIBUTES_TEXT, read(GitRepo.ATTRIBUTES));
            // committed with the next commit, not by open
            assertEquals(1, log(repo).size());
        }
    }

    @Test
    void keepsExistingSetupFiles() throws Exception {
        Files.write(dir.resolve(GitRepo.IGNORE), "mine\n".getBytes(StandardCharsets.UTF_8));
        open().close();
        assertEquals("mine\n" + GitRepo.IGNORE_TEXT, read(GitRepo.IGNORE));
    }

    @Test
    void addsTempLineToOlderIgnore() throws Exception {
        // the older line ignored temp files at the root only
        write(GitRepo.IGNORE, "# Written by gitkeep: temp files of notes being saved\n/.*.tmp\n");
        open().close();
        assertEquals("# Written by gitkeep: temp files of notes being saved\n/.*.tmp\n"
                + GitRepo.IGNORE_TEXT, read(GitRepo.IGNORE));
    }

    @Test
    void addsUnionLineToOlderAttributes() throws Exception {
        String older = GitRepo.EOL_COMMENT + "\n" + GitRepo.EOL_LINE + "\n";
        // a repository set up before the union line existed
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            write(GitRepo.ATTRIBUTES, older);
            write(GitRepo.IGNORE, GitRepo.IGNORE_TEXT);
            git.add().addFilepattern(".").call();
            git.commit().setMessage(GitRepo.SETUP_MESSAGE).setSign(Boolean.FALSE).call();
        }
        try (GitRepo repo = open()) {
            assertEquals(GitRepo.ATTRIBUTES_TEXT, read(GitRepo.ATTRIBUTES));
            RevCommit commit = repo.commit();
            assertNotNull(commit);
            assertEquals("Edit .gitattributes", commit.getFullMessage());
        }
    }

    @Test
    void addsMissingAttributeLinesAfterTheUsersOwn() throws Exception {
        write(GitRepo.ATTRIBUTES, "*.png binary\n" + GitRepo.UNION_LINE);
        open().close();
        assertEquals("*.png binary\n" + GitRepo.UNION_LINE + "\n"
                + GitRepo.EOL_COMMENT + "\n" + GitRepo.EOL_LINE + "\n", read(GitRepo.ATTRIBUTES));
    }

    @Test
    void addsUnionLineForEveryFileAfterTheNotesOnly() throws Exception {
        // the line written before every text file was joined
        String older = GitRepo.EOL_COMMENT + "\n" + GitRepo.EOL_LINE + "\n*.md merge=union\n";
        write(GitRepo.ATTRIBUTES, older);
        open().close();
        assertEquals(older + GitRepo.UNION_COMMENT + "\n" + GitRepo.UNION_LINE + "\n", read(GitRepo.ATTRIBUTES));
    }

    @Test
    void completeAttributesAreLeftAlone() throws Exception {
        String mine = "* merge=union\n* text=auto eol=lf\n";
        write(GitRepo.ATTRIBUTES, mine);
        open().close();
        assertEquals(mine, read(GitRepo.ATTRIBUTES));
    }

    @Test
    void turnsOffGc() throws Exception {
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            assertEquals(-1, git.getRepository().getConfig().getInt("gc", "auto", -1));
        }
        try (GitRepo repo = open()) {
            assertEquals(0, repo.repository().getConfig().getInt("gc", "auto", -1));
        }
    }

    @Test
    void writesTheAuthorToTheConfig() throws Exception {
        try (GitRepo repo = open()) {
            // JGit then never looks up the host name for the reflog
            assertEquals(TestGit.NAME, repo.repository().getConfig().getString("user", null, "name"));
            assertEquals(TestGit.EMAIL, repo.repository().getConfig().getString("user", null, "email"));
        }
        // a repository opened by another author
        GitRepo.open(dir, "Other", "other@localhost", TestGit.clock(TestGit.T0)).close();
        try (Git git = Git.open(dir.toFile())) {
            assertEquals("Other", git.getRepository().getConfig().getString("user", null, "name"));
            assertEquals("other@localhost", git.getRepository().getConfig().getString("user", null, "email"));
        }
    }

    @Test
    void removesStaleIndexLock() throws Exception {
        open().close();
        Path lock = dir.resolve(".git/index.lock");
        Files.write(lock, new byte[0]);
        open().close();
        assertFalse(Files.exists(lock));
    }

    // --- commit

    private void write(String name, String text) throws IOException {
        Path file = dir.resolve(name);
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.write(file, text.getBytes(StandardCharsets.UTF_8));
    }

    /** The text of a file in the last commit. */
    private static String committed(GitRepo repo, String path) throws IOException {
        Repository repository = repo.repository();
        ObjectId tree = repository.resolve("HEAD^{tree}");
        try (TreeWalk walk = TreeWalk.forPath(repository, path, tree)) {
            assertNotNull(walk, "not committed: " + path);
            return new String(repository.open(walk.getObjectId(0)).getBytes(), StandardCharsets.UTF_8);
        }
    }

    private static boolean isCommitted(GitRepo repo, String path) throws IOException {
        Repository repository = repo.repository();
        try (TreeWalk walk = TreeWalk.forPath(repository, path, repository.resolve("HEAD^{tree}"))) {
            return walk != null;
        }
    }

    @Test
    void nothingChangedCommitsNothing() throws Exception {
        try (GitRepo repo = open()) {
            assertNull(repo.commit());
            assertEquals(1, log(repo).size());
        }
    }

    @Test
    void addEditDelete() throws Exception {
        try (GitRepo repo = open()) {
            write("a.md", "one\n");
            RevCommit add = repo.commit();
            assertNotNull(add);
            assertEquals("Add a.md", add.getFullMessage());
            assertEquals("one\n", committed(repo, "a.md"));

            assertNull(repo.commit());

            write("a.md", "two\n");
            RevCommit edit = repo.commit();
            assertNotNull(edit);
            assertEquals("Edit a.md", edit.getFullMessage());
            assertEquals("two\n", committed(repo, "a.md"));

            Files.delete(dir.resolve("a.md"));
            RevCommit delete = repo.commit();
            assertNotNull(delete);
            assertEquals("Delete a.md", delete.getFullMessage());
            assertFalse(isCommitted(repo, "a.md"));

            assertEquals(4, log(repo).size());
            assertTrue(Git.wrap(repo.repository()).status().call().isClean());
        }
    }

    @Test
    void severalFiles() throws Exception {
        try (GitRepo repo = open()) {
            write("b.md", "b\n");
            write("c.md", "c\n");
            write("d.md", "d\n");
            assertNotNull(repo.commit());

            write("a.md", "a\n");
            write("b.md", "b2\n");
            write("c.md", "c2\n");
            Files.delete(dir.resolve("d.md"));
            RevCommit commit = repo.commit();
            assertNotNull(commit);
            assertEquals("Add 1 note, edit 2, delete 1\n\n"
                    + "Add a.md\nEdit b.md\nEdit c.md\nDelete d.md\n", commit.getFullMessage());
        }
    }

    @Test
    void messages() {
        List<String> none = new ArrayList<>();
        List<GitRepo.Rename> noRename = new ArrayList<>();
        assertEquals("Edit 2 notes, delete 1\n\nEdit a.md\nEdit b.md\nDelete c.md\n",
                GitRepo.message(none, Arrays.asList("a.md", "b.md"), noRename, Arrays.asList("c.md")));
        assertEquals("Add 2 files\n\nAdd .gitattributes\nAdd a.md\n",
                GitRepo.message(Arrays.asList(".gitattributes", "a.md"), none, noRename, none));
        assertEquals("Delete x.txt", GitRepo.message(none, none, noRename, Arrays.asList("x.txt")));
        assertEquals("Edit 2 notes, rename 1\n\nEdit Groceries.md\nEdit work/meetings/Standup.md\n"
                + "Rename todo.txt to work/todo.txt\n",
                GitRepo.message(none, Arrays.asList("Groceries.md", "work/meetings/Standup.md"),
                        Arrays.asList(new GitRepo.Rename("todo.txt", "work/todo.txt")), none));
        assertEquals("Rename 2 files\n\nRename a to .hidden/a\nRename b to c\n",
                GitRepo.message(none, none, Arrays.asList(new GitRepo.Rename("a", ".hidden/a"),
                        new GitRepo.Rename("b", "c")), none));
    }

    @Test
    void otherRootFilesAreCommittedToo() throws Exception {
        try (GitRepo repo = open()) {
            write("todo.txt", "x\n");
            RevCommit commit = repo.commit();
            assertNotNull(commit);
            assertEquals("Add todo.txt", commit.getFullMessage());
        }
    }

    @Test
    void writtenBackSetupFileIsCommitted() throws Exception {
        open().close();
        Files.delete(dir.resolve(GitRepo.ATTRIBUTES));
        try (GitRepo repo = open()) {
            assertNull(repo.commit());
            // unchanged: written back with the same text
            assertEquals(1, log(repo).size());
        }
        write(GitRepo.IGNORE, "changed\n");
        try (GitRepo repo = open()) {
            RevCommit commit = repo.commit();
            assertNotNull(commit);
            assertEquals("Edit .gitignore", commit.getFullMessage());
        }
    }

    @Test
    void filesInFoldersAreCommitted() throws Exception {
        try (GitRepo repo = open()) {
            write("work/meetings/Standup.md", "a\n");
            write("b", "b\n");
            RevCommit add = repo.commit();
            assertNotNull(add);
            assertEquals("Add 2 notes\n\nAdd b\nAdd work/meetings/Standup.md\n", add.getFullMessage());
            assertEquals("a\n", committed(repo, "work/meetings/Standup.md"));

            write("work/meetings/Standup.md", "a2\n");
            RevCommit edit = repo.commit();
            assertNotNull(edit);
            assertEquals("Edit work/meetings/Standup.md", edit.getFullMessage());

            Files.delete(dir.resolve("work/meetings/Standup.md"));
            RevCommit delete = repo.commit();
            assertNotNull(delete);
            assertEquals("Delete work/meetings/Standup.md", delete.getFullMessage());
            assertTrue(Git.wrap(repo.repository()).status().call().isClean());
        }
    }

    @Test
    void hiddenFilesAreCommittedAsFiles() throws Exception {
        try (GitRepo repo = open()) {
            write(".config/app.json", "{}\n");
            write("a.md", "a\n");
            RevCommit commit = repo.commit();
            assertNotNull(commit);
            assertEquals("Add 2 files\n\nAdd .config/app.json\nAdd a.md\n", commit.getFullMessage());
        }
    }

    private static final String LONG_TEXT = "first line\nsecond line\nthird line\nfourth line\n";

    @Test
    void moveIsARename() throws Exception {
        try (GitRepo repo = open()) {
            write("todo.txt", LONG_TEXT);
            assertNotNull(repo.commit());

            Files.createDirectories(dir.resolve("work"));
            Files.move(dir.resolve("todo.txt"), dir.resolve("work/todo.txt"));
            RevCommit commit = repo.commit();
            assertNotNull(commit);
            assertEquals("Rename todo.txt to work/todo.txt", commit.getFullMessage());
            assertFalse(isCommitted(repo, "todo.txt"));
            assertEquals(LONG_TEXT, committed(repo, "work/todo.txt"));
        }
    }

    @Test
    void renameWithAnEditIsARename() throws Exception {
        try (GitRepo repo = open()) {
            write("a.md", LONG_TEXT);
            write("b.md", "b\n");
            assertNotNull(repo.commit());

            Files.delete(dir.resolve("a.md"));
            write("Shopping.md", LONG_TEXT + "fifth line\n");
            write("b.md", "b2\n");
            RevCommit commit = repo.commit();
            assertNotNull(commit);
            assertEquals("Edit 1 note, rename 1\n\nEdit b.md\nRename a.md to Shopping.md\n",
                    commit.getFullMessage());
        }
    }

    @Test
    void differentContentIsADeleteAndAnAdd() throws Exception {
        try (GitRepo repo = open()) {
            write("a.md", LONG_TEXT);
            assertNotNull(repo.commit());

            Files.delete(dir.resolve("a.md"));
            write("b.md", "something else entirely\n");
            RevCommit commit = repo.commit();
            assertNotNull(commit);
            assertEquals("Add 1 note, delete 1\n\nAdd b.md\nDelete a.md\n", commit.getFullMessage());
        }
    }

    @Test
    void tempFilesAreIgnored() throws Exception {
        try (GitRepo repo = open()) {
            write(".123456.tmp", "half a note");
            assertNull(repo.commit());
            assertTrue(Git.wrap(repo.repository()).status().call().getUntracked().isEmpty());
        }
    }

    @Test
    void tempFilesInFoldersAreIgnored() throws Exception {
        try (GitRepo repo = open()) {
            write("work/.123456.tmp", "half a note");
            assertTrue(Git.wrap(repo.repository()).status().call().getUntracked().isEmpty());
        }
    }

    @Test
    void crlfIsStoredAsLf() throws Exception {
        try (GitRepo repo = open()) {
            write("a.md", "one\r\ntwo\r\n");
            assertNotNull(repo.commit());
            assertEquals("one\ntwo\n", committed(repo, "a.md"));
        }
    }

    @Test
    void finishesInterruptedCommit() throws Exception {
        try (GitRepo repo = open()) {
            write("a.md", "a\n");
            write("b.md", "b\n");
            // staged by a commit killed before committing
            Git.wrap(repo.repository()).add().addFilepattern("a.md").call();
            RevCommit commit = repo.commit();
            assertNotNull(commit);
            assertEquals("Add 2 notes\n\nAdd a.md\nAdd b.md\n", commit.getFullMessage());
        }
    }

    @Test
    void stagedThenDeletedIsJustUnstaged() throws Exception {
        try (GitRepo repo = open()) {
            write("a.md", "a\n");
            Git.wrap(repo.repository()).add().addFilepattern("a.md").call();
            Files.delete(dir.resolve("a.md"));
            assertNull(repo.commit());
            assertTrue(Git.wrap(repo.repository()).status().call().isClean());
        }
    }

    @Test
    void authorAndTimeFromSettings() throws Exception {
        Instant later = TestGit.T0.plusSeconds(3600);
        open().close();
        write("a.md", "a\n");
        try (GitRepo repo = GitRepo.open(dir, "Someone", "someone@example.com", TestGit.clock(later))) {
            RevCommit commit = repo.commit();
            assertNotNull(commit);
            PersonIdent author = commit.getAuthorIdent();
            assertEquals("Someone", author.getName());
            assertEquals("someone@example.com", author.getEmailAddress());
            assertEquals(later, author.getWhen().toInstant());
            assertEquals(TestGit.ZONE.getRules().getOffset(later).getTotalSeconds() / 60,
                    author.getTimeZoneOffset());
            assertEquals(author, commit.getCommitterIdent());
        }
    }
}
