package dev.comfyfluffy.caustica.rt.pipeline;

/** See {@link dev.comfyfluffy.caustica.streamline.StreamlineRuntime}. */
public final class RtStreamlineRr {
    public static final RtStreamlineRr INSTANCE = new RtStreamlineRr();

    private RtStreamlineRr() {
    }

    public boolean isReady() {
        return false;
    }

    public int[] queryOptimalRenderSize(int width, int height) {
        return null;
    }

    public boolean ensureFeature(long cmd, int renderWidth, int renderHeight, int displayWidth, int displayHeight) {
        return false;
    }

    public boolean evaluate(Object... inputs) {
        return false;
    }

    public void requestHistoryReset() {
    }

    public void requestResourceRecreate() {
    }

    public void resetFailureLatch() {
    }

    public void destroy() {
    }
}
