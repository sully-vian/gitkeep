package com.sully_vian.gitkeep.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.util.Arrays;
import java.util.List;
import org.eclipse.jgit.api.errors.CheckoutConflictException;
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

    @Test
    void scrubEveryFormOfTheFolder() {
        String other = "/data/data/com.sully_vian.gitkeep/files/notes";
        String text = DIR + "/a.md\n" + other + "/Secret.md\n";
        String scrubbed = LogPaths.scrub(text, List.of(DIR, other));
        assertEquals(LogPaths.hash("a.md") + "\n" + LogPaths.hash("Secret.md") + "\n", scrubbed);
    }

    @Test
    void traceHashesPathsInMessages() {
        IOException error = new NoSuchFileException(DIR + "/work/Doctor appointment.md");
        String trace = LogPaths.trace(error, List.of(DIR));
        assertFalse(trace.contains("Doctor"), trace);
        assertTrue(trace.startsWith("java.nio.file.NoSuchFileException: "
                + LogPaths.hash("work/Doctor appointment.md")), trace);
        // the stack stays
        assertTrue(trace.contains("\tat "), trace);
    }

    @Test
    void traceHidesJgitMessages() {
        Exception jgit = new CheckoutConflictException(List.of("work/Doctor appointment.md"),
                new org.eclipse.jgit.errors.CheckoutConflictException("work/Doctor appointment.md"));
        RuntimeException wrapped = new RuntimeException("sync failed", jgit);
        wrapped.addSuppressed(new org.eclipse.jgit.errors.CheckoutConflictException("Secret plan.md"));
        String trace = LogPaths.trace(wrapped, List.of(DIR));
        assertFalse(trace.contains("Doctor"), trace);
        assertFalse(trace.contains("Secret"), trace);
        assertTrue(trace.contains("java.lang.RuntimeException: sync failed"), trace);
        assertTrue(trace.contains("CheckoutConflictException: " + LogPaths.HIDDEN), trace);
    }

    @Test
    void arrowInANameStaysInTheHash() {
        String text = "NoSuchFileException: " + DIR + "/Move A -> B.md\n";
        assertEquals("NoSuchFileException: " + LogPaths.hash("Move A -> B.md") + "\n", LogPaths.scrub(text, DIR));
    }

    @Test
    void arrowBetweenTwoPathsSplitsThem() {
        String text = DIR + "/Move A -> B.md -> " + DIR + "/x -> y.md";
        assertEquals(LogPaths.hash("Move A -> B.md") + " -> " + LogPaths.hash("x -> y.md"),
                LogPaths.scrub(text, DIR));
    }

    @Test
    void carriageReturnEndsAPath() {
        String text = DIR + "/a.md\rnext";
        assertEquals(LogPaths.hash("a.md") + "\rnext", LogPaths.scrub(text, DIR));
    }

    @Test
    void patternFollowsTheFolders() {
        // the pattern is kept between calls: another folder list must not reuse it
        assertEquals(LogPaths.hash("a.md"), LogPaths.scrub("/one/a.md", "/one"));
        assertEquals(LogPaths.hash("a.md"), LogPaths.scrub("/one/a.md", "/one"));
        assertEquals("/one/a.md", LogPaths.scrub("/one/a.md", "/two"));
        assertEquals(LogPaths.hash("b.md"), LogPaths.scrub("/two/b.md", "/two"));
        assertEquals(LogPaths.hash("a.md"), LogPaths.scrub("/one/a.md", Arrays.asList("/one", "/two")));
    }
}
