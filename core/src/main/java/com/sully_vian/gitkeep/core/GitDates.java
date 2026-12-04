package com.sully_vian.gitkeep.core;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.RenameDetector;
import org.eclipse.jgit.errors.IncorrectObjectTypeException;
import org.eclipse.jgit.errors.MissingObjectException;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevSort;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.EmptyTreeIterator;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.eclipse.jgit.treewalk.filter.TreeFilter;
import org.jspecify.annotations.Nullable;

/**
 * The dates of the files of a repository, in every folder, read from its
 * history, since the files themselves hold none: when each file was added, and
 * when it was last edited. A file keeps its added date when it's renamed or
 * moved.
 *
 * <p>
 * Cached: the history is walked once, then only the commits made since the
 * last {@link #update}. The cache can be saved to a file and loaded back, so
 * that a new start of the app doesn't walk the history again.
 *
 * <p>
 * Not thread-safe: use it from one thread only. To update it on another
 * thread, update a {@link #copy} there.
 */
final class GitDates {

    private static final Logger LOG = Logger.getLogger(GitDates.class.getName());

    /**
     * The dates of one file, as it is in the last commit.
     *
     * @param added    when the file appeared: the author time of the commit that
     *                 added it, following renames
     *                 ({@code git log --follow --diff-filter=A --format=%aI}). A
     *                 file deleted then added again counts from the new add.
     * @param lastEdit when the file was last changed, renames included: the
     *                 commit time of the last commit touching it
     *                 ({@code git log -1 --format=%cI})
     */
    record FileDates(Instant added, Instant lastEdit) {
    }

    /** The version of the saved file's format. */
    private static final int FORMAT = 1;

    private final Map<String, FileDates> dates = new HashMap<>();

    /** The commit the dates are up to, null before the first update. */
    private @Nullable ObjectId upTo;

    /** The same dates, up to the same commit, to update on another thread. */
    GitDates copy() {
        GitDates copy = new GitDates();
        copy.dates.putAll(dates);
        copy.upTo = upTo;
        return copy;
    }

    /** The commit the dates are up to, or null when they were never read. */
    @Nullable
    ObjectId upTo() {
        return upTo;
    }

    /**
     * Whether {@link #update} up to the given commit reads at most {@code limit}
     * commits. Only the commits are counted, not what they change: cheap.
     */
    boolean isWithin(Repository repository, ObjectId target, int limit) throws IOException {
        forgetIfNotBefore(repository, target);
        int commits = 0;
        try (RevWalk walk = walkTo(repository, target)) {
            while (walk.next() != null) {
                if (++commits > limit) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Reads the commits made since the last update, oldest first, so that later
     * changes win. Only the first-parent line is walked, each commit compared
     * with its first parent: a merge's changes count at the merge's own time.
     * The other side's commits are never read on their own: once the dates are
     * past the commit before a merge, one of them deleting a note that the merge
     * kept would make it lose its dates.
     */
    void update(Repository repository) throws IOException {
        ObjectId head = repository.resolve(Constants.HEAD);
        if (head != null) {
            update(repository, head);
        }
    }

    /**
     * The same, up to the given commit rather than HEAD. On another thread than
     * the one that commits, the target is read once, before: the walk then never
     * sees a commit made meanwhile.
     */
    void update(Repository repository, ObjectId target) throws IOException {
        if (target.equals(upTo)) {
            return;
        }
        forgetIfNotBefore(repository, target);
        int commits = 0;
        long start = System.nanoTime();
        try (RevWalk walk = walkTo(repository, target)) {
            walk.sort(RevSort.TOPO);
            walk.sort(RevSort.REVERSE, true);
            for (RevCommit commit : walk) {
                read(repository, walk, commit);
                commits++;
            }
        }
        upTo = target.copy();
        LOG.info("dates read, new commits: " + commits + ", in " + (System.nanoTime() - start) / 1_000_000 + " ms");
    }

    /** The first-parent line from the target, back to {@link #upTo}. */
    private RevWalk walkTo(Repository repository, ObjectId target) throws IOException {
        RevWalk walk = new RevWalk(repository);
        try {
            walk.setFirstParent(true);
            walk.markStart(walk.parseCommit(target));
            if (upTo != null) {
                walk.markUninteresting(walk.parseCommit(upTo));
            }
            return walk;
        } catch (IOException | RuntimeException e) {
            walk.close();
            throw e;
        }
    }

    /**
     * Starts again from nothing when the dates are up to a commit that isn't in
     * the target's history: the history was replaced (e.g. a first sync that took
     * the remote's), or the saved dates belong to another repository.
     */
    private void forgetIfNotBefore(Repository repository, ObjectId target) throws IOException {
        if (upTo == null) {
            return;
        }
        boolean before;
        try (RevWalk walk = new RevWalk(repository)) {
            before = walk.isMergedInto(walk.parseCommit(upTo), walk.parseCommit(target));
        } catch (MissingObjectException | IncorrectObjectTypeException e) {
            before = false;
        }
        if (!before) {
            LOG.info("dates read again: their commit isn't in the history");
            dates.clear();
            upTo = null;
        }
    }

    /**
     * Saves the dates and their commit, through a temp file renamed over the old
     * one: a crash never leaves half a file. Nothing is saved before the first
     * update.
     */
    void save(Path file) throws IOException {
        ObjectId commit = upTo;
        if (commit == null) {
            return;
        }
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temp)))) {
            out.writeInt(FORMAT);
            out.writeUTF(commit.name());
            out.writeInt(dates.size());
            for (Map.Entry<String, FileDates> entry : dates.entrySet()) {
                out.writeUTF(entry.getKey());
                out.writeLong(entry.getValue().added().toEpochMilli());
                out.writeLong(entry.getValue().lastEdit().toEpochMilli());
            }
        }
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /**
     * The dates saved by {@link #save}, or none when there's no file or it can't
     * be read: the history is then walked again.
     */
    static GitDates load(Path file) {
        GitDates loaded = new GitDates();
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            if (in.readInt() != FORMAT) {
                LOG.info("saved dates ignored: another format");
                return loaded;
            }
            ObjectId commit = ObjectId.fromString(in.readUTF());
            int count = in.readInt();
            for (int i = 0; i < count; i++) {
                String path = in.readUTF();
                Instant added = Instant.ofEpochMilli(in.readLong());
                Instant lastEdit = Instant.ofEpochMilli(in.readLong());
                loaded.dates.put(path, new FileDates(added, lastEdit));
            }
            loaded.upTo = commit;
            return loaded;
        } catch (NoSuchFileException e) {
            return loaded;
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.WARNING, "saved dates not read", e);
            return new GitDates();
        }
    }

    /** The dates of the files in the last commit, by path: a copy. */
    Map<String, FileDates> all() {
        return new HashMap<>(dates);
    }

    private void read(Repository repository, RevWalk revWalk, RevCommit commit) throws IOException {
        Instant authored = commit.getAuthorIdent().getWhen().toInstant();
        Instant committed = commit.getCommitterIdent().getWhen().toInstant();
        List<DiffEntry> changes;
        try (TreeWalk walk = new TreeWalk(repository)) {
            if (commit.getParentCount() == 0) {
                walk.addTree(new EmptyTreeIterator());
            } else {
                walk.addTree(revWalk.parseCommit(commit.getParent(0)).getTree());
            }
            walk.addTree(commit.getTree());
            walk.setRecursive(true);
            walk.setFilter(TreeFilter.ANY_DIFF);
            RenameDetector renames = new RenameDetector(repository);
            renames.setRenameScore(GitRepo.RENAME_SCORE);
            renames.addAll(DiffEntry.scan(walk));
            changes = renames.compute();
        }
        // each path is in one change only (a rename's new path wasn't in the
        // parent), so the order doesn't matter
        for (DiffEntry change : changes) {
            String path = change.getNewPath();
            switch (change.getChangeType()) {
                case ADD:
                case COPY:
                    dates.put(path, new FileDates(authored, committed));
                    break;
                case MODIFY: {
                    FileDates old = dates.get(path);
                    dates.put(path, new FileDates(old == null ? authored : old.added(), committed));
                    break;
                }
                case RENAME: {
                    FileDates old = dates.remove(change.getOldPath());
                    dates.put(path, new FileDates(old == null ? authored : old.added(), committed));
                    break;
                }
                case DELETE:
                    dates.remove(change.getOldPath());
                    break;
            }
        }
    }
}
