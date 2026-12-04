package com.sully_vian.gitkeep.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/** File helpers shared by the tests. */
final class TestFiles {

    private TestFiles() {
    }

    /** The top-level fixtures/ folder, given by Gradle (core/build.gradle). */
    static Path fixturesDir() {
        String dir = System.getProperty("fixtures.dir");
        if (dir == null) {
            throw new IllegalStateException("fixtures.dir isn't set: run the tests with Gradle (make test)");
        }
        return Path.of(dir);
    }

    /**
     * Every file of the fixtures, at any depth, by path with "/", sorted as the
     * note list is.
     */
    static List<String> fixturePaths() throws IOException {
        Path dir = fixturesDir();
        try (Stream<Path> files = Files.walk(dir)) {
            return files.filter(Files::isRegularFile)
                    .map(file -> dir.relativize(file).toString().replace('\\', '/'))
                    .sorted()
                    .toList();
        }
    }

    /** The file name of a path listed from a folder, which always has one. */
    static String name(Path file) {
        return Objects.requireNonNull(file.getFileName(), "no file name: " + file).toString();
    }
}
