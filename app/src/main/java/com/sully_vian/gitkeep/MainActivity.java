package com.sully_vian.gitkeep;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.jgit.api.errors.GitAPIException;
import org.jspecify.annotations.Nullable;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.BaseTransientBottomBar;
import com.google.android.material.snackbar.Snackbar;
import com.sully_vian.gitkeep.core.GitRepo;
import com.sully_vian.gitkeep.core.NotTextException;
import com.sully_vian.gitkeep.core.Note;
import com.sully_vian.gitkeep.core.NoteStore;
import com.sully_vian.gitkeep.core.Search;
import com.sully_vian.gitkeep.core.SyncManager;

import android.content.Intent;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Toast;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SearchView;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.RecyclerView;

/**
 * The note list: notes never committed on top, then the last edited first.
 * Tapping a note opens it, "New" starts one, and
 * swiping a note deletes it.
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

    /** Swiping a row deletes it; detached during a search. */
    private @Nullable ItemTouchHelper swipe;

    /**
     * While a search is open, each note's content by path, read when it opened;
     * null for a file that isn't text. Null when no search is open. Nothing can
     * change the files meanwhile: a search allows no edit, delete or sync.
     */
    private @Nullable Map<String, @Nullable String> texts;

    /** The words typed in the open search. */
    private String query = "";

    /** The app bar's search, once the menu is made. */
    private @Nullable MenuItem searchItem;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        RecyclerView list = findViewById(R.id.notes);
        list.setAdapter(adapter);
        swipe = new ItemTouchHelper(new SwipeToDelete(this, position -> deleteWithUndo(adapter.pathAt(position))));
        swipe.attachToRecyclerView(list);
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
        if (texts != null) {
            // back from home during a search
            showResults();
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
        if (texts != null) {
            // e.g. a screen reader's action: a search allows no delete
            return;
        }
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
        MenuItem search = menu.findItem(R.id.search);
        searchItem = search;
        // set in the menu's file
        SearchView box = (SearchView) Objects.requireNonNull(search.getActionView());
        box.setQueryHint(getString(R.string.search_hint));
        box.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
            @Override
            public boolean onQueryTextSubmit(String typed) {
                // the results are already shown: only hide the keyboard
                box.clearFocus();
                return true;
            }

            @Override
            public boolean onQueryTextChange(String typed) {
                query = typed;
                if (texts != null) {
                    showResults();
                }
                return true;
            }
        });
        search.setOnActionExpandListener(new MenuItem.OnActionExpandListener() {
            @Override
            public boolean onMenuItemActionExpand(MenuItem item) {
                menu.findItem(R.id.sync).setVisible(false);
                menu.findItem(R.id.settings).setVisible(false);
                startSearch();
                return true;
            }

            @Override
            public boolean onMenuItemActionCollapse(MenuItem item) {
                endSearch();
                // made again, with every item: showing the hidden ones again
                // here also hides the search icon
                invalidateOptionsMenu();
                return true;
            }
        });
        return true;
    }

    /**
     * Search mode: only opening a result is allowed. Reads the contents of the
     * notes once, for every search typed until it closes.
     */
    private void startSearch() {
        commitDelete();
        findViewById(R.id.new_note).setVisibility(View.GONE);
        if (swipe != null) {
            swipe.attachToRecyclerView(null);
        }
        long start = System.nanoTime();
        NoteStore store = Notes.store(this);
        Map<String, @Nullable String> read = new HashMap<>();
        for (String path : notes) {
            try {
                read.put(path, store.read(path).content());
            } catch (NotTextException e) {
                read.put(path, null);
            } catch (IOException | IllegalArgumentException e) {
                // searched by name only
                LOG.log(Level.WARNING, "note not read for the search: " + path, e);
                read.put(path, null);
            }
        }
        LOG.info("search opened, notes read: " + read.size() + ", in " + (System.nanoTime() - start) / 1_000_000
                + " ms");
        texts = read;
        query = "";
        showResults();
    }

    /** Back to the main list. */
    private void endSearch() {
        texts = null;
        query = "";
        findViewById(R.id.new_note).setVisibility(View.VISIBLE);
        if (swipe != null) {
            swipe.attachToRecyclerView(findViewById(R.id.notes));
        }
        loadNotes(true);
    }

    /**
     * The notes matching {@link #query}, in the list's order, each with the
     * content around its first match. Nothing typed: no note.
     */
    private void showResults() {
        Map<String, @Nullable String> read = texts;
        if (read == null) {
            return;
        }
        Search search = new Search(query);
        List<NoteRow> results = new ArrayList<>();
        for (String path : notes) {
            String text = read.get(path);
            if (search.matches(Note.name(path), text)) {
                Search.Match match = text == null ? null : search.firstIn(text);
                results.add(new NoteRow(path, lastEdits.get(path),
                        text == null || match == null ? null : Search.snippet(text, match)));
            }
        }
        RecyclerView list = findViewById(R.id.notes);
        adapter.submitList(results, () -> list.scrollToPosition(0));
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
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
        Map<String, @Nullable String> read = texts;
        String text = read == null ? null : read.get(path);
        Search.Match match = text == null ? null : new Search(query).firstIn(text);
        if (match != null) {
            // the match shown in the snippet
            intent.putExtra(NoteActivity.EXTRA_MATCH, match.start());
        }
        MenuItem search = searchItem;
        if (search != null && search.isActionViewExpanded()) {
            // coming back from the note shows the main list
            search.collapseActionView();
        }
        startActivity(intent);
    }
}
