package com.sully_vian.gitkeep.core;

import java.io.IOException;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.RenameDetector;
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
 * last {@link #update}.
 *
 * <p>
 * Not thread-safe: use it from one thread only.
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

    private final Map<String, FileDates> dates = new HashMap<>();

    /** The commit the dates are up to, null before the first update. */
    private @Nullable ObjectId upTo;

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
        if (head == null || head.equals(upTo)) {
            return;
        }
        int commits = 0;
        long start = System.nanoTime();
        try (RevWalk walk = new RevWalk(repository)) {
            walk.setFirstParent(true);
            walk.markStart(walk.parseCommit(head));
            if (upTo != null) {
                walk.markUninteresting(walk.parseCommit(upTo));
            }
            walk.sort(RevSort.TOPO);
            walk.sort(RevSort.REVERSE, true);
            for (RevCommit commit : walk) {
                read(repository, walk, commit);
                commits++;
            }
        }
        upTo = head;
        LOG.info("dates read, new commits: " + commits + ", in " + (System.nanoTime() - start) / 1_000_000 + " ms");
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
