package com.sully_vian.gitkeep.core;

import java.io.IOException;

/**
 * A file that isn't text, so it can't be opened: binary as git sees it (a NUL
 * byte in its first 8000 bytes, e.g. an image), or text in another encoding
 * than UTF-8. Since it's never opened, it's never written either.
 */
public final class NotTextException extends IOException {

    NotTextException(String path) {
        super("not text: " + path);
    }
}
