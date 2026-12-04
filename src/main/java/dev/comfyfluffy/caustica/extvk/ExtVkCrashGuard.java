package dev.comfyfluffy.caustica.extvk;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * A driver crash takes the whole game down before Java can react. The guard file exists only while the risky
 * part (start-up and the first frames) runs; finding it at the next launch means that part never finished.
 */
final class ExtVkCrashGuard {
    private static final String FILE = "caustica-extvk.crashguard";
    private final Path file;
    private boolean armed;

    ExtVkCrashGuard(Path gameDir) {
        file = gameDir.resolve("config").resolve(FILE);
    }

    /** The stage the previous launch died in, or null when it ended normally. */
    String previousCrash() {
        try {
            return Files.isRegularFile(file) ? Files.readString(file, StandardCharsets.UTF_8).trim() : null;
        } catch (IOException e) {
            return "unknown";
        }
    }

    /** Returns false when the guard cannot be written; the caller must then not start at all. */
    boolean arm(String stage) {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, stage, StandardCharsets.UTF_8);
            armed = true;
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    void update(String stage) {
        if (armed) {
            arm(stage);
        }
    }

    void disarm() {
        if (!armed) {
            return;
        }
        armed = false;
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // Worst case the feature stays off until the file is removed by hand.
        }
    }
}
