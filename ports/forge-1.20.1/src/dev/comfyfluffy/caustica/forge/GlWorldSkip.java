package dev.comfyfluffy.caustica.forge;

import java.util.Locale;

/**
 * Which of the game's own OpenGL world stages may be left undrawn while the ray tracer supplies the picture.
 *
 * <p>The game's world is covered by the traced picture: what OpenGL still contributes is decided by
 * {@link GlFallback}, whose mask only keeps GL colour where GL geometry is nearer than the traced surface by a
 * clear margin (3 % + 0.15 blocks, within 96 blocks). Terrain and Distant Horizons are already skipped because
 * the tracer has them; entity, block entity, particle and translucent stages are still drawn and are therefore
 * the remaining GPU cost.
 *
 * <p>Empty by default: nothing is skipped until a stage has been shown to cost time and to change nothing. Values
 * are the stage names of {@link GlWorldTimer#STAGES}. Only batches drawn through {@code BufferUploader} (the
 * game's and mods' immediate-mode geometry) can be affected; chunk terrain goes through vertex buffers instead.
 */
final class GlWorldSkip {
    private static volatile String[] stages = new String[0];
    private static volatile String text = "off";

    private GlWorldSkip() {
    }

    /** Replaces the skip set from the {@code gl-skip} line of {@code caustica-extvk.properties}. */
    static void set(String value) {
        if (value == null || value.isBlank() || value.equalsIgnoreCase("off") || value.equalsIgnoreCase("none")) {
            stages = new String[0];
            text = "off";
            return;
        }
        String[] parts = value.split(",");
        String[] names = new String[parts.length];
        int n = 0;
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            String name = part.trim();
            if (name.isEmpty()) {
                continue;
            }
            boolean known = false;
            for (String stage : GlWorldTimer.STAGES) {
                if (stage.equalsIgnoreCase(name)) {
                    known = true;
                    break;
                }
            }
            if (!known) {
                continue; // an unknown stage name is ignored rather than guessed at
            }
            names[n++] = name.toLowerCase(Locale.ROOT);
            if (n > 1) {
                sb.append(',');
            }
            sb.append(name.toLowerCase(Locale.ROOT));
        }
        String[] kept = new String[n];
        System.arraycopy(names, 0, kept, 0, n);
        stages = kept;
        text = n == 0 ? "off" : sb.toString();
    }

    static String text() {
        return text;
    }

    /** True when this stage's immediate-mode batches can stay undrawn under ray tracing. */
    static boolean skips(String stageName) {
        String[] current = stages;
        if (current.length == 0 || stageName == null) {
            return false;
        }
        String name = stageName.toLowerCase(Locale.ROOT);
        for (String stage : current) {
            if (stage.equals(name)) {
                return true;
            }
        }
        return false;
    }
}
