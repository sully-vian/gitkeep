package com.sully_vian.gitkeep.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class NoteTest {

    // --- name and tag

    @Test
    void nameAndTagAtTheRoot() {
        Note note = new Note("Groceries.md");
        assertEquals("Groceries.md", note.name());
        assertEquals("", note.tag());
    }

    @Test
    void tagIsTheWholeFolderPath() {
        Note note = new Note("work/meetings/Standup");
        assertEquals("Standup", note.name());
        assertEquals("work/meetings", note.tag());
    }

    @Test
    void withContentKeepsReadOnly() {
        assertTrue(new Note("a", "x", true).withContent("y").readOnly());
        assertFalse(new Note("a").readOnly());
    }

    @Test
    void pathFromTagAndName() {
        assertEquals("a.md", Note.path("", "a.md"));
        assertEquals("work/meetings/a.md", Note.path("work/meetings", "a.md"));
        Note note = new Note("work/meetings/a.md");
        assertEquals(note.path(), Note.path(note.tag(), note.name()));
    }

    // --- newestEditFirst

    private static final Instant T = Instant.parse("2026-11-20T10:00:00Z");

    private static List<String> sorted(Map<String, Instant> edits, String... paths) {
        List<Note> notes = new ArrayList<>();
        for (String path : paths) {
            notes.add(new Note(path));
        }
        notes.sort(Note.newestEditFirst(edits));
        return notes.stream().map(Note::path).toList();
    }

    @Test
    void lastEditedFirst() {
        Map<String, Instant> edits = Map.of("a", T, "b", T.plusSeconds(60), "work/c", T.minusSeconds(60));
        assertEquals(List.of("b", "a", "work/c"), sorted(edits, "a", "work/c", "b"));
    }

    @Test
    void neverCommittedOnTopByPath() {
        Map<String, Instant> edits = Map.of("a", T.plusSeconds(3600));
        assertEquals(List.of("20261120-100000", "z", "a"), sorted(edits, "a", "z", "20261120-100000"));
    }

    @Test
    void sameEditTimeByPath() {
        Map<String, Instant> edits = Map.of("b", T, "a", T, "work/a", T);
        assertEquals(List.of("a", "b", "work/a"), sorted(edits, "work/a", "b", "a"));
    }
}
