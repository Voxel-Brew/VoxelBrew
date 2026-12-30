package dev.voxelbrew.slicer.internal;

import java.io.IOException;
import java.nio.file.*;
import java.util.Comparator;
import java.util.List;

public final class SlicerScratch implements AutoCloseable {
    private final Path directory;

    private static void remove(Path path) throws IOException {
        // A Windows slicer helper can briefly retain its working directory after CLI exit.
        for (int attempt = 0; ; attempt++) {
            try {
                Files.deleteIfExists(path);
                return;
            } catch (FileSystemException locked) {
                if (attempt >= 10) throw locked;
                try {
                    Thread.sleep(100);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw locked;
                }
            }
        }
    }

    public SlicerScratch(String prefix) throws IOException {
        directory = Files.createTempDirectory(prefix);
    }

    public Path directory() {
        return directory;
    }

    @Override
    public void close() throws IOException {
        List<Path> paths;
        try (var walk = Files.walk(directory)) {
            paths = walk.sorted(Comparator.reverseOrder()).toList();
        }
        for (var path : paths) remove(path);
    }
}
