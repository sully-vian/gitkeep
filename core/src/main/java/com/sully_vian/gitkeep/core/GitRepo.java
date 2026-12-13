package com.sully_vian.gitkeep.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.TreeSet;
import java.util.concurrent.Executor;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.jgit.api.AddCommand;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.RmCommand;
import org.eclipse.jgit.api.Status;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.RenameDetector;
import org.eclipse.jgit.dircache.DirCacheIterator;
import org.eclipse.jgit.lib.ConfigConstants;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.RepositoryState;
import org.eclipse.jgit.lib.StoredConfig;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.treewalk.EmptyTreeIterator;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.eclipse.jgit.treewalk.filter.TreeFilter;
import org.jspecify.annotations.Nullable;

/**
 * The git repository of the notes folder: the folder is its work tree, with the
 * repository in ".git" inside it (hidden, so {@link NoteStore} never lists it).
 *
 * <p>
 * Blocking file I/O, and not thread-safe: use it from one thread at a time. A
 * {@link SyncManager} sync runs on another thread while nothing else uses it.
 * The exception runs at the same time, and only reads git's objects: a long
 * walk of the history for the dates
 * ({@link #updateDates(Executor, Executor, Runnable)}).
 *
 * <p>
 * Logs file names only, never what's in the notes.
 */
public final class GitRepo implements AutoCloseable {

    private static final Logger LOG = Logger.getLogger(GitRepo.class.getName());

    /** The branch of a new repository. */
    static final String BRANCH = "main";

    static final String ATTRIBUTES = ".gitattributes";
    static final String IGNORE = ".gitignore";

    /**
     * Text files stored with LF line endings, whatever the editor that wrote them
     * (a note edited on Windows comes back with CRLF). "text=auto" leaves binary
     * files alone.
     */
    static final String EOL_LINE = "* text=auto eol=lf";
    static final String EOL_COMMENT = "# Written by gitkeep: text files are stored with LF line endings";

    /**
     * When both sides of a merge changed the same lines of a text file, git on a
     * computer keeps the lines of both instead of stopping on a conflict, as the
     * app does when it merges. Git doesn't join binary files: it reports a
     * conflict and leaves them as they are.
     */
    static final String UNION_LINE = "* merge=union";
    static final String UNION_COMMENT = "# Written by gitkeep: a text file changed on both sides keeps the lines of both";

    static final String ATTRIBUTES_TEXT = EOL_COMMENT + "\n" + EOL_LINE + "\n"
            + UNION_COMMENT + "\n" + UNION_LINE + "\n";

    /**
     * The temp files of {@link NoteStore#write}, in any folder, left behind only
     * by a crash.
     */
    static final String IGNORE_LINE = ".*.tmp";
    static final String IGNORE_COMMENT = "# Written by gitkeep: temp files of notes being saved";

    static final String IGNORE_TEXT = IGNORE_COMMENT + "\n" + IGNORE_LINE + "\n";

    static final String SETUP_MESSAGE = "Set up the repository";

    /**
     * The saved dates of the files, inside ".git": never committed, and gone with
     * the repository.
     */
    static final String DATES_FILE = "gitkeep-dates";

    /**
     * Up to this many new commits, the dates are read where they're asked for;
     * more go to another thread. A commit takes a few milliseconds to read.
     */
    static final int FEW_COMMITS = 20;

    private final Path dir;
    private final Git git;
    private String authorName;
    private String authorEmail;
    private final Clock clock;

    /** The dates as last read: replaced at the end of a long walk. */
    private GitDates dates;

    /** Whether a long walk for the dates runs on another thread. */
    private boolean walking;

    private GitRepo(Path dir, Git git, String authorName, String authorEmail, Clock clock) {
        this.dir = dir;
        this.git = git;
        this.authorName = authorName;
        this.authorEmail = authorEmail;
        this.clock = clock;
        this.dates = GitDates.load(datesFile());
    }

    private Path datesFile() {
        return dir.resolve(Constants.DOT_GIT).resolve(DATES_FILE);
    }

    /**
     * Opens the repository of a notes folder, or creates it (with the folder)
     * when there is none: on branch {@value #BRANCH}, with a first commit holding
     * {@value #ATTRIBUTES} and {@value #IGNORE}.
     *
     * <p>
     * Every time, also for a repository made elsewhere: automatic garbage
     * collection is turned off (it needs Java classes Android doesn't have),
     * missing {@value #ATTRIBUTES} or {@value #IGNORE} files are written back,
     * and the app's lines added to one that lacks them (committed with the next
     * commit), a lock left by a commit that was killed
     * halfway is removed, and so is a merge left unfinished by a sync that was
     * killed halfway.
     *
     * @param authorName  author and committer of the app's commits
     * @param authorEmail their email
     * @param clock       the time of the commits, and its time zone
     */
    public static GitRepo open(Path dir, String authorName, String authorEmail, Clock clock)
            throws IOException, GitAPIException {
        Path gitDir = dir.resolve(Constants.DOT_GIT);
        boolean created = false;
        Git git;
        if (Files.isDirectory(gitDir)) {
            // the ".git" of this folder only, never one of a parent folder
            git = Git.open(dir.toFile());
        } else {
            Files.createDirectories(dir);
            git = Git.init()
                    .setDirectory(dir.toFile())
                    .setInitialBranch(BRANCH)
                    .call();
            created = true;
            LOG.info("repository created: " + dir);
        }

        GitRepo repo = new GitRepo(dir, git, authorName, authorEmail, clock);
        try {
            repo.removeStaleLock(gitDir);
            // before anything that may write the branch's log
            repo.writeAuthor();
            repo.undoUnfinishedMerge();
            repo.turnOffGc();
            List<String> written = repo.writeMissingSetupFiles();
            if (created) {
                repo.commitFiles(SETUP_MESSAGE, written, new ArrayList<>());
            }
        } catch (IOException | GitAPIException | RuntimeException e) {
            repo.close();
            throw e;
        }
        return repo;
    }

    /**
     * The app is the only writer, from a single thread: a lock found when opening
     * was left by a commit killed halfway, and would make every later commit
     * fail.
     */
    private void removeStaleLock(Path gitDir) throws IOException {
        if (Files.deleteIfExists(gitDir.resolve("index.lock"))) {
            LOG.warning("removed a stale index.lock");
        }
    }

    /**
     * A merge is only ever left unfinished by a sync killed halfway (the app
     * finishes a merge with conflicts at once): back to the last commit, which
     * holds everything the phone had before the merge. The next sync merges
     * again.
     */
    private void undoUnfinishedMerge() throws GitAPIException {
        RepositoryState state = git.getRepository().getRepositoryState();
        if (state == RepositoryState.MERGING || state == RepositoryState.MERGING_RESOLVED) {
            SyncManager.undoMerge(git.getRepository());
            LOG.warning("undid a merge left unfinished");
        }
    }

    /**
     * The app's author also goes to the repository's config, where JGit looks
     * for the name in the branch's log (reflog) of each commit, merge or reset.
     * Without it, JGit makes up an email from the phone's host name: a network
     * lookup, which Android refuses on the main thread, and the commit fails.
     */
    private void writeAuthor() throws IOException {
        StoredConfig config = git.getRepository().getConfig();
        if (authorName.equals(config.getString(ConfigConstants.CONFIG_USER_SECTION, null,
                ConfigConstants.CONFIG_KEY_NAME))
                && authorEmail.equals(config.getString(ConfigConstants.CONFIG_USER_SECTION, null,
                        ConfigConstants.CONFIG_KEY_EMAIL))) {
            return;
        }
        config.setString(ConfigConstants.CONFIG_USER_SECTION, null, ConfigConstants.CONFIG_KEY_NAME, authorName);
        config.setString(ConfigConstants.CONFIG_USER_SECTION, null, ConfigConstants.CONFIG_KEY_EMAIL, authorEmail);
        config.save();
    }

    private void turnOffGc() throws IOException {
        StoredConfig config = git.getRepository().getConfig();
        if (config.getInt(ConfigConstants.CONFIG_GC_SECTION, ConfigConstants.CONFIG_KEY_AUTO, -1) != 0) {
            config.setInt(ConfigConstants.CONFIG_GC_SECTION, null, ConfigConstants.CONFIG_KEY_AUTO, 0);
            config.save();
        }
    }

    /**
     * Writes {@value #ATTRIBUTES} and {@value #IGNORE} when they're missing, e.g.
     * after taking a remote's files that don't have them, and adds the app's
     * lines to one without them, e.g. one written before the union line existed,
     * or a {@value #IGNORE} that ignored temp files at the root only. The rest of
     * an existing file is left as it is. Not
     * committed.
     *
     * @return the names of the files written or changed
     */
    List<String> writeMissingSetupFiles() throws IOException {
        List<String> written = new ArrayList<>();
        writeIfMissing(ATTRIBUTES, ATTRIBUTES_TEXT, written);
        addMissingLines(ATTRIBUTES, written, EOL_COMMENT, EOL_LINE, UNION_COMMENT, UNION_LINE);
        writeIfMissing(IGNORE, IGNORE_TEXT, written);
        addMissingLines(IGNORE, written, IGNORE_COMMENT, IGNORE_LINE);
        return written;
    }

    private void writeIfMissing(String name, String text, List<String> written) throws IOException {
        Path file = dir.resolve(name);
        if (Files.exists(file)) {
            return;
        }
        Files.write(file, text.getBytes(StandardCharsets.UTF_8));
        written.add(name);
        LOG.info("wrote " + name);
    }

    /**
     * Appends each line missing from the file, after its comment.
     *
     * @param commentsAndLines pairs: a comment, then the line it explains
     */
    private void addMissingLines(String name, List<String> written, String... commentsAndLines)
            throws IOException {
        Path file = dir.resolve(name);
        String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        Set<String> present = new HashSet<>();
        for (String line : text.split("\r?\n", -1)) {
            present.add(line.trim());
        }
        StringBuilder added = new StringBuilder();
        for (int i = 0; i + 1 < commentsAndLines.length; i += 2) {
            if (!present.contains(commentsAndLines[i + 1])) {
                added.append(commentsAndLines[i]).append('\n').append(commentsAndLines[i + 1]).append('\n');
            }
        }
        if (added.length() == 0) {
            return;
        }
        if (!text.isEmpty() && !text.endsWith("\n")) {
            added.insert(0, '\n');
        }
        Files.write(file, (text + added).getBytes(StandardCharsets.UTF_8));
        if (!written.contains(name)) {
            written.add(name);
        }
        LOG.info("added lines to " + name);
    }

    /** A file moved, with or without changes to its content. */
    record Rename(String from, String to) {
    }

    /**
     * How similar a delete and an add must be to be a rename, in percent of
     * their content: git's own default, so that "git log --follow" on a
     * computer sees the same renames.
     */
    static final int RENAME_SCORE = 50;

    /**
     * Commits every file of the work tree, in any folder, that was added,
     * edited, moved or deleted since the last commit. Ignored files (temp files)
     * are never seen.
     *
     * <p>
     * The message names the files by their path, never their content: "Edit
     * work/Standup.md" for one file, or a summary line followed by one line per
     * file. A file deleted and another added with similar content are a rename:
     * "Rename todo.txt to work/todo.txt".
     *
     * @return the new commit, or null when nothing changed
     */
    public @Nullable RevCommit commit() throws IOException, GitAPIException {
        Set<String> changed = new TreeSet<>();
        Status status = git.status().call();
        changed.addAll(status.getUntracked());
        changed.addAll(status.getAdded());
        changed.addAll(status.getModified());
        changed.addAll(status.getChanged());
        changed.addAll(status.getMissing());
        changed.addAll(status.getRemoved());
        if (changed.isEmpty()) {
            return null;
        }

        // the index may hold the staged half of an interrupted commit: the folder
        // is what counts
        List<String> toAdd = new ArrayList<>();
        List<String> toRemove = new ArrayList<>();
        for (String path : changed) {
            (Files.exists(dir.resolve(path), LinkOption.NOFOLLOW_LINKS) ? toAdd : toRemove).add(path);
        }
        stage(toAdd, toRemove);

        List<String> added = new ArrayList<>();
        List<String> edited = new ArrayList<>();
        List<Rename> renamed = new ArrayList<>();
        List<String> deleted = new ArrayList<>();
        for (DiffEntry entry : stagedChanges()) {
            switch (entry.getChangeType()) {
                case ADD:
                case COPY:
                    added.add(entry.getNewPath());
                    break;
                case MODIFY:
                    edited.add(entry.getNewPath());
                    break;
                case RENAME:
                    renamed.add(new Rename(entry.getOldPath(), entry.getNewPath()));
                    break;
                case DELETE:
                    deleted.add(entry.getOldPath());
                    break;
            }
        }
        if (added.isEmpty() && edited.isEmpty() && renamed.isEmpty() && deleted.isEmpty()) {
            // e.g. staged, then deleted before any commit
            return null;
        }
        return commitStaged(message(added, edited, renamed, deleted), changed.size());
    }

    /**
     * What the index changes from the last commit, renames detected, sorted by
     * path.
     */
    private List<DiffEntry> stagedChanges() throws IOException {
        Repository repository = git.getRepository();
        ObjectId head = repository.resolve(Constants.HEAD + "^{tree}");
        try (TreeWalk walk = new TreeWalk(repository)) {
            if (head == null) {
                walk.addTree(new EmptyTreeIterator());
            } else {
                walk.addTree(head);
            }
            walk.addTree(new DirCacheIterator(repository.readDirCache()));
            walk.setRecursive(true);
            walk.setFilter(TreeFilter.ANY_DIFF);
            RenameDetector renames = new RenameDetector(repository);
            renames.setRenameScore(RENAME_SCORE);
            renames.addAll(DiffEntry.scan(walk));
            List<DiffEntry> entries = new ArrayList<>(renames.compute());
            entries.sort(Comparator.comparing(entry -> entry.getChangeType() == DiffEntry.ChangeType.DELETE
                    ? entry.getOldPath()
                    : entry.getNewPath()));
            return entries;
        }
    }

    /**
     * "Edit work/Standup.md" for one file. For several, a summary line, then one
     * line per file, added first, then edited, renamed, deleted:
     *
     * <pre>
     * Edit 2 notes, rename 1
     *
     * Edit Groceries.md
     * Edit work/meetings/Standup.md
     * Rename todo.txt to work/todo.txt
     * </pre>
     *
     * "notes" when every file is a note (not hidden, nor in a hidden folder),
     * "files" otherwise.
     */
    static String message(List<String> added, List<String> edited, List<Rename> renamed,
            List<String> deleted) {
        List<String> lines = new ArrayList<>();
        List<String> paths = new ArrayList<>();
        for (String path : added) {
            lines.add("Add " + path);
            paths.add(path);
        }
        for (String path : edited) {
            lines.add("Edit " + path);
            paths.add(path);
        }
        for (Rename rename : renamed) {
            lines.add("Rename " + rename.from() + " to " + rename.to());
            paths.add(rename.from());
            paths.add(rename.to());
        }
        for (String path : deleted) {
            lines.add("Delete " + path);
            paths.add(path);
        }
        if (lines.size() == 1) {
            return lines.get(0);
        }

        boolean allNotes = true;
        for (String path : paths) {
            allNotes &= NoteStore.isNotePath(path);
        }
        List<String> parts = new ArrayList<>();
        int firstCount = addPart(parts, "add", added.size(), 0);
        firstCount = addPart(parts, "edit", edited.size(), firstCount);
        firstCount = addPart(parts, "rename", renamed.size(), firstCount);
        firstCount = addPart(parts, "delete", deleted.size(), firstCount);
        // the noun after the first count only: "Add 2 notes, edit 1"
        String noun = (allNotes ? " note" : " file") + (firstCount == 1 ? "" : "s");
        parts.set(0, parts.get(0) + noun);
        String summary = String.join(", ", parts);
        summary = Character.toUpperCase(summary.charAt(0)) + summary.substring(1);

        StringBuilder message = new StringBuilder(summary).append("\n");
        for (String line : lines) {
            message.append('\n').append(line);
        }
        return message.append('\n').toString();
    }

    /**
     * @return the count of the first part: firstCount, or count for the first one
     */
    private static int addPart(List<String> parts, String verb, int count, int firstCount) {
        if (count == 0) {
            return firstCount;
        }
        parts.add(verb + " " + count);
        return parts.size() == 1 ? count : firstCount;
    }

    /**
     * Stages the given files and commits them, as the app's author.
     *
     * @param added   files to add or update in the index
     * @param removed files to remove from the index
     */
    private RevCommit commitFiles(String message, List<String> added, List<String> removed)
            throws GitAPIException {
        stage(added, removed);
        return commitStaged(message, added.size() + removed.size());
    }

    /** Commits the index as it is, as the app's author. */
    private RevCommit commitStaged(String message, int files) throws GitAPIException {
        PersonIdent ident = ident();
        RevCommit commit = git.commit()
                .setMessage(message)
                .setAuthor(ident)
                .setCommitter(ident)
                // a signing setting from a git config must never make commits fail
                .setSign(Boolean.FALSE)
                .call();
        LOG.info("committed " + commit.abbreviate(7).name() + ", files: " + files);
        return commit;
    }

    private void stage(List<String> added, List<String> removed) throws GitAPIException {
        if (!added.isEmpty()) {
            AddCommand add = git.add();
            for (String path : added) {
                add.addFilepattern(path);
            }
            add.call();
        }
        if (!removed.isEmpty()) {
            RmCommand rm = git.rm().setCached(true);
            for (String path : removed) {
                rm.addFilepattern(path);
            }
            rm.call();
        }
    }

    /**
     * When each file was last edited, by path (e.g. "work/Standup.md"), in every
     * folder, as last read from the history: it may be behind the last commits
     * until {@link #updateDates(Executor, Executor, Runnable)} catches up. Files
     * never committed aren't in it. Reads nothing.
     */
    public Map<String, Instant> lastEdits() {
        Map<String, Instant> edits = new HashMap<>();
        for (Map.Entry<String, GitDates.FileDates> entry : dates.all().entrySet()) {
            edits.put(entry.getKey(), entry.getValue().lastEdit());
        }
        return edits;
    }

    /**
     * Brings the dates up to the last commit, and saves them. With few new
     * commits (the app's own, a merge), at once; with many (a first sync, a
     * fast-forward over a long history, no saved dates), on {@code slow}, then
     * {@code walked} runs on {@code main}: call this again there, to catch up
     * with the commits made meanwhile. While that walk runs, this does nothing.
     *
     * @param main the thread that uses this repository
     */
    public void updateDates(Executor slow, Executor main, Runnable walked) throws IOException {
        if (walking) {
            return;
        }
        Repository repository = git.getRepository();
        ObjectId head = repository.resolve(Constants.HEAD);
        if (head == null || head.equals(dates.upTo())) {
            return;
        }
        if (dates.isWithin(repository, head, FEW_COMMITS)) {
            dates.update(repository, head);
            saveDates(dates);
            return;
        }
        walking = true;
        GitDates walk = dates.copy();
        slow.execute(() -> {
            boolean read;
            try {
                walk.update(repository, head);
                read = true;
            } catch (IOException | RuntimeException e) {
                LOG.log(Level.SEVERE, "dates not read", e);
                read = false;
            }
            boolean done = read;
            main.execute(() -> {
                walking = false;
                if (done) {
                    dates = walk;
                    saveDates(walk);
                    walked.run();
                }
            });
        });
    }

    /**
     * Reads the dates up to the last commit, however many commits that takes, and
     * saves them. A sync does it at its end.
     */
    public void readDates() throws IOException {
        dates.update(git.getRepository());
        saveDates(dates);
    }

    /** Every date known for the files, read up to the last commit here. */
    Map<String, GitDates.FileDates> dates() throws IOException {
        readDates();
        return dates.all();
    }

    /** A failure is only logged: the dates are read again from the history. */
    private void saveDates(GitDates toSave) {
        try {
            toSave.save(datesFile());
        } catch (IOException e) {
            LOG.log(Level.WARNING, "dates not saved", e);
        }
    }

    /**
     * Sets the author and committer of the next commits, e.g. after a change in
     * the settings.
     */
    public void setAuthor(String name, String email) throws IOException {
        authorName = name;
        authorEmail = email;
        writeAuthor();
    }

    /** The app's author, now. */
    PersonIdent ident() {
        return new PersonIdent(authorName, authorEmail,
                Date.from(clock.instant()), TimeZone.getTimeZone(clock.getZone()));
    }

    /** The JGit repository, for the tests and for reading the history. */
    Repository repository() {
        return git.getRepository();
    }

    @Override
    public void close() {
        git.close();
    }
}
