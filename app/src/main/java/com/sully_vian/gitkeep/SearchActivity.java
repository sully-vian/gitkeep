package com.sully_vian.gitkeep;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.jspecify.annotations.Nullable;

import com.sully_vian.gitkeep.core.NotTextException;
import com.sully_vian.gitkeep.core.Note;
import com.sully_vian.gitkeep.core.NoteStore;
import com.sully_vian.gitkeep.core.Search;

import android.content.Intent;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SearchView;
import androidx.recyclerview.widget.RecyclerView;

/**
 * The search: the notes whose name or content matches the words typed, by
 * path, each with the line around its first match. No dates: reading them from
 * git isn't worth it to find a note. Tapping a result
 * opens it; back from the note shows the results again.
 */
public class SearchActivity extends AppCompatActivity {

    private static final Logger LOG = Logger.getLogger(SearchActivity.class.getName());

    // no delete here: a search only finds and opens notes
    private final NoteAdapter adapter = new NoteAdapter(this::openNote, null);

    /** The notes by path, as listed when the screen came in front. */
    private List<String> notes = new ArrayList<>();

    /**
     * Each note's content by path; null for a file that isn't text, searched by
     * name only.
     */
    private Map<String, @Nullable String> texts = new HashMap<>();

    /** The words typed. */
    private String query = "";

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_search);
        RecyclerView list = findViewById(R.id.results);
        list.setAdapter(adapter);
    }

    /**
     * Reads the notes each time the screen comes in front: a note opened from
     * the results may have been edited, renamed or deleted.
     */
    @Override
    protected void onResume() {
        super.onResume();
        // the results stay where they were scrolled
        readNotes();
        showResults(false);
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.search, menu);
        MenuItem search = menu.findItem(R.id.search);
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
                showResults(true);
                return true;
            }
        });
        search.setOnActionExpandListener(new MenuItem.OnActionExpandListener() {
            @Override
            public boolean onMenuItemActionExpand(MenuItem item) {
                return true;
            }

            @Override
            public boolean onMenuItemActionCollapse(MenuItem item) {
                // the box's arrow: the search is the whole screen
                finish();
                return true;
            }
        });
        // the search is the whole screen: open from the start
        search.expandActionView();
        return true;
    }

    /** Lists the notes and reads their contents. */
    private void readNotes() {
        long start = System.nanoTime();
        NoteStore store = Notes.store(this);
        List<String> listed;
        try {
            listed = store.list();
        } catch (IOException e) {
            LOG.log(Level.SEVERE, "notes not listed for the search", e);
            Toast.makeText(this, R.string.notes_not_listed, Toast.LENGTH_LONG).show();
            listed = new ArrayList<>();
        }

        Map<String, @Nullable String> read = new HashMap<>();
        for (String path : listed) {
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
        notes = listed;
        texts = read;
        LOG.info("notes read for the search: " + read.size() + ", in " + (System.nanoTime() - start) / 1_000_000
                + " ms");
    }

    /**
     * The notes matching {@link #query}, by path, each with the
     * content around its first match. Nothing typed: no note.
     *
     * @param toTop whether to scroll to the top once shown
     */
    private void showResults(boolean toTop) {
        Search search = new Search(query);
        List<NoteRow> results = new ArrayList<>();
        for (String path : notes) {
            String text = texts.get(path);
            if (search.matches(Note.name(path), text)) {
                Search.Match match = text == null ? null : search.firstIn(text);
                results.add(new NoteRow(path, null,
                        text == null || match == null ? null : Search.snippet(text, match)));
            }
        }
        RecyclerView list = findViewById(R.id.results);
        adapter.submitList(results, toTop ? () -> list.scrollToPosition(0) : null);
    }

    private void openNote(String path) {
        Intent intent = new Intent(this, NoteActivity.class);
        intent.putExtra(NoteActivity.EXTRA_PATH, path);
        String text = texts.get(path);
        Search.Match match = text == null ? null : new Search(query).firstIn(text);
        if (match != null) {
            // the match shown in the snippet
            intent.putExtra(NoteActivity.EXTRA_MATCH, match.start());
        }
        startActivity(intent);
    }
}
