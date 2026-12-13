package com.sully_vian.gitkeep.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectIdRef;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.RepositoryState;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.transport.RefSpec;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Two "phones", a and b, synced through a bare repository standing for the git
 * host. Every step runs at once on the calling thread.
 */
class SyncManagerTest {

    private static final Executor NOW = Runnable::run;

    @TempDir
    Path tmp;

    private final TestGit.StepClock clock = new TestGit.StepClock(TestGit.T0);

    private Path remoteDir;
    private SyncManager.Remote remote;
    private final List<GitRepo> opened = new ArrayList<>();

    @BeforeAll
    static void isolate() {
        TestGit.isolate();
    }

    @AfterAll
    static void restore() {
        TestGit.restore();
    }

    @BeforeEach
    void createRemote() throws Exception {
        remoteDir = tmp.resolve("remote.git");
        Git.init().setBare(true).setDirectory(remoteDir.toFile()).setInitialBranch("main").call().close();
        remote = new SyncManager.Remote(remoteDir.toUri().toString(), "user", "token");
    }

    @AfterEach
    void close() {
        for (GitRepo repo : opened) {
            repo.close();
        }
    }

    private GitRepo phone(String name) throws Exception {
        GitRepo repo = GitRepo.open(tmp.resolve(name), TestGit.NAME, TestGit.EMAIL, clock);
        opened.add(repo);
        return repo;
    }

    private static Path dir(GitRepo repo) {
        return repo.repository().getWorkTree().toPath();
    }

    private void write(GitRepo repo, String name, String text) throws IOException {
        writeBytes(repo, name, text.getBytes(StandardCharsets.UTF_8));
    }

    private void writeBytes(GitRepo repo, String name, byte[] bytes) throws IOException {
        clock.advance(60);
        Path file = dir(repo).resolve(name);
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.write(file, bytes);
    }

    private static String read(GitRepo repo, String name) throws IOException {
        return new String(Files.readAllBytes(dir(repo).resolve(name)), StandardCharsets.UTF_8);
    }

    private SyncManager.Result sync(GitRepo repo) {
        return sync(repo, remote);
    }

    private static SyncManager.Result sync(GitRepo repo, SyncManager.Remote remote) {
        CompletableFuture<SyncManager.Result> future = new SyncManager(repo, NOW, NOW).sync(remote);
        assertTrue(future.isDone());
        return future.join();
    }

    private static void assertOk(SyncManager.Result result) {
        assertEquals(SyncManager.Outcome.OK, result.outcome(), result.detail());
    }

    private static void assertCounts(SyncManager.Result result, int pulled, int pushed) {
        assertEquals(pulled, result.pulled(), "pulled");
        assertEquals(pushed, result.pushed(), "pushed");
    }

    private ObjectId remoteHead() throws IOException {
        try (Repository bare = Git.open(remoteDir.toFile()).getRepository()) {
            ObjectId id = bare.resolve("refs/heads/main");
            assertNotNull(id, "nothing pushed");
            return id;
        }
    }

    private static ObjectId head(GitRepo repo) throws IOException {
        ObjectId id = repo.repository().resolve("HEAD");
        assertNotNull(id);
        return id;
    }

    private static RevCommit lastCommit(GitRepo repo) throws Exception {
        return Git.wrap(repo.repository()).log().setMaxCount(1).call().iterator().next();
    }

    // --- connected repositories

    @Test
    void firstPhonePushesToEmptyRemote() throws Exception {
        GitRepo a = phone("a");
        write(a, "a.md", "a\n");
        SyncManager.Result result = sync(a);
        assertOk(result);
        assertFalse(result.changed());
        // the setup commit and the note's
        assertCounts(result, 0, 2);
        assertEquals(head(a), remoteHead());
        // the note was committed by the sync
        assertTrue(Git.wrap(a.repository()).status().call().isClean());
    }

    @Test
    void editsTravelBetweenPhones() throws Exception {
        GitRepo a = phone("a");
        GitRepo b = phone("b");
        write(a, "a.md", "a\n");
        write(b, "b.md", "b\n");
        assertOk(sync(a));
        SyncManager.Result fromA = sync(b);
        assertOk(fromA);
        assertTrue(fromA.changed());
        // same setup commit on both (same files, author and time): a's note in,
        // b's note and the merge out
        assertCounts(fromA, 1, 2);
        assertEquals("a\n", read(b, "a.md"));
        assertEquals(head(b), remoteHead());

        // a only has to fast-forward: no merge commit of its own
        SyncManager.Result fromB = sync(a);
        assertOk(fromB);
        assertTrue(fromB.changed());
        assertCounts(fromB, 2, 0);
        assertEquals("b\n", read(a, "b.md"));
        assertEquals(head(b), head(a));

        write(a, "a.md", "a2\n");
        assertCounts(sync(a), 0, 1);
        assertCounts(sync(b), 1, 0);
        assertEquals("a2\n", read(b, "a.md"));
        assertEquals(head(a), head(b));
    }

    @Test
    void editsOnBothSidesAreMerged() throws Exception {
        GitRepo a = phone("a");
        GitRepo b = phone("b");
        write(a, "a.md", "a\n");
        write(b, "b.md", "b\n");
        assertOk(sync(a));
        assertOk(sync(b));
        assertOk(sync(a));

        write(a, "a.md", "a2\n");
        write(b, "b.md", "b2\n");
        assertOk(sync(a));
        SyncManager.Result merged = sync(b);
        assertOk(merged);
        // a's edit in; b's edit and the merge out
        assertCounts(merged, 1, 2);

        RevCommit merge = lastCommit(b);
        assertEquals(2, merge.getParentCount());
        assertEquals(SyncManager.MERGE_MESSAGE, merge.getFullMessage());
        assertEquals(TestGit.NAME, merge.getAuthorIdent().getName());
        assertEquals(clock.instant(), merge.getCommitterIdent().getWhen().toInstant());
        assertEquals("a2\n", read(b, "a.md"));
        assertEquals(head(b), remoteHead());

        assertOk(sync(a));
        assertEquals("b2\n", read(a, "b.md"));
    }

    @Test
    void nothingToDo() throws Exception {
        GitRepo a = phone("a");
        write(a, "a.md", "a\n");
        assertOk(sync(a));
        ObjectId before = head(a);
        SyncManager.Result again = sync(a);
        assertOk(again);
        assertFalse(again.changed());
        assertCounts(again, 0, 0);
        assertEquals(before, head(a));
        assertEquals(before, remoteHead());
    }

    @Test
    void datesFollowMerges() throws Exception {
        GitRepo a = phone("a");
        GitRepo b = phone("b");
        write(a, "a.md", "a\n");
        write(b, "b.md", "b\n");
        assertOk(sync(a));
        assertOk(sync(b));
        assertTrue(b.dates().containsKey("a.md"));
        assertTrue(b.dates().containsKey("b.md"));
    }

    @Test
    void oneSyncAtATime() throws Exception {
        GitRepo a = phone("a");
        Queue<Runnable> tasks = new ArrayDeque<>();
        Executor later = tasks::add;
        SyncManager sync = new SyncManager(a, later, later);
        CompletableFuture<SyncManager.Result> first = sync.sync(remote);
        assertSame(first, sync.sync(remote));
        while (!tasks.isEmpty()) {
            tasks.remove().run();
        }
        assertOk(first.join());
        // a new one once it's over
        CompletableFuture<SyncManager.Result> second = sync.sync(remote);
        assertFalse(first == second);
    }

    @Test
    void pushRefusedIsTriedAgain() throws Exception {
        GitRepo a = phone("a");
        GitRepo b = phone("b");
        write(a, "a.md", "a\n");
        assertOk(sync(a));
        write(b, "b.md", "b\n");
        assertOk(sync(b));
        assertOk(sync(a));

        // b pushes between a's fetch and a's push: a's first push is refused
        write(a, "a.md", "a2\n");
        write(b, "b.md", "b2\n");
        // network tasks: start of the network steps, fetch, push
        int[] networkTasks = { 0 };
        Executor network = task -> {
            networkTasks[0]++;
            if (networkTasks[0] == 3) {
                assertOk(sync(b));
            }
            task.run();
        };
        List<String> logs = new ArrayList<>();
        Logger log = Logger.getLogger(SyncManager.class.getName());
        Handler handler = new Handler() {
            @Override
            public void publish(@Nullable LogRecord record) {
                if (record != null) {
                    logs.add(String.valueOf(record.getMessage()));
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        log.addHandler(handler);
        SyncManager.Result result;
        try {
            result = new SyncManager(a, NOW, network).sync(remote).join();
        } finally {
            log.removeHandler(handler);
        }
        assertTrue(logs.contains("push refused, the remote moved: once more"), logs.toString());
        assertOk(result);
        assertTrue(result.changed());
        // b's edit in; a's edit and the merge out, once
        assertCounts(result, 1, 2);
        assertEquals("b2\n", read(a, "b.md"));
        assertEquals(head(a), remoteHead());
    }

    // --- first connect

    /**
     * A remote made on a computer, with plain git: one note, on the given branch,
     * no setup files.
     */
    private SyncManager.Remote computerRemote(String name, String branch) throws Exception {
        Path bare = tmp.resolve(name + ".git");
        Git.init().setBare(true).setDirectory(bare.toFile()).setInitialBranch(branch).call().close();
        Path work = tmp.resolve(name + "-computer");
        try (Git git = Git.init().setDirectory(work.toFile()).setInitialBranch(branch).call()) {
            Files.write(work.resolve("c.md"), "c\n".getBytes(StandardCharsets.UTF_8));
            git.add().addFilepattern("c.md").call();
            git.commit().setMessage("Add c.md").setSign(false).setAuthor("Computer", "c@localhost")
                    .setCommitter("Computer", "c@localhost").call();
            git.push().setRemote(bare.toUri().toString())
                    .setRefSpecs(new RefSpec("refs/heads/" + branch + ":refs/heads/" + branch))
                    .call();
        }
        return new SyncManager.Remote(bare.toUri().toString(), "user", "token");
    }

    private static ObjectId remoteBranch(SyncManager.Remote remote, String branch) throws Exception {
        try (Repository bare = Git.open(new File(new URI(remote.url()))).getRepository()) {
            ObjectId id = bare.resolve("refs/heads/" + branch);
            assertNotNull(id, "no " + branch + " on the remote");
            return id;
        }
    }

    @Test
    void freshPhoneTakesTheRemoteAndItsBranch() throws Exception {
        SyncManager.Remote computer = computerRemote("computer", "master");
        GitRepo a = phone("a");
        SyncManager.Result result = sync(a, computer);
        assertOk(result);
        assertTrue(result.changed());
        assertEquals("master", a.repository().getBranch());
        assertEquals("c\n", read(a, "c.md"));
        // no merge of two histories: the remote's commit, then the setup files on top
        RevCommit last = lastCommit(a);
        assertEquals(1, last.getParentCount());
        assertEquals("Add 2 files\n\nAdd .gitattributes\nAdd .gitignore\n", last.getFullMessage());
        assertEquals("Add c.md", last.getParent(0).getShortMessage());
        assertEquals(head(a), remoteBranch(computer, "master"));
        assertEquals("origin", a.repository().getConfig().getString("branch", "master", "remote"));
    }

    @Test
    void phoneWithNotesMergesWithTheRemote() throws Exception {
        SyncManager.Remote computer = computerRemote("computer", "master");
        GitRepo a = phone("a");
        write(a, "a.md", "a\n");
        assertOk(sync(a, computer));
        assertEquals("master", a.repository().getBranch());
        assertEquals("c\n", read(a, "c.md"));
        assertEquals("a\n", read(a, "a.md"));
        assertEquals(2, lastCommit(a).getParentCount());
        assertEquals(head(a), remoteBranch(computer, "master"));
    }

    @Test
    void newUrlIsAnotherRemote() throws Exception {
        GitRepo a = phone("a");
        write(a, "a.md", "a\n");
        assertOk(sync(a));

        SyncManager.Remote computer = computerRemote("computer", "trunk");
        assertOk(sync(a, computer));
        assertEquals("trunk", a.repository().getBranch());
        assertEquals("c\n", read(a, "c.md"));
        assertEquals(head(a), remoteBranch(computer, "trunk"));
        // nothing left of the first remote
        assertEquals(Collections.singletonList("refs/remotes/origin/trunk"),
                a.repository().getRefDatabase().getRefsByPrefix("refs/remotes/").stream().map(Ref::getName).toList());
        assertEquals(Collections.singleton("trunk"), a.repository().getConfig().getSubsections("branch"));
    }

    @Test
    void defaultBranchWithoutSymref() {
        ObjectId one = ObjectId.fromString("1111111111111111111111111111111111111111");
        ObjectId two = ObjectId.fromString("2222222222222222222222222222222222222222");
        List<Ref> refs = new ArrayList<>();
        refs.add(new ObjectIdRef.PeeledNonTag(Ref.Storage.NETWORK, "HEAD", two));
        refs.add(new ObjectIdRef.PeeledNonTag(Ref.Storage.NETWORK, "refs/heads/main", one));
        refs.add(new ObjectIdRef.PeeledNonTag(Ref.Storage.NETWORK, "refs/heads/notes", two));
        assertEquals("notes", SyncManager.defaultBranch(refs));
        assertEquals(null, SyncManager.defaultBranch(new ArrayList<>()));
    }

    // --- conflicts

    /** a and b synced, both with a.md. */
    private GitRepo[] syncedPhones() throws Exception {
        GitRepo a = phone("a");
        GitRepo b = phone("b");
        write(a, "a.md", "a\n");
        write(b, "b.md", "b\n");
        assertOk(sync(a));
        assertOk(sync(b));
        assertOk(sync(a));
        return new GitRepo[] { a, b };
    }

    @Test
    void sameLinesEditedOnBothSidesAreJoined() throws Exception {
        GitRepo[] phones = syncedPhones();
        GitRepo a = phones[0];
        GitRepo b = phones[1];
        write(a, "a.md", "from a\n");
        write(b, "a.md", "from b\n");
        assertOk(sync(a));

        SyncManager.Result result = sync(b);
        assertOk(result);
        assertTrue(result.changed());
        assertEquals("from b\nfrom a\n", read(b, "a.md"));
        RevCommit merge = lastCommit(b);
        assertEquals(2, merge.getParentCount());
        assertEquals("Merge remote changes\n\nJoin a.md\n", merge.getFullMessage());
        assertEquals(RepositoryState.SAFE, b.repository().getRepositoryState());
        assertTrue(Git.wrap(b.repository()).status().call().isClean());
        assertEquals(head(b), remoteHead());

        // and a gets the joined note as is
        assertOk(sync(a));
        assertEquals("from b\nfrom a\n", read(a, "a.md"));
        assertEquals(head(a), head(b));
    }

    @Test
    void differentLinesMergeWithoutDecisions() throws Exception {
        GitRepo a = phone("a");
        GitRepo b = phone("b");
        write(a, "a.md", "1\n2\n3\n4\n");
        assertOk(sync(a));
        assertOk(sync(b));
        write(a, "a.md", "one\n2\n3\n4\n");
        write(b, "a.md", "1\n2\n3\nfour\n");
        assertOk(sync(a));
        assertOk(sync(b));
        assertEquals("one\n2\n3\nfour\n", read(b, "a.md"));
        assertEquals("Merge remote changes", lastCommit(b).getFullMessage());
    }

    @Test
    void editAgainstDeleteKeepsTheEdit() throws Exception {
        GitRepo[] phones = syncedPhones();
        GitRepo a = phones[0];
        GitRepo b = phones[1];
        Files.delete(dir(a).resolve("a.md"));
        write(b, "a.md", "kept\n");
        Files.delete(dir(b).resolve("b.md"));
        write(a, "b.md", "kept too\n");
        assertOk(sync(a));
        // b's edits committed and dates read before the sync (as the app does at
        // launch), then only the new commits: the merge and a's commit
        b.commit();
        b.dates();
        assertOk(sync(b));
        // the other side's delete doesn't make the kept notes lose their dates
        assertTrue(b.dates().containsKey("a.md"));
        assertTrue(b.dates().containsKey("b.md"));
        // the same as a walk of the whole history
        Files.delete(dir(b).resolve(".git").resolve(GitRepo.DATES_FILE));
        try (GitRepo reread = GitRepo.open(dir(b), TestGit.NAME, TestGit.EMAIL, clock)) {
            assertEquals(b.dates(), reread.dates());
        }
        assertEquals("kept\n", read(b, "a.md"));
        assertEquals("kept too\n", read(b, "b.md"));
        assertEquals("Merge remote changes\n\nKeep a.md, deleted on one side\nKeep b.md, deleted on one side\n",
                lastCommit(b).getFullMessage());
        assertTrue(Git.wrap(b.repository()).status().call().isClean());
    }

    @Test
    void textFilesOfAnyExtensionAreJoined() throws Exception {
        GitRepo[] phones = syncedPhones();
        GitRepo a = phones[0];
        GitRepo b = phones[1];
        write(a, "work/Ideas", "x\n");
        write(a, "data.txt", "x\n");
        assertOk(sync(a));
        assertOk(sync(b));
        write(a, "work/Ideas", "from a\n");
        write(b, "work/Ideas", "from b\n");
        write(a, "data.txt", "from a\n");
        write(b, "data.txt", "from b\n");
        assertOk(sync(a));
        assertOk(sync(b));
        assertEquals("from b\nfrom a\n", read(b, "work/Ideas"));
        assertEquals("from b\nfrom a\n", read(b, "data.txt"));
        assertEquals("Merge remote changes\n\nJoin data.txt\nJoin work/Ideas\n",
                lastCommit(b).getFullMessage());
    }

    @Test
    void binaryFileKeepsThisSidesVersion() throws Exception {
        GitRepo[] phones = syncedPhones();
        GitRepo a = phones[0];
        GitRepo b = phones[1];
        byte[] fromA = { (byte) 0x89, 'P', 'N', 'G', 0, 1, 'a' };
        byte[] fromB = { (byte) 0x89, 'P', 'N', 'G', 0, 1, 'b' };
        writeBytes(a, "photo.png", new byte[] { (byte) 0x89, 'P', 'N', 'G', 0, 0 });
        assertOk(sync(a));
        assertOk(sync(b));
        writeBytes(a, "photo.png", fromA);
        writeBytes(b, "photo.png", fromB);
        assertOk(sync(a));
        assertOk(sync(b));
        assertArrayEquals(fromB, Files.readAllBytes(dir(b).resolve("photo.png")));
        assertEquals("Merge remote changes\n\nKeep photo.png, this side's version\n",
                lastCommit(b).getFullMessage());
        // the other side gets b's version, the result of the merge
        assertOk(sync(a));
        assertArrayEquals(fromB, Files.readAllBytes(dir(a).resolve("photo.png")));
    }

    @Test
    void textMadeBinaryOnOneSideIsNotJoined() throws Exception {
        GitRepo[] phones = syncedPhones();
        GitRepo a = phones[0];
        GitRepo b = phones[1];
        write(a, "file", "x\n");
        assertOk(sync(a));
        assertOk(sync(b));
        byte[] binary = { 'y', 0, '\n' };
        writeBytes(a, "file", binary);
        write(b, "file", "from b\n");
        assertOk(sync(a));
        assertOk(sync(b));
        assertEquals("from b\n", read(b, "file"));
        assertEquals("Merge remote changes\n\nKeep file, this side's version\n",
                lastCommit(b).getFullMessage());
    }

    @Test
    void sameNameOnFirstConnectIsJoined() throws Exception {
        SyncManager.Remote computer = computerRemote("computer", "main");
        GitRepo a = phone("a");
        write(a, "c.md", "phone\n");
        assertOk(sync(a, computer));
        assertEquals("phone\nc\n", read(a, "c.md"));
        assertTrue(lastCommit(a).getFullMessage().contains("Join c.md\n"));
    }

    @Test
    void noteSavedDuringFetchIsKeptByTheMerge() throws Exception {
        GitRepo[] phones = syncedPhones();
        GitRepo a = phones[0];
        GitRepo b = phones[1];
        write(a, "a.md", "from a\n");
        write(b, "a.md", "from b\n");
        assertOk(sync(a));

        // a note saved on b while it fetches
        Executor network = task -> {
            try {
                write(b, "b.md", "saved meanwhile\n");
            } catch (IOException e) {
                throw new AssertionError(e);
            }
            task.run();
        };
        assertOk(new SyncManager(b, NOW, network).sync(remote).join());
        assertEquals("saved meanwhile\n", read(b, "b.md"));
        assertTrue(Git.wrap(b.repository()).status().call().isClean());
        assertEquals(head(b), remoteHead());
    }

    @Test
    void unionKeepsBothSidesInOrder() throws Exception {
        byte[] base = "a\nb\nc\n".getBytes(StandardCharsets.UTF_8);
        byte[] ours = "a\nB1\nc\nd\n".getBytes(StandardCharsets.UTF_8);
        byte[] theirs = "a\nB2\nc\n".getBytes(StandardCharsets.UTF_8);
        assertEquals("a\nB1\nB2\nc\nd\n",
                new String(UnionMerge.union(base, ours, theirs), StandardCharsets.UTF_8));
    }

    @Test
    void unfinishedMergeIsUndoneAtOpen() throws Exception {
        GitRepo[] phones = syncedPhones();
        GitRepo a = phones[0];
        GitRepo b = phones[1];
        write(a, "a.md", "from a\n");
        write(b, "a.md", "from b\n");
        assertOk(sync(a));
        b.commit();
        // a sync killed in the middle of its merge
        Git git = Git.wrap(b.repository());
        git.fetch().setRemote("origin").call();
        git.merge().include(b.repository().exactRef("refs/remotes/origin/main")).call();
        assertEquals(RepositoryState.MERGING, b.repository().getRepositoryState());
        b.close();

        try (GitRepo reopened = GitRepo.open(dir(b), TestGit.NAME, TestGit.EMAIL, clock)) {
            assertEquals(RepositoryState.SAFE, reopened.repository().getRepositoryState());
            assertEquals("from b\n", read(reopened, "a.md"));
            assertTrue(Git.wrap(reopened.repository()).status().call().isClean());
        }
    }

    // --- errors

    @Test
    void unknownHostIsOffline() throws Exception {
        GitRepo a = phone("a");
        SyncManager.Remote nowhere = new SyncManager.Remote("https://nowhere.invalid/notes.git", "u", "t");
        assertEquals(SyncManager.Outcome.OFFLINE, sync(a, nowhere).outcome());
    }

    @Test
    void credentialsInUrlAreRefused() throws Exception {
        GitRepo a = phone("a");
        SyncManager.Remote inUrl = new SyncManager.Remote("https://u:secret@example.com/notes.git", "u", "t");
        SyncManager.Result result = sync(a, inUrl);
        assertEquals(SyncManager.Outcome.ERROR, result.outcome());
        assertFalse(result.detail().contains("secret"));
    }

    @Test
    void tokenNeverInToString() {
        assertFalse(new SyncManager.Remote("https://example.com/n.git", "u", "secret").toString().contains("secret"));
    }

    /** Commits a new file on the phone each time: as many commits as asked. */
    private void commitMany(GitRepo repo, String prefix, int count) throws Exception {
        for (int i = 0; i < count; i++) {
            write(repo, prefix + i + ".md", i + "\n");
            assertNotNull(repo.commit());
        }
    }

    /**
     * Brings the phone's dates up to its last commit as the app does, and says
     * whether the commits were read on the slow thread.
     */
    private static boolean updateDates(GitRepo repo) throws IOException {
        ArrayDeque<Runnable> slow = new ArrayDeque<>();
        ArrayDeque<Runnable> main = new ArrayDeque<>();
        repo.updateDates(slow::add, main::add, () -> {
        });
        if (slow.isEmpty()) {
            return false;
        }
        slow.remove().run();
        main.remove().run();
        return true;
    }

    /**
     * The phone's dates from a walk of its whole history, without the saved ones.
     */
    private Map<String, GitDates.FileDates> walkedFromScratch(GitRepo repo) throws Exception {
        Files.delete(dir(repo).resolve(".git").resolve(GitRepo.DATES_FILE));
        try (GitRepo fresh = GitRepo.open(dir(repo), TestGit.NAME, TestGit.EMAIL, clock)) {
            return fresh.dates();
        }
    }

    @Test
    void datesAfterAFirstSyncThatTakesTheRemote() throws Exception {
        GitRepo a = phone("a");
        commitMany(a, "a", GitRepo.FEW_COMMITS + 10);
        assertOk(sync(a));
        GitRepo b = phone("b");
        // b's dates are up to its setup commit, replaced by the remote's history
        b.dates();
        assertOk(sync(b));

        assertTrue(updateDates(b));
        assertTrue(b.lastEdits().containsKey("a0.md"));
        assertEquals(b.dates(), walkedFromScratch(b));
    }

    @Test
    void datesAfterAFastForwardOverManyCommits() throws Exception {
        GitRepo[] phones = syncedPhones();
        GitRepo a = phones[0];
        GitRepo b = phones[1];
        b.dates();
        commitMany(a, "new", GitRepo.FEW_COMMITS + 10);
        assertOk(sync(a));
        assertOk(sync(b));

        assertTrue(updateDates(b));
        assertTrue(b.lastEdits().containsKey("new0.md"));
        assertEquals(b.dates(), walkedFromScratch(b));
    }

    @Test
    void datesAfterAMergeAreReadAtOnce() throws Exception {
        GitRepo[] phones = syncedPhones();
        GitRepo a = phones[0];
        GitRepo b = phones[1];
        commitMany(a, "new", GitRepo.FEW_COMMITS + 10);
        assertOk(sync(a));
        write(b, "b-only.md", "b\n");
        b.commit();
        b.dates();
        assertOk(sync(b));

        // the other side's commits count at the merge's time: one commit to read
        assertFalse(updateDates(b));
        assertTrue(b.lastEdits().containsKey("new0.md"));
        assertEquals(b.dates(), walkedFromScratch(b));
    }
}
