package com.sully_vian.gitkeep.core;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Checks that the tests can reach the shared fixtures/ folder, and that it
 * still
 * holds the kinds of files the other tests rely on.
 */
class FixturesTest {

    @Test
    void fixturesFolderHoldsEveryKindOfNote() throws IOException {
        Path dir = TestFiles.fixturesDir();
        assertTrue(Files.isDirectory(dir), "missing fixtures folder: " + dir);

        List<String> paths = TestFiles.fixturePaths();
        // at the root, in a folder, in nested folders
        assertTrue(paths.stream().anyMatch(path -> !path.contains("/")), "no note at the root");
        assertTrue(paths.stream().anyMatch(path -> path.chars().filter(c -> c == '/').count() >= 2),
                "no note in nested folders");
        // without an extension, a binary file
        assertTrue(paths.stream().anyMatch(path -> !new Note(path).name().contains(".")), "no name without extension");
        assertTrue(paths.contains("photos/pixel.png"), "no binary file");
    }
}
