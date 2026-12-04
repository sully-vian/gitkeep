package com.sully_vian.gitkeep;

import java.time.Instant;

import org.jspecify.annotations.Nullable;

/**
 * One row of the note list: a note's path, and when it was last edited
 * according to git. A record, so that the list redraws a row when either
 * changes. The note's content isn't read for the list.
 *
 * @param path   the note's path, e.g. "work/Standup.md"
 * @param edited the time of the last commit that changed the note; null when it
 *               was never committed
 */
record NoteRow(String path, @Nullable Instant edited) {
}
