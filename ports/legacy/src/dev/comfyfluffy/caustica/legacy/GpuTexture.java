package dev.comfyfluffy.caustica.legacy;

import java.util.function.BooleanSupplier;

/** One OpenGL texture of the game. A texture that is loaded again gets a new object, even with the same number. */
public final class GpuTexture {
    final int glId;
    final int width;
    final int height;
    final int mips;
    private final String label;
    private final BooleanSupplier gone;
    private boolean closed;

    GpuTexture(String label, int glId, int width, int height, int mips, BooleanSupplier gone) {
        this.label = label;
        this.glId = glId;
        this.width = width;
        this.height = height;
        this.mips = mips;
        this.gone = gone;
    }

    void close() {
        closed = true;
    }

    /** Replaced by a newer object, or the game deleted the texture. */
    public boolean isClosed() {
        return closed || gone.getAsBoolean();
    }

    public String label() {
        return label;
    }

    public int glId() {
        return glId;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public int mips() {
        return mips;
    }
}
