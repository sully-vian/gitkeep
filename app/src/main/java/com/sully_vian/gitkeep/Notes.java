package com.sully_vian.gitkeep;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Clock;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.jgit.api.errors.GitAPIException;
import org.jspecify.annotations.Nullable;

import com.sully_vian.gitkeep.core.GitRepo;
import com.sully_vian.gitkeep.core.NoteStore;
import com.sully_vian.gitkeep.core.SyncManager;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import androidx.annotation.StringRes;

/**
 * Where the notes live, and their git repository. Files and git are used on
 * the main thread, where the user waits for them: with this app's work, never
 * long. Only two long tasks run on {@link #NETWORK}, while the list waits for
 * them and nothing else uses the repository: a sync, and reading the dates of
 * a long history.
 */
final class Notes {

    private static final Logger LOG = Logger.getLogger(Notes.class.getName());

    private static final String AUTHOR_NAME = "gitkeep";
    private static final String AUTHOR_EMAIL = "gitkeep@localhost";

    /** The long tasks: the only work off the main thread. */
    static final ExecutorService NETWORK = Executors.newSingleThreadExecutor();

    /** Opened on first use, then kept for the whole process. */
    private static @Nullable GitRepo git;

    /** Made with {@link #git} on first use. */
    private static @Nullable SyncManager syncManager;

    /**
     * A long task the list waits for, in a message that can't be closed.
     *
     * @param message what the message says, e.g. "Syncing…"
     * @param done    completes when the task ends
     */
    record Task(@StringRes int message, CompletableFuture<?> done) {
    }

    /** The long task started last; done when none is running. */
    private static @Nullable Task current;

    private Notes() {
    }

    /** The app's private notes folder: files/notes. */
    static Path dir(Context context) {
        return context.getFilesDir().toPath().resolve("notes");
    }

    static NoteStore store(Context context) {
        return new NoteStore(dir(context));
    }

    /** The repository of the notes folder, opened or created on first use. */
    static GitRepo git(Context context) throws IOException, GitAPIException {
        GitRepo repo = git;
        if (repo == null) {
            repo = GitRepo.open(dir(context), AUTHOR_NAME, AUTHOR_EMAIL, Clock.systemDefaultZone());
            git = repo;
        }
        return repo;
    }

    /**
     * Starts a sync with the remote of the settings, on {@link #NETWORK}, or
     * returns the long task running, if any: one at a time. Its result is saved
     * in {@link SyncStatus} before the task ends. The task never fails. Call it
     * on the main thread.
     */
    static Task sync(Context context, SyncManager.Remote remote) {
        // e.g. a second tap on Sync, queued before the message showed
        Task running = running();
        if (running != null) {
            return running;
        }
        Context app = context.getApplicationContext();
        CompletableFuture<SyncManager.Result> started;
        if (!isOnline(app)) {
            LOG.info("sync skipped: offline");
            started = CompletableFuture.completedFuture(SyncManager.Result.of(
                    SyncManager.Outcome.OFFLINE, ""));
        } else {
            try {
                SyncManager manager = syncManager(app);
                started = CompletableFuture.supplyAsync(() -> manager.sync(remote), NETWORK);
            } catch (IOException | GitAPIException | RuntimeException e) {
                LOG.log(Level.SEVERE, "sync not started", e);
                started = CompletableFuture.completedFuture(SyncManager.Result.of(
                        SyncManager.Outcome.ERROR, "repository not opened"));
            }
        }
        Task task = new Task(R.string.sync_running, started.thenApply(result -> {
            SyncStatus.save(app, result);
            return result;
        }));
        current = task;
        return task;
    }

    /**
     * Starts reading the dates of the whole history, on {@link #NETWORK}, when
     * {@link GitRepo#updateDates} has too many commits to read. The task fails
     * when they can't be read. Call it on the main thread, when no task runs.
     */
    static Task readDates(GitRepo repo) {
        Task task = new Task(R.string.dates_reading, CompletableFuture.runAsync(() -> {
            try {
                repo.readDates();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }, NETWORK));
        current = task;
        return task;
    }

    /** The long task running now, or null. Call it on the main thread. */
    static @Nullable Task running() {
        Task task = current;
        return task == null || task.done().isDone() ? null : task;
    }

    private static SyncManager syncManager(Context context) throws IOException, GitAPIException {
        SyncManager manager = syncManager;
        if (manager == null) {
            manager = new SyncManager(git(context));
            syncManager = manager;
        }
        return manager;
    }

    /** Whether the phone has a network that reaches the internet. */
    private static boolean isOnline(Context context) {
        ConnectivityManager connectivity = context.getSystemService(ConnectivityManager.class);
        if (connectivity == null) {
            return true;
        }
        Network network = connectivity.getActiveNetwork();
        NetworkCapabilities capabilities = network == null ? null : connectivity.getNetworkCapabilities(network);
        return capabilities != null && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
    }

    /**
     * Commits whatever changed in the notes folder. A failure is only logged:
     * the notes are saved anyway, and the next commit takes the changes.
     */
    static void commit(Context context) {
        try {
            git(context).commit();
        } catch (IOException | GitAPIException | RuntimeException e) {
            LOG.log(Level.SEVERE, "changes not committed", e);
        }
    }
}
