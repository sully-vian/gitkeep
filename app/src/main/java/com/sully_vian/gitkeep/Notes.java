package com.sully_vian.gitkeep;

import java.io.IOException;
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

/**
 * Where the notes live, and their git repository. Files and git are used on
 * the main thread, where the user waits for them: with this app's work, never
 * long. Only a sync, while the list waits for it, and long walks of the
 * history for the dates, run on {@link #NETWORK}.
 */
final class Notes {

    private static final Logger LOG = Logger.getLogger(Notes.class.getName());

    /**
     * A sync, while the list waits for it, and long walks of the history for the
     * dates: the only work off the main thread.
     */
    static final ExecutorService NETWORK = Executors.newSingleThreadExecutor();

    /** Opened on first use, then kept for the whole process. */
    private static @Nullable GitRepo git;

    /** Made with {@link #git} on first use. */
    private static @Nullable SyncManager syncManager;

    /** The sync running now, if any. */
    private static @Nullable CompletableFuture<SyncManager.Result> currentSync;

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
            repo = GitRepo.open(dir(context), Settings.authorName(context), Settings.authorEmail(context),
                    Clock.systemDefaultZone());
            git = repo;
        }
        return repo;
    }

    /**
     * Starts a sync with the remote of the settings, on {@link #NETWORK}, or
     * returns the one running. Nothing else may use the repository until it ends:
     * the list waits for it. Its result is saved in {@link SyncStatus} before the
     * future completes. The future never fails. Call it on the main thread.
     */
    static CompletableFuture<SyncManager.Result> sync(Context context, SyncManager.Remote remote) {
        CompletableFuture<SyncManager.Result> running = currentSync;
        if (running != null && !running.isDone()) {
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
        CompletableFuture<SyncManager.Result> saved = started.thenApply(result -> {
            SyncStatus.save(app, result);
            return result;
        });
        currentSync = saved;
        return saved;
    }

    /** The sync running now, or null. Call it on the main thread. */
    static @Nullable CompletableFuture<SyncManager.Result> runningSync() {
        CompletableFuture<SyncManager.Result> running = currentSync;
        return running == null || running.isDone() ? null : running;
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
