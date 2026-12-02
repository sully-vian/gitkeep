package com.sully_vian.gitkeep;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.EditText;
import android.widget.Toast;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.textfield.TextInputLayout;
import com.sully_vian.gitkeep.core.LogPaths;
import com.sully_vian.gitkeep.core.Note;
import com.sully_vian.gitkeep.core.NoteStore;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.NoSuchFileException;
import java.time.OffsetDateTime;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.jspecify.annotations.Nullable;

/**
 * The note editor: the note's name, and its whole content. The content saves by
 * itself: a moment after the last keystroke, and when leaving the screen. A
 * read-only note (not valid UTF-8) can't be edited, but can be renamed.
 *
 * <p>
 * The name is checked while typed: below the field, either the note's folder
 * or why the name is refused. The note is renamed when the editor is left
 * (closed, or another app), after the last save. A name refused then is never
 * used: the note keeps its name, and a message says so.
 *
 * <p>
 * Opened without {@link #EXTRA_PATH}, it starts a new note: its file name and
 * creation time are chosen right away, but the file is only written once
 * something is typed, so a new note left empty never exists on disk.
 */
public class NoteActivity extends AppCompatActivity {

    /**
     * The path of the note to open, e.g. "work/Standup.md". Without it, a new
     * note is started.
     */
    public static final String EXTRA_PATH = "com.sully_vian.gitkeep.extra.PATH";

    /**
     * Saved state across a rotation or the app being killed in the background:
     * the note's path, so that a new note stays the same note instead of
     * starting another one, whether it isn't written yet, and the name typed.
     * A rename started when leaving may end after the state is saved: the note
     * is then found under the name typed.
     */
    private static final String STATE_PATH = "path";
    private static final String STATE_NEW = "new";
    private static final String STATE_NAME = "name";

    private static final Logger LOG = Logger.getLogger(NoteActivity.class.getName());

    /** How long after the last keystroke the note is saved. */
    private static final long SAVE_DELAY_MS = 2000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable saveLater = this::save;

    private NoteStore store;
    private TextInputLayout nameLayout;
    private EditText name;
    private EditText body;

    /**
     * The note as it is on disk (as last read or written). Null until the note
     * is read: nothing is saved before that. Only used on the main thread.
     */
    private @Nullable Note saved;

    /** False for a new note until its first write. Only used on the main thread. */
    private boolean onDisk;

    /**
     * The note's file as the I/O thread knows it, only used there: its path, set
     * when the note is read, then changed only by a rename, so that a save
     * queued after a rename writes under the new name, whenever the main thread
     * learns of it. Null until the note is read.
     */
    private @Nullable String ioPath;

    /** Whether the file exists: false for a new note until a write succeeds. Only used on the I/O thread. */
    private boolean ioWritten;

    /** Whether the last write failed (its message is shown). Only used on the I/O thread. */
    private boolean ioWriteFailed;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_note);
        nameLayout = findViewById(R.id.name_layout);
        name = findViewById(R.id.name);
        body = findViewById(R.id.body);

        store = Notes.store(this);
        String path = getIntent().getStringExtra(EXTRA_PATH);
        boolean notWrittenYet = false;
        String typedName = null;
        if (savedInstanceState != null && savedInstanceState.getString(STATE_PATH) != null) {
            path = savedInstanceState.getString(STATE_PATH);
            notWrittenYet = savedInstanceState.getBoolean(STATE_NEW);
            typedName = savedInstanceState.getString(STATE_NAME);
        }
        if (path == null) {
            Notes.IO.execute(this::startNewNote);
        } else {
            // after a rotation, the fields already hold what was typed: read the
            // note only to know what's on disk, without overwriting the fields
            String notePath = path;
            boolean mayBeMissing = notWrittenYet;
            boolean fillFields = savedInstanceState == null;
            String renamedTo = typedName;
            Notes.IO.execute(() -> loadNote(notePath, mayBeMissing, fillFields, renamedTo));
        }

        TextWatcher saveWhenIdle = new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                handler.removeCallbacks(saveLater);
                handler.postDelayed(saveLater, SAVE_DELAY_MS);
            }
        };
        body.addTextChangedListener(saveWhenIdle);
        name.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                checkName();
            }
        });
    }

    @Override
    protected void onPause() {
        super.onPause();
        // leaving the screen (back, home, another app, rotation): save now
        handler.removeCallbacks(saveLater);
        save();
        // closing (back): renamed and committed now, so that the commit comes
        // before the list's reload, which is queued in its onResume, before this
        // onStop
        if (isFinishing()) {
            renameWhenLeaving(true);
            commitWhenLeaving();
        }
    }

    /**
     * Left for another app, home, or the screen turned off: renamed, and the
     * edits so far committed, as when closing, since the app may be killed
     * before coming back. Not for a rotation, which doesn't leave the note, nor
     * when closing, already done in {@link #onPause}.
     */
    @Override
    protected void onStop() {
        super.onStop();
        if (!isFinishing() && !isChangingConfigurations()) {
            renameWhenLeaving(false);
            commitWhenLeaving();
        }
    }

    /**
     * Commits on the I/O thread, after the save queued just before. Autosaves
     * while typing don't commit: one commit per visit to the editor, not one per
     * pause in the typing.
     */
    private void commitWhenLeaving() {
        // the application, not this screen, which may be gone by then
        Context app = getApplicationContext();
        Notes.IO.execute(() -> Notes.commit(app));
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (saved == null) {
            return;
        }
        state.putString(STATE_PATH, saved.path());
        state.putBoolean(STATE_NEW, !onDisk);
        state.putString(STATE_NAME, name.getText().toString());
    }

    /**
     * Runs on the I/O thread: names the note after the current time (its
     * creation time), and starts from an empty note with that name. Nothing is
     * written. A name already taken (a note created in the same second) refuses
     * the new note.
     */
    private void startNewNote() {
        String path = store.newPath(OffsetDateTime.now());
        if (path == null) {
            LOG.info("new note refused: its name is taken");
            runOnUiThread(() -> {
                Toast.makeText(this, R.string.new_note_taken, Toast.LENGTH_LONG).show();
                finish();
            });
            return;
        }
        LOG.info("new note");
        ioPath = path;
        ioWritten = false;
        Note empty = new Note(path);
        runOnUiThread(() -> {
            saved = empty;
            onDisk = false;
            name.setText(empty.name());
            showFolder();
            body.requestFocus();
        });
    }

    /**
     * Runs on the I/O thread; the fields are filled on the main thread.
     *
     * @param mayBeMissing for a new note that may not be written yet: when its
     *                     file doesn't exist, start from an empty note instead of
     *                     failing
     * @param renamedTo    the name typed before the state was saved, if any:
     *                     where to look when the file isn't at its path, moved
     *                     by a rename that ended after the state was saved
     */
    private void loadNote(String path, boolean mayBeMissing, boolean fillFields, @Nullable String renamedTo) {
        try {
            Note note;
            boolean exists = true;
            try {
                note = store.read(path);
                LOG.info("opened " + LogPaths.hash(path));
            } catch (NoSuchFileException e) {
                Note renamed = readRenamed(path, renamedTo);
                if (renamed != null) {
                    note = renamed;
                    path = note.path();
                    LOG.info("opened " + LogPaths.hash(path) + ", renamed while away");
                } else if (mayBeMissing) {
                    note = new Note(path);
                    exists = false;
                } else {
                    throw e;
                }
            }
            ioPath = note.path();
            ioWritten = exists;
            Note loaded = note;
            boolean loadedOnDisk = exists;
            runOnUiThread(() -> {
                saved = loaded;
                onDisk = loadedOnDisk;
                if (fillFields) {
                    name.setText(loaded.name());
                    body.setText(loaded.content());
                }
                // after a rotation, the field keeps a name typed before it
                checkName();
                if (loaded.readOnly()) {
                    body.setFocusable(false);
                    body.setCursorVisible(false);
                    body.setKeyListener(null);
                }
            });
        } catch (IOException | IllegalArgumentException e) {
            LOG.log(Level.SEVERE, "note not read: " + LogPaths.hash(path), e);
            runOnUiThread(() -> {
                Toast.makeText(this, R.string.note_not_read, Toast.LENGTH_LONG).show();
                finish();
            });
        }
    }

    /**
     * The note under the name typed in the same folder, or null when there's
     * none, or the name isn't one. Runs on the I/O thread.
     */
    private @Nullable Note readRenamed(String path, @Nullable String renamedTo) throws IOException {
        if (renamedTo == null || renamedTo.equals(Note.name(path))) {
            return null;
        }
        try {
            return store.read(Note.path(Note.tag(path), renamedTo));
        } catch (NoSuchFileException | IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Writes the content to the note's file, on the I/O thread, when it differs
     * from what's on disk. A read-only note is never written.
     */
    private void save() {
        if (saved == null || saved.readOnly()) {
            return;
        }
        Note edited = saved.withContent(body.getText().toString());
        if (edited.equals(saved)) {
            return;
        }
        saved = edited;
        onDisk = true;
        String content = edited.content();
        Notes.IO.execute(() -> {
            // the path as of now on the I/O thread: renamed, maybe, since
            String path = ioPath;
            if (path == null) {
                return;
            }
            try {
                store.write(new Note(path, content));
                ioWritten = true;
                ioWriteFailed = false;
            } catch (IOException e) {
                ioWriteFailed = true;
                LOG.log(Level.SEVERE, "note not saved: " + LogPaths.hash(path), e);
                runOnUiThread(() -> Toast.makeText(this, R.string.note_not_saved, Toast.LENGTH_LONG).show());
            }
        });
    }

    /**
     * Checks the name typed against the note's folder, on the I/O thread (a
     * taken name is found on disk), and shows why it's refused, if it is.
     */
    private void checkName() {
        Note note = saved;
        if (note == null) {
            // not read yet: checked once it is
            return;
        }
        String typed = name.getText().toString();
        if (typed.equals(note.name())) {
            showFolder();
            return;
        }
        String tag = note.tag();
        Notes.IO.execute(() -> {
            NoteStore.NameProblem problem = store.checkName(tag, typed);
            runOnUiThread(() -> {
                // only the answer for what the field still holds
                if (!typed.equals(name.getText().toString())) {
                    return;
                }
                if (problem == null) {
                    showFolder();
                } else {
                    nameLayout.setError(getString(message(problem)));
                }
            });
        });
    }

    /** Below the name: the note's folder ("In work/meetings"), nothing at the root. */
    private void showFolder() {
        nameLayout.setError(null);
        nameLayout.setErrorEnabled(false);
        String tag = saved == null ? "" : saved.tag();
        nameLayout.setHelperText(tag.isEmpty() ? null : getString(R.string.name_in_tag, tag));
    }

    private static @StringRes int message(NoteStore.NameProblem problem) {
        switch (problem) {
            case EMPTY:
                return R.string.name_empty;
            case SLASH:
                return R.string.name_slash;
            case NUL:
                return R.string.name_nul;
            case HIDDEN:
                return R.string.name_hidden;
            case TOO_LONG:
                return R.string.name_too_long;
            case TAKEN:
            default:
                return R.string.name_taken;
        }
    }

    /**
     * Moves the note to the name typed, on the I/O thread, after the save queued
     * just before, then tells the main thread its new path. The name is checked
     * again there: the folder may have changed since it was typed. A name that
     * isn't used always gets a message, except after a failed save, whose
     * message is already shown:
     * <ul>
     * <li>refused: the note keeps its name;
     * <li>a new note never written (left empty), when the editor closes: it
     * isn't created, named or not. Left for another app, it's still being
     * written: nothing is said, and the name waits.
     * </ul>
     *
     * @param closing whether the editor closes, rather than another app coming
     *                in front
     */
    private void renameWhenLeaving(boolean closing) {
        if (saved == null) {
            return;
        }
        String typed = name.getText().toString();
        // the application, not this screen, which may be gone by then
        Context app = getApplicationContext();
        Notes.IO.execute(() -> {
            String from = ioPath;
            if (from == null) {
                return;
            }
            Note current = new Note(from);
            if (typed.equals(current.name())) {
                return;
            }
            if (!ioWritten) {
                if (!closing) {
                    return;
                }
                if (ioWriteFailed) {
                    LOG.info("rename skipped: the note was never saved");
                } else {
                    LOG.info("rename skipped: an empty new note isn't created");
                    showLater(app, app.getString(R.string.empty_note_not_created));
                }
                return;
            }
            String to = Note.path(current.tag(), typed);
            NoteStore.NameProblem problem = store.checkName(current.tag(), typed);
            if (problem == null) {
                try {
                    store.move(from, to);
                    ioPath = to;
                    LOG.info("renamed " + LogPaths.hash(from) + " to " + LogPaths.hash(to));
                    runOnUiThread(() -> renamed(from, to));
                    return;
                } catch (FileAlreadyExistsException e) {
                    // taken between the check and the move
                    problem = NoteStore.NameProblem.TAKEN;
                } catch (IOException e) {
                    LOG.log(Level.SEVERE, "note not renamed: " + LogPaths.hash(from), e);
                    showLater(app, app.getString(R.string.note_not_renamed));
                    return;
                }
            }
            LOG.info("rename refused: " + problem);
            showLater(app, app.getString(R.string.name_refused, current.name(), app.getString(message(problem))));
        });
    }

    /** On the main thread, after a rename: the note's new path, for the next visit and a rotation. */
    private void renamed(String from, String to) {
        Note note = saved;
        if (note != null && note.path().equals(from)) {
            saved = new Note(to, note.content(), note.readOnly());
            checkName();
        }
    }

    /** A message from the I/O thread, shown even once this screen is gone. */
    private static void showLater(Context app, String message) {
        new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(app, message, Toast.LENGTH_LONG).show());
    }
}
