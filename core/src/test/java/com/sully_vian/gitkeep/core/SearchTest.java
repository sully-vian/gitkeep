package com.sully_vian.gitkeep.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Objects;

import org.junit.jupiter.api.Test;

class SearchTest {

    @Test
    void matchesTheStartOfAWord() {
        Search search = new Search("gro");
        assertTrue(search.matches("a.md", "Buy groceries"));
        assertTrue(search.matches("a.md", "(groceries)"));
        assertTrue(search.matches("a.md", "list:groceries"));
        assertFalse(new Search("ceries").matches("a.md", "Buy groceries"));
        assertFalse(new Search("ro").matches("a.md", "Buy groceries"));
    }

    @Test
    void caseInsensitive() {
        assertTrue(new Search("GRO").matches("a.md", "groceries"));
        assertTrue(new Search("été").matches("a.md", "ÉTÉ 2026"));
    }

    @Test
    void accentSensitive() {
        assertFalse(new Search("cafe").matches("a.md", "Un café"));
        assertFalse(new Search("café").matches("a.md", "A cafe"));
        assertTrue(new Search("caf").matches("a.md", "Un café"));
    }

    @Test
    void everyWordIsRequiredInAnyOrder() {
        Search search = new Search("list gro");
        assertTrue(search.matches("a.md", "Grocery list"));
        assertFalse(search.matches("a.md", "Grocery"));
        // one word in the name, the other in the content
        assertTrue(search.matches("Grocery.md", "the list"));
    }

    @Test
    void nameIsSearchedWithItsExtension() {
        assertTrue(new Search("md").matches("Standup.md", ""));
        assertTrue(new Search("stand").matches("Standup.md", ""));
    }

    @Test
    void fileThatIsntTextIsSearchedByName() {
        assertTrue(new Search("pix").matches("pixel.png", null));
        assertFalse(new Search("png pixel image").matches("pixel.png", null));
    }

    @Test
    void nothingTypedMatchesNothing() {
        assertTrue(new Search("  ").isEmpty());
        assertFalse(new Search("").matches("a.md", "anything"));
        assertFalse(new Search(" a ").isEmpty());
    }

    @Test
    void wordsAreTakenAsTheyAre() {
        // not regular expressions
        assertFalse(new Search(".*").matches("a.md", "anything"));
        assertTrue(new Search("c++").matches("a.md", "c++ notes"));
    }

    @Test
    void firstMatchOfAnyWord() {
        Search search = new Search("list gro");
        assertEquals(new Search.Match(4, 7), search.firstIn("The groceries list"));
        assertNull(search.firstIn("nothing here"));
    }

    @Test
    void snippetIsTheMatchsLine() {
        String text = "Title\nBuy groceries today\nlast line";
        Search.Match match = Objects.requireNonNull(new Search("gro").firstIn(text));
        Search.Snippet snippet = Search.snippet(text, match);
        assertEquals("Buy groceries today", snippet.text());
        assertEquals("gro", snippet.text().substring(snippet.start(), snippet.end()));
    }

    @Test
    void snippetIsCutAtASpaceBeforeALateMatch() {
        String text = "one two three four five six seven eight nine ten groceries and more";
        Search.Match match = Objects.requireNonNull(new Search("gro").firstIn(text));
        Search.Snippet snippet = Search.snippet(text, match);
        assertTrue(snippet.text().startsWith("…"), snippet.text());
        assertTrue(snippet.text().endsWith("groceries and more"), snippet.text());
        assertTrue(snippet.start() <= Search.BEFORE + 1, snippet.text());
        assertEquals("gro", snippet.text().substring(snippet.start(), snippet.end()));
    }

    @Test
    void snippetOfAWordWithoutSpacesBefore() {
        String text = "x".repeat(50) + " " + "y".repeat(40) + "-groceries";
        Search.Match match = Objects.requireNonNull(new Search("gro").firstIn(text));
        Search.Snippet snippet = Search.snippet(text, match);
        assertEquals("…groceries", snippet.text());
        assertEquals(1, snippet.start());
    }

    @Test
    void snippetOfAHugeLineIsCutAfterTheMatch() {
        String text = "start groceries " + "x".repeat(1_000_000);
        Search.Match match = Objects.requireNonNull(new Search("gro").firstIn(text));
        Search.Snippet snippet = Search.snippet(text, match);
        assertEquals(match.end() + Search.AFTER, snippet.text().length());
        assertEquals("gro", snippet.text().substring(snippet.start(), snippet.end()));
    }

    @Test
    void snippetOfTheFirstAndLastLines() {
        Search search = new Search("a");
        assertEquals("a b", Search.snippet("a b\nc", Objects.requireNonNull(search.firstIn("a b\nc"))).text());
        assertEquals("c a", Search.snippet("b\nc a", Objects.requireNonNull(search.firstIn("b\nc a"))).text());
    }
}
