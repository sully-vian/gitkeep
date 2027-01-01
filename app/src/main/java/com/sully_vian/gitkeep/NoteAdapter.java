package com.sully_vian.gitkeep;

import java.time.Instant;
import java.util.function.Consumer;

import org.jspecify.annotations.Nullable;

import com.sully_vian.gitkeep.core.Note;
import com.sully_vian.gitkeep.core.Search;

import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.format.DateUtils;
import android.text.style.StyleSpan;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.core.view.ViewCompat;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;

/**
 * Rows of the note list: each note's name, in a search the content around the
 * match, then its tag and when it was last edited. {@link #submitList} compares
 * the new list with the old one, so that
 * only the changed rows are redrawn.
 */
final class NoteAdapter extends ListAdapter<NoteRow, NoteAdapter.Row> {

    private final Consumer<String> onClick;
    private final @Nullable Consumer<String> onDelete;

    /**
     * @param onClick  called with the tapped note's path
     * @param onDelete called with the path of the note to delete, when chosen from
     *                 a screen reader's actions (swiping is hard to do with one);
     *                 null for rows that can't be deleted
     */
    NoteAdapter(Consumer<String> onClick, @Nullable Consumer<String> onDelete) {
        super(new DiffUtil.ItemCallback<NoteRow>() {
            @Override
            public boolean areItemsTheSame(@NonNull NoteRow a, @NonNull NoteRow b) {
                // the path is the note's identity
                return a.path().equals(b.path());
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
        Consumer<String> delete = onDelete;
        if (delete != null) {
            ViewCompat.addAccessibilityAction(view, parent.getContext().getString(R.string.delete),
                    (v, arguments) -> {
                        withNote(row, delete);
                        return true;
                    });
        }
        return row;
    }

    /**
     * Calls the action with the note the row shows now: rows are reused for other
     * notes.
     */
    private void withNote(Row row, Consumer<String> action) {
        int position = row.getBindingAdapterPosition();
        if (position != RecyclerView.NO_POSITION) {
            action.accept(getItem(position).path());
        }
    }

    String pathAt(int position) {
        return getItem(position).path();
    }

    @Override
    public void onBindViewHolder(@NonNull Row row, int position) {
        NoteRow item = getItem(position);
        String path = item.path();
        row.name.setText(Note.name(path));

        Search.Snippet snippet = item.snippet();
        if (snippet != null) {
            SpannableString text = new SpannableString(snippet.text());
            text.setSpan(new StyleSpan(Typeface.BOLD), snippet.start(), snippet.end(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            row.snippet.setText(text);
            row.snippet.setVisibility(View.VISIBLE);
        } else {
            row.snippet.setVisibility(View.GONE);
        }

        Instant edited = item.edited();
        if (edited != null) {
            CharSequence lastEdited = DateUtils.getRelativeTimeSpanString(edited.toEpochMilli(),
                    System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS);
            row.lastEdited.setText(lastEdited);
            row.lastEdited.setVisibility(View.VISIBLE);
        } else {
            row.lastEdited.setVisibility(View.GONE);
        }

        String tag = Note.tag(path);
        if (!tag.isEmpty()) {
            int bgColor = NoteColor.background(tag);
            int textColor = NoteColor.text(tag);
            row.tag.setText(tag);
            row.tag.setBackgroundTintList(ColorStateList.valueOf(bgColor));
            row.tag.setTextColor(textColor);
            row.tag.setVisibility(View.VISIBLE);
        } else {
            row.tag.setVisibility(View.GONE);
        }
    }

    static final class Row extends RecyclerView.ViewHolder {
        final TextView name;
        final TextView snippet;
        final TextView lastEdited;
        final TextView tag;

        Row(View view) {
            super(view);
            name = view.findViewById(R.id.name);
            snippet = view.findViewById(R.id.snippet);
            lastEdited = view.findViewById(R.id.last_edited);
            tag = view.findViewById(R.id.tag);
        }
    }
}
