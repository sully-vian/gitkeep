package com.sully_vian.gitkeep;

import android.graphics.Color;

/**
 * A tag's badge colors: the background from its name's hash then black or
 * white text whichever contrasts more.
 */
final class NoteColor {

    private NoteColor() {
    }

    static int background(String tag) {
        return 0xFF000000 | (tag.hashCode() & 0xFFFFFF);
    }

    static int text(String tag) {
        int bgColor = background(tag);
        double luminance = 0.299 * Color.red(bgColor)
                + 0.587 * Color.green(bgColor)
                + 0.114 * Color.blue(bgColor);
        return luminance > 128 ? Color.BLACK : Color.WHITE;
    }
}
