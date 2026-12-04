package dev.comfyfluffy.caustica.extvk;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.function.Consumer;

/**
 * Dedicated log for the external Vulkan path ({@code logs/caustica-extvk.log}). Every line is flushed, because
 * the interesting failures are native crashes that never reach Java. Paths and full GPU identifiers are never
 * written, so the file can be shared as is.
 *
 * <p>This package must stay free of Minecraft classes and of language features newer than Java 17: it is the
 * part that is shared with ports to older game versions.
 */
public final class ExtVkLog {
    private static final int KEPT_LOGS = 5;
    private final Writer out;
    private final Consumer<String> mirror;
    private volatile String stage = "none";

    private ExtVkLog(Writer out, Consumer<String> mirror) {
        this.out = out;
        this.mirror = mirror;
    }

    /** {@code mirror} receives only stage changes and failures, so the normal game log stays readable. */
    public static ExtVkLog open(Path gameDir, Consumer<String> mirror) {
        Writer writer = null;
        try {
            Path dir = gameDir.resolve("logs");
            Files.createDirectories(dir);
            Path file = dir.resolve("caustica-extvk.log");
            // Keep several sessions: after a crash the game is often started again before anyone looks.
            for (int i = KEPT_LOGS - 1; i >= 0; i--) {
                Path from = i == 0 ? file : dir.resolve("caustica-extvk.prev" + i + ".log");
                if (Files.exists(from)) {
                    Files.move(from, dir.resolve("caustica-extvk.prev" + (i + 1) + ".log"), StandardCopyOption.REPLACE_EXISTING);
                }
            }
            writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            mirror.accept("external Vulkan log file unavailable: " + e.getClass().getSimpleName());
        }
        return new ExtVkLog(writer, mirror);
    }

    public synchronized void info(String message) {
        if (out == null) {
            return;
        }
        try {
            out.write("[" + LocalTime.now().truncatedTo(ChronoUnit.MILLIS) + "] [" + stage + "] " + message + "\n");
            out.flush();
        } catch (IOException ignored) {
            // Logging must never affect rendering.
        }
    }

    public void stage(String name) {
        stage = name;
        info("--- stage: " + name);
    }

    public String stage() {
        return stage;
    }

    public void warn(String message) {
        info("WARN " + message);
        mirror.accept("[external Vulkan] " + message);
    }

    public void milestone(String message) {
        info("OK " + message);
        mirror.accept("[external Vulkan] " + message);
    }

    /** A problem in one module; the rest keeps running. */
    public void error(String message, Throwable error) {
        info("ERROR " + message + (error == null ? "" : "\n" + trace(error)));
        mirror.accept("[external Vulkan] " + message + (error == null ? "" : " (" + error + ")"));
    }

    private static String trace(Throwable error) {
        StringWriter out = new StringWriter();
        error.printStackTrace(new PrintWriter(out));
        return out.toString();
    }

    public void failure(String message, Throwable error) {
        info("FAILED " + message + (error == null ? "" : "\n" + trace(error)));
        mirror.accept("[external Vulkan] disabled at stage '" + stage + "': " + message
                + (error == null ? "" : " (" + error + ")") + " - see logs/caustica-extvk.log");
    }

    public synchronized void close() {
        if (out == null) {
            return;
        }
        try {
            out.close();
        } catch (IOException ignored) {
            // Nothing useful can be done while closing.
        }
    }
}
