package com.sully_vian.gitkeep.core;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;

/**
 * A search in the notes: the words typed, each to be found at the start of a
 * word in a note's name or content. Every word is required, in any order.
 * Case-insensitive, accent-sensitive: "gro" finds "Groceries", "ceries"
 * doesn't, and "cafe" doesn't find "café".
 */
public final class Search {

    /** How many characters of context a snippet keeps before the match. */
    static final int BEFORE = 30;

    /**
     * How many characters a snippet keeps after the match, at most: a row shows
     * two lines, and a note may be one huge line (minified JSON).
     */
    static final int AFTER = 200;

    /** Where a word was found in a text: from start, included, to end, excluded. */
    public record Match(int start, int end) {
    }

    /**
     * A line of a note's content around a match, for a search result.
     *
     * @param text  the line, cut before the match, with "…" where it was cut
     * @param start where the match starts in {@code text}
     * @param end   where the match ends in {@code text}
     */
    public record Snippet(String text, int start, int end) {
    }

    private final List<Pattern> words = new ArrayList<>();

    /** @param query the words typed, separated by spaces */
    public Search(String query) {
        for (String word : query.trim().split("\\s+")) {
            if (!word.isEmpty()) {
                // not preceded by a letter or a digit: the start of a word
                words.add(Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(word),
                        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE));
            }
        }
    }

    /** Whether no word was typed: nothing matches. */
    public boolean isEmpty() {
        return words.isEmpty();
    }

    /**
     * Whether every word is in the note's name or content.
     *
     * @param text the note's content; null for a file that isn't text, searched
     *             by name only
     */
    public boolean matches(String name, @Nullable String text) {
        if (words.isEmpty()) {
            return false;
        }
        for (Pattern word : words) {
            if (!word.matcher(name).find() && (text == null || !word.matcher(text).find())) {
                return false;
            }
        }
        return true;
    }

    /** The first place in the text where any of the words is, or null. */
    public @Nullable Match firstIn(String text) {
        Match first = null;
        for (Pattern word : words) {
            Matcher matcher = word.matcher(text);
            if (matcher.find() && (first == null || matcher.start() < first.start())) {
                first = new Match(matcher.start(), matcher.end());
            }
        }
        return first;
    }

    /**
     * The line of the text holding the match, from a few words before it: cut
     * at a space, at most {@link #BEFORE} characters before the match, and at
     * most {@link #AFTER} characters after it.
     */
    public static Snippet snippet(String text, Match match) {
        int lineStart = text.lastIndexOf('\n', match.start() - 1) + 1;
        int lineEnd = text.indexOf('\n', match.end());
        if (lineEnd == -1) {
            lineEnd = text.length();
        }
        lineEnd = Math.min(lineEnd, match.end() + AFTER);
        int from = lineStart;
        if (match.start() - lineStart > BEFORE) {
            int space = text.indexOf(' ', match.start() - BEFORE);
            from = space == -1 || space >= match.start() ? match.start() : space + 1;
        }
        String prefix = from > lineStart ? "…" : "";
        String line = prefix + text.substring(from, lineEnd);
        int start = prefix.length() + match.start() - from;
        return new Snippet(line, start, start + match.end() - match.start());
    }
}
