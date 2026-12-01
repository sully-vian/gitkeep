package com.sully_vian.gitkeep;

import android.text.format.DateUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.core.view.ViewCompat;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;
import com.sully_vian.gitkeep.core.Note;
import java.time.Instant;
import java.util.function.Consumer;

/**
 * Rows of the note list: each note's name, then its tag and when it was last
 * edited. {@link #submitList} compares the new list with the old one, so that
 * only the changed rows are redrawn.
 */
final class NoteAdapter extends ListAdapter<NoteRow, NoteAdapter.Row> {

    private final Consumer<Note> onClick;
    private final Consumer<Note> onDelete;

    /**
     * @param onClick  called with the tapped note
     * @param onDelete called with the note to delete, when chosen from a screen
     *                 reader's actions (swiping is hard to do with one)
     */
    NoteAdapter(Consumer<Note> onClick, Consumer<Note> onDelete) {
        super(new DiffUtil.ItemCallback<NoteRow>() {
            @Override
            public boolean areItemsTheSame(@NonNull NoteRow a, @NonNull NoteRow b) {
                // the path is the note's identity
                return a.note().path().equals(b.note().path());
            }

            @Override
            public boolean areContentsTheSame(@NonNull NoteRow a, @NonNull NoteRow b) {
                return a.equals(b);
            }
        });
        this.onClick = onClick;
        this.onDelete = onDelete;
    }

    @NonNull
    @Override
    public Row onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_note, parent, false);
        Row row = new Row(view);
        view.setOnClickListener(v -> withNote(row, onClick));
        ViewCompat.addAccessibilityAction(view, parent.getContext().getString(R.string.delete),
                (v, arguments) -> {
                    withNote(row, onDelete);
                    return true;
                });
        return row;
    }

    /** Calls the action with the note the row shows now: rows are reused for other notes. */
    private void withNote(Row row, Consumer<Note> action) {
        int position = row.getBindingAdapterPosition();
        if (position != RecyclerView.NO_POSITION) {
            action.accept(getItem(position).note());
        }
    }

    Note noteAt(int position) {
        return getItem(position).note();
    }

    @Override
    public void onBindViewHolder(@NonNull Row row, int position) {
        NoteRow item = getItem(position);
        Note note = item.note();
        row.name.setText(note.name());
        String tag = note.tag();
        Instant edited = item.edited();
        // "5 minutes ago", "Yesterday", "12 Nov"
        CharSequence when = edited == null ? null
                : DateUtils.getRelativeTimeSpanString(edited.toEpochMilli(),
                        System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS);
        CharSequence details;
        if (when == null) {
            details = tag;
        } else if (tag.isEmpty()) {
            details = when;
        } else {
            details = row.details.getContext().getString(R.string.row_tag_and_edit, tag, when);
        }
        row.details.setText(details);
        row.details.setVisibility(details.length() == 0 ? View.GONE : View.VISIBLE);
    }

    static final class Row extends RecyclerView.ViewHolder {
        final TextView name;
        final TextView details;

        Row(View view) {
            super(view);
            name = view.findViewById(R.id.name);
            details = view.findViewById(R.id.details);
        }
    }
}
