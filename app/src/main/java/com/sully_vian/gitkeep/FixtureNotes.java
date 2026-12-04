package com.sully_vian.gitkeep;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import com.sully_vian.gitkeep.core.NoteStore;

import android.content.res.AssetManager;

/**
 * Sample notes for development: debug builds bundle the repository's fixtures,
 * with their folders, as assets/fixtures/; release builds bundle nothing (see
 * app/build.gradle).
 */
final class FixtureNotes {

    private static final String ASSETS_DIR = "fixtures";

    private FixtureNotes() {
    }

    /**
     * Copies the bundled fixtures into the notes folder when it has no notes, so
     * that a fresh debug install has something to show. Does nothing in release
     * builds (no fixtures bundled), or when there already are notes.
     *
     * <p>
     * The files are copied byte for byte, not through {@link NoteStore#write}:
     * some fixtures deliberately don't follow the writing rules.
     *
     * <p>
     * Blocking file I/O: call it on {@link Notes#IO}.
     *
     * @return the number of fixtures copied
     */
    static int copyIfNoNotes(AssetManager assets, NoteStore store, Path notesDir) throws IOException {
        String[] names = assets.list(ASSETS_DIR);
        if (names == null || names.length == 0 || !store.list().isEmpty()) {
            return 0;
        }
        return copy(assets, ASSETS_DIR, notesDir);
    }

    /**
     * Copies an assets folder into a folder, with its subfolders. Assets can't
     * tell an empty folder from a file: a name listing nothing is a file (the
     * fixtures have no empty folder).
     */
    private static int copy(AssetManager assets, String from, Path to) throws IOException {
        String[] names = assets.list(from);
        if (names == null) {
            return 0;
        }
        Files.createDirectories(to);
        int copied = 0;
        for (String name : names) {
            String asset = from + "/" + name;
            Path file = to.resolve(name);
            String[] children = assets.list(asset);
            if (children != null && children.length > 0) {
                copied += copy(assets, asset, file);
                continue;
            }
            // an unreadable file with that name is left alone, never overwritten
            if (Files.exists(file)) {
                continue;
            }
            try (InputStream in = assets.open(asset)) {
                Files.copy(in, file);
            }
            copied++;
        }
        return copied;
    }
}
