package com.sully_vian.gitkeep;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.jgit.api.errors.GitAPIException;
import org.jspecify.annotations.Nullable;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.BaseTransientBottomBar;
import com.google.android.material.snackbar.Snackbar;
import com.sully_vian.gitkeep.core.GitRepo;
import com.sully_vian.gitkeep.core.Note;
import com.sully_vian.gitkeep.core.SyncManager;

import android.content.Intent;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.widget.Toast;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.RecyclerView;

/**
 * The note list: notes never committed on top, then the last edited first.
 * Tapping a note opens it, "New" starts one, swiping a note deletes it, and
 * the magnifier opens the search.
 *
 * <p>
 * A swiped note leaves the list at once, but its file is only deleted when the
 * "Undo" message goes away, or when the list leaves the screen. Undo then has
 * nothing to restore, and if the app is killed meanwhile, the note survives.
 */
public class MainActivity extends AppCompatActivity {

    private static final Logger LOG = Logger.getLogger(MainActivity.class.getName());

    /** How long "Undo" is offered after a delete. */
    private static final int UNDO_MS = 5000;

    private final NoteAdapter adapter = new NoteAdapter(this::openNote, this::deleteWithUndo);

    /** The paths of the notes as last listed, sorted. */
    private List<String> notes = new ArrayList<>();

    /** When each note was last committed, by path, as last read. */
    private Map<String, Instant> lastEdits = new HashMap<>();

    /**
     * Shown while a long task runs (a sync, reading the dates), and can't be
     * closed: nothing else may use the repository meanwhile. Null when there's
     * none.
     */
    private @Nullable AlertDialog waiting;

    /**
     * Swiped away, but still on disk: "Undo" is showing. Null when there's none.
     */
    private @Nullable String pendingDelete;

    /** The message offering to undo {@link #pendingDelete}; null with it. */
    private @Nullable Snackbar undoMessage;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        RecyclerView list = findViewById(R.id.notes);
        list.setAdapter(adapter);
        new ItemTouchHelper(new SwipeToDelete(this, position -> deleteWithUndo(adapter.pathAt(position))))
                .attachToRecyclerView(list);
        // a note added at the top (a new note), or moved there (just edited),
        // would otherwise stay above the visible rows: RecyclerView keeps showing
        // the rows that were there
        adapter.registerAdapterDataObserver(new RecyclerView.AdapterDataObserver() {
            @Override
            public void onItemRangeInserted(int positionStart, int itemCount) {
                if (positionStart == 0) {
                    list.scrollToPosition(0);
                }
            }

            @Override
            public void onItemRangeMoved(int fromPosition, int toPosition, int itemCount) {
                if (toPosition == 0) {
                    list.scrollToPosition(0);
                }
            }
        });
        // no note path: the editor starts a new note
        findViewById(R.id.new_note).setOnClickListener(
                v -> startActivity(new Intent(this, NoteActivity.class)));

        if (Notes.running() != null) {
            // rebuilt during a long task: onResume waits for it
            return;
        }
        try {
            int copied = FixtureNotes.copyIfNoNotes(getAssets(), Notes.store(this), Notes.dir(this));
            if (copied > 0) {
                LOG.info("fixtures copied: " + copied);
            }
        } catch (IOException e) {
            LOG.log(Level.SEVERE, "fixtures not copied", e);
        }
        // the fixtures, and anything left uncommitted (a crash, notes from before git)
        Notes.commit(this);
    }

    /**
     * Reloads the list each time it's back in front, e.g. after editing a note:
     * the editor has saved, renamed and committed before. onResume rather than
     * onStart: an editor that closes at once (a note that can't be read) never
     * fully hides the list, and onStart wouldn't run.
     */
    @Override
    protected void onResume() {
        super.onResume();
        showSyncStatus();
        // a long task started before the screen was rebuilt, or before the app
        // was left: the list is loaded once it ends
        Notes.Task running = Notes.running();
        if (running != null) {
            follow(running);
            return;
        }
        loadNotes(false);
    }

    /**
     * While a long task runs, touches are ignored: the message that can't be
     * closed only stops those that come after its window is shown, and a tap
     * already queued (a note, "New", a swipe, the menu) would use the
     * repository alongside the task.
     */
    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (Notes.running() != null) {
            return true;
        }
        return super.dispatchTouchEvent(event);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // a rebuilt screen shows its own
        if (waiting != null) {
            waiting.dismiss();
        }
    }

    /**
     * Leaving the list (a note opened, home, a rebuilt screen) ends the chance to
     * undo.
     */
    @Override
    protected void onStop() {
        super.onStop();
        commitDelete();
    }

    /**
     * Lists the notes and shows them, with the dates known now.
     *
     * @param toTop whether to scroll to the top once shown
     */
    private void loadNotes(boolean toTop) {
        List<String> loaded;
        try {
            loaded = Notes.store(this).list();
        } catch (IOException e) {
            LOG.log(Level.SEVERE, "notes not listed", e);
            Toast.makeText(this, R.string.notes_not_listed, Toast.LENGTH_LONG).show();
            return;
        }
        Map<String, Instant> edits = lastEdits();
        loaded.sort(Note.newestEditFirst(edits));
        notes = loaded;
        lastEdits = edits;
        showNotes(toTop);
    }

    /**
     * When each note was last edited, from git. Too many commits to read at once
     * (no saved dates) are read on the network thread, while the list waits, and
     * the list then reloads with their dates. Without the repository, the list
     * still shows, without dates.
     */
    private Map<String, Instant> lastEdits() {
        try {
            GitRepo git = Notes.git(this);
            boolean upToDate = git.updateDates();
            // copied before the read below starts writing them on the network
            // thread
            Map<String, Instant> edits = git.lastEdits();
            if (!upToDate) {
                follow(Notes.readDates(git));
            }
            return edits;
        } catch (IOException | GitAPIException | RuntimeException e) {
            LOG.log(Level.SEVERE, "dates not read", e);
            return new HashMap<>();
        }
    }

    /**
     * Shows every note except the one waiting to be deleted.
     *
     * @param toTop whether to scroll to the top once shown
     */
    private void showNotes(boolean toTop) {
        String hidden = pendingDelete;
        List<NoteRow> shown = new ArrayList<>();
        for (String path : notes) {
            if (!path.equals(hidden)) {
                shown.add(new NoteRow(path, lastEdits.get(path), null));
            }
        }
        RecyclerView list = findViewById(R.id.notes);
        adapter.submitList(shown, toTop ? () -> list.scrollToPosition(0) : null);
    }

    /** Takes the note off the list and offers to undo. Nothing is deleted yet. */
    private void deleteWithUndo(String note) {
        // only the last delete can be undone
        commitDelete();
        pendingDelete = note;
        showNotes(false);

        // Each message acts only while it is the current one: once Undo is
        // tapped, or a newer delete has replaced it, it no longer stands for
        // pendingDelete, even if the same note is swiped again before its exit
        // animation ends. Comparing the note instead would let this message
        // delete the newer one when it finishes leaving.
        Snackbar message = Snackbar.make(findViewById(R.id.notes), R.string.note_deleted, UNDO_MS)
                .setAnchorView(R.id.new_note);
        message.setAction(R.string.undo, v -> {
            if (message == undoMessage) {
                LOG.info("delete undone: " + note);
                undoMessage = null;
                pendingDelete = null;
                showNotes(false);
            }
        }).addCallback(new BaseTransientBottomBar.BaseCallback<Snackbar>() {
            @Override
            public void onDismissed(Snackbar dismissed, int event) {
                if (dismissed == undoMessage) {
                    commitDelete();
                }
            }
        });
        undoMessage = message;
        message.show();
    }

    /** Deletes the file of the note swiped away, if any, and commits. */
    private void commitDelete() {
        if (pendingDelete == null) {
            return;
        }
        String path = pendingDelete;
        pendingDelete = null;
        notes.removeIf(path::equals);
        // no longer the current message: its own dismissal does nothing more
        Snackbar message = undoMessage;
        undoMessage = null;
        if (message != null) {
            message.dismiss();
        }

        try {
            Notes.store(this).delete(path);
            Notes.commit(this);
        } catch (IOException e) {
            LOG.log(Level.SEVERE, "note not deleted: " + path, e);
            Toast.makeText(this, R.string.note_not_deleted, Toast.LENGTH_LONG).show();
            // back in the list, since it's still on disk
            loadNotes(false);
        }
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.main, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == R.id.search) {
            startActivity(new Intent(this, SearchActivity.class));
            return true;
        }
        if (item.getItemId() == R.id.sync) {
            sync();
            return true;
        }
        if (item.getItemId() == R.id.settings) {
            startActivity(new Intent(this, SettingsActivity.class));
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    /** Syncs, or opens the settings while the remote isn't set up. */
    private void sync() {
        SyncManager.Remote remote = Settings.remote(this);
        if (remote == null) {
            startActivity(new Intent(this, SettingsActivity.class));
            return;
        }
        // nothing waiting for "Undo" stays out of the sync
        commitDelete();
        follow(Notes.sync(this, remote));
    }

    /**
     * Shows what the task does ("Syncing…") until it ends, in a message that
     * can't be closed, then reloads the list: a sync may bring notes, and both
     * change the dates.
     */
    private void follow(Notes.Task task) {
        if (waiting != null) {
            // already followed: back in front from home
            return;
        }
        waiting = new MaterialAlertDialogBuilder(this)
                .setMessage(task.message())
                .setCancelable(false)
                .show();
        task.done().whenComplete((result, error) -> runOnUiThread(() -> {
            if (isDestroyed()) {
                return;
            }
            AlertDialog shown = waiting;
            waiting = null;
            if (shown != null) {
                shown.dismiss();
            }
            showSyncStatus();
            if (error != null) {
                // only reading the dates fails: shown without them until the
                // list is back in front, which tries again
                LOG.log(Level.SEVERE, "dates not read", error);
                Toast.makeText(this, R.string.dates_not_read, Toast.LENGTH_LONG).show();
                return;
            }
            // the notes may all have moved: without it, the list would stay on
            // rows that went down
            loadNotes(true);
        }));
    }

    private void showSyncStatus() {
        ActionBar bar = getSupportActionBar();
        if (bar != null) {
            bar.setSubtitle(SyncStatus.line(this));
        }
    }

    private void openNote(String path) {
        Intent intent = new Intent(this, NoteActivity.class);
        intent.putExtra(NoteActivity.EXTRA_PATH, path);
        startActivity(intent);
    }
}
