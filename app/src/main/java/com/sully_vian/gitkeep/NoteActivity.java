package com.sully_vian.gitkeep;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.NoSuchFileException;
import java.time.OffsetDateTime;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.jspecify.annotations.Nullable;

import com.google.android.material.textfield.TextInputLayout;
import com.sully_vian.gitkeep.core.NotTextException;
import com.sully_vian.gitkeep.core.Note;
import com.sully_vian.gitkeep.core.NoteStore;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.Layout;
import android.text.TextWatcher;
import android.widget.EditText;
import android.widget.Toast;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.widget.NestedScrollView;

/**
 * The note editor: the note's name, and its whole content. The content saves by
 * itself: a moment after the last keystroke, and when leaving the screen.
 *
 * <p>
 * The name is checked while typed: below the field, either the note's folder
 * or why the name is refused. The note is renamed when the editor is left
 * (closed, home, another app, but not a rebuilt screen), after the last save. A
 * name
 * refused then is never used: the note keeps its name, a message says why, and
 * the field shows the note's name again.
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
     * Where a search found the note's content, as a position in it: the note
     * opens scrolled so that it's in view. Without it, the note opens at the top.
     */
    public static final String EXTRA_MATCH = "com.sully_vian.gitkeep.extra.MATCH";

    /**
     * Saved state across a rebuilt screen (dark mode switched…) or the app being
     * killed in the background:
     * the note's path, so that a new note stays the same note instead of
     * starting another one, and whether it isn't written yet. The rename is done
     * before the state is saved, so the path is the file's.
     */
    private static final String STATE_PATH = "path";
    private static final String STATE_NEW = "new";

    private static final Logger LOG = Logger.getLogger(NoteActivity.class.getName());

    /** How long after the last keystroke the note is saved. */
    private static final long SAVE_DELAY_MS = 2000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable saveLater = this::save;

    private NoteStore store;
    private TextInputLayout nameLayout;
    private EditText name;
    private EditText body;

    /** Scrolls the body: a text field scrolling itself doesn't fling. */
    private NestedScrollView bodyScroll;

    /**
     * The note as it is on disk (as last read or written). Null until the note
     * is read: nothing is saved before that.
     */
    private @Nullable Note saved;

    /** False for a new note until its first write. */
    private boolean onDisk;

    /** Whether the last write failed (its message is shown). */
    private boolean writeFailed;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_note);
        nameLayout = findViewById(R.id.name_layout);
        name = findViewById(R.id.name);
        body = findViewById(R.id.body);
        bodyScroll = findViewById(R.id.body_scroll);

        store = Notes.store(this);
        String path = getIntent().getStringExtra(EXTRA_PATH);
        boolean notWrittenYet = false;
        String restoredPath = savedInstanceState == null ? null : savedInstanceState.getString(STATE_PATH);
        boolean restored = restoredPath != null;
        if (savedInstanceState != null && restoredPath != null) {
            path = restoredPath;
            notWrittenYet = savedInstanceState.getBoolean(STATE_NEW);
        }
        if (path == null) {
            startNewNote();
        } else {
            // restored (a rebuilt screen, the app killed in the background): the fields
            // get back what was typed by themselves
            openNote(path, notWrittenYet, !restored);
            int match = getIntent().getIntExtra(EXTRA_MATCH, -1);
            if (!restored && match >= 0 && match <= body.length()) {
                // once laid out: no cursor, no keyboard, only scrolled to the match's line
                body.post(() -> {
                    Layout layout = body.getLayout();
                    if (layout == null) {
                        LOG.warning("body not laid out: not scrolled to the match");
                        return;
                    }
                    bodyScroll.scrollTo(0, layout.getLineTop(layout.getLineForOffset(match)));
                });
            }
        }

        body.addTextChangedListener(new TextWatcher() {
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
        });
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

    /**
     * Leaving the screen saves. Leaving the note (closed, home, another app, the
     * screen turned off) also renames and commits, since the app may be killed
     * before coming back; a rebuilt screen (dark mode switched…) doesn't leave
     * the note. All done before the
     * state is saved, and before the list's onResume when closing.
     */
    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(saveLater);
        save();
        if (!isChangingConfigurations()) {
            renameIfTyped();
            // one commit per visit to the editor, not one per pause in the typing
            Notes.commit(this);
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (saved == null) {
            return;
        }
        state.putString(STATE_PATH, saved.path());
        state.putBoolean(STATE_NEW, !onDisk);
    }

    /**
     * Names the note after the current time (its creation time), and starts from
     * an empty note with that name. Nothing is written. A name already taken (a
     * note created in the same second) refuses the new note.
     */
    private void startNewNote() {
        String path = store.newPath(OffsetDateTime.now());
        if (path == null) {
            LOG.info("new note refused: its name is taken");
            Toast.makeText(this, R.string.new_note_taken, Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        LOG.info("new note");
        saved = new Note(path);
        onDisk = false;
        name.setText(saved.name());
        showFolder();
        body.requestFocus();
    }

    /**
     * Reads the note, and fills the fields with it.
     *
     * @param mayBeMissing for a new note that may not be written yet: when its
     *                     file doesn't exist, start from an empty note instead of
     *                     failing
     */
    private void openNote(String path, boolean mayBeMissing, boolean fillFields) {
        Note note;
        boolean exists = true;
        try {
            try {
                note = store.read(path);
                LOG.info("opened note " + path);
            } catch (NoSuchFileException e) {
                if (!mayBeMissing) {
                    throw e;
                }
                note = new Note(path);
                exists = false;
            }
        } catch (NotTextException e) {
            LOG.info("not opened, not text: " + path);
            Toast.makeText(this, R.string.note_not_text, Toast.LENGTH_LONG).show();
            finish();
            return;
        } catch (IOException | IllegalArgumentException e) {
            LOG.log(Level.SEVERE, "note not read: " + path, e);
            Toast.makeText(this, R.string.note_not_read, Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        saved = note;
        onDisk = exists;
        if (fillFields) {
            name.setText(note.name());
            body.setText(note.content());
        }
        checkName();
    }

    /**
     * Writes the content to the note's file when it differs from what's on disk.
     * A failed write is tried again on the next save.
     */
    private void save() {
        if (saved == null) {
            return;
        }
        Note edited = saved.withContent(body.getText().toString());
        if (edited.equals(saved)) {
            return;
        }
        try {
            store.write(edited);
            saved = edited;
            onDisk = true;
            writeFailed = false;
        } catch (IOException e) {
            writeFailed = true;
            LOG.log(Level.SEVERE, "note not saved: " + edited.path(), e);
            Toast.makeText(this, R.string.note_not_saved, Toast.LENGTH_LONG).show();
        }
    }

    /**
     * Checks the name typed against the note's folder (a taken name is found on
     * disk), and shows why it's refused, if it is.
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
        NoteStore.NameProblem problem = store.checkName(note.tag(), typed);
        if (problem == null) {
            showFolder();
        } else {
            nameLayout.setError(getString(message(problem)));
        }
    }

    /**
     * Below the name: the note's folder ("In work/meetings"), nothing at the root.
     */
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
     * Moves the note to the name typed, after the last save. The name is checked
     * again: the folder may have changed since it was typed. A name that isn't
     * used always gets a message, except after a failed save, whose message is
     * already shown:
     * <ul>
     * <li>refused: the note keeps its name, and the field shows it again;
     * <li>a new note never written (left empty), when the editor closes: it
     * isn't created, named or not. Left for another app, it may still be
     * written: nothing is said, and the name waits.
     * </ul>
     */
    private void renameIfTyped() {
        Note note = saved;
        if (note == null) {
            return;
        }
        String typed = name.getText().toString();
        if (typed.equals(note.name())) {
            return;
        }
        // the application: the message stays once this screen is gone
        Context app = getApplicationContext();
        if (!onDisk) {
            if (!isFinishing()) {
                return;
            }
            if (writeFailed) {
                LOG.info("rename skipped: the note was never saved");
            } else {
                LOG.info("rename skipped: an empty new note isn't created");
                Toast.makeText(app, R.string.empty_note_not_created, Toast.LENGTH_LONG).show();
            }
            return;
        }
        String from = note.path();
        String to = Note.path(note.tag(), typed);
        NoteStore.NameProblem problem = store.checkName(note.tag(), typed);
        if (problem == null) {
            try {
                store.move(from, to);
                saved = new Note(to, note.content());
                LOG.info("renamed " + from + " to " + to);
                return;
            } catch (FileAlreadyExistsException e) {
                // taken between the check and the move
                problem = NoteStore.NameProblem.TAKEN;
            } catch (IOException e) {
                LOG.log(Level.SEVERE, "note not renamed: " + from, e);
                Toast.makeText(app, R.string.note_not_renamed, Toast.LENGTH_LONG).show();
                name.setText(note.name());
                return;
            }
        }
        LOG.info("rename refused: " + problem);
        Toast.makeText(app, app.getString(R.string.name_refused, note.name(), app.getString(message(problem))),
                Toast.LENGTH_LONG).show();
        name.setText(note.name());
    }
}
