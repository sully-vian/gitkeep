package com.sully_vian.gitkeep.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class LogPathsTest {

    private static final String DIR = "/data/user/0/com.sully_vian.gitkeep/files/notes";

    @Test
    void hashIsShortAndStable() {
        String hash = LogPaths.hash("work/Doctor appointment.md");
        assertTrue(hash.matches("note [0-9a-f]{8}"), hash);
        assertEquals(hash, LogPaths.hash("work/Doctor appointment.md"));
        assertNotEquals(hash, LogPaths.hash("work/Doctor appointment.txt"));
        // the first bytes of SHA-256("a")
        assertEquals("note ca978112", LogPaths.hash("a"));
    }

    @Test
    void listOfPaths() {
        assertEquals("[]", LogPaths.hash(Arrays.asList()));
        assertEquals("[note ca978112, " + LogPaths.hash("b") + "]", LogPaths.hash(Arrays.asList("a", "b")));
    }

    @Test
    void scrubHashesPathsInTheNotesFolder() {
        String text = "java.nio.file.NoSuchFileException: " + DIR + "/work/Doctor appointment.md\n"
                + "\tat Foo.bar(Foo.java:1)\n";
        assertEquals("java.nio.file.NoSuchFileException: " + LogPaths.hash("work/Doctor appointment.md") + "\n"
                + "\tat Foo.bar(Foo.java:1)\n", LogPaths.scrub(text, DIR));
    }

    @Test
    void scrubSplitsTwoPaths() {
        String text = "FileAlreadyExistsException: " + DIR + "/a.md -> " + DIR + "/work/b.md\r\n";
        assertEquals("FileAlreadyExistsException: " + LogPaths.hash("a.md") + " -> " + LogPaths.hash("work/b.md")
                + "\r\n", LogPaths.scrub(text, DIR));
    }

    @Test
    void scrubNeverLeavesATitle() {
        String text = DIR + "/Secret plan.md: Permission denied";
        String scrubbed = LogPaths.scrub(text, DIR);
        assertFalse(scrubbed.contains("Secret"), scrubbed);
    }

    @Test
    void scrubLeavesOtherTextAlone() {
        String text = "listed 3 notes\nno notes folder yet: " + DIR + "\n/data/other/file.md\n";
        assertEquals(text, LogPaths.scrub(text, DIR));
    }
}
