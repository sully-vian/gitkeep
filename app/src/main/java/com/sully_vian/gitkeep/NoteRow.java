package com.sully_vian.gitkeep;

import java.time.Instant;

import org.jspecify.annotations.Nullable;

import com.sully_vian.gitkeep.core.Search;

/**
 * One row of the note list: a note's path, and when it was last edited
 * according to git. A record, so that the list redraws a row when either
 * changes. The note's content isn't read for the list, only for a search.
 *
 * @param path    the note's path, e.g. "work/Standup.md"
 * @param edited  the time of the last commit that changed the note; null when
 *                it was never committed, or in a search, which shows no date
 * @param snippet in a search, the content around the first match; null outside
 *                a search, or when only the name matches
 */
record NoteRow(String path, @Nullable Instant edited, Search.@Nullable Snippet snippet) {
}
