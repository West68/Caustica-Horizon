package dev.comfyfluffy.caustica.rt.entity;

/**
 * VRAM allowance of the ray-traced DH LODs, and the arithmetic of who may use it. Pure state: no Vulkan calls, so
 * the policy is unit tested. {@link RtDhLods} feeds it one heap reading every refresh.
 */
public final class DhLodBudget {
    private static final long MIB = 1L << 20;
    static final long FG_HISTORY = 512 * MIB;
    static final int FG_START_FRAMES = 1200, REFRESH_FRAMES = 60, CONFIRM_FRAMES = 15, HOLD = 600, LONG_HOLD = 1800;

    private long budget;
    private long pendingShrink = -1, growHoldUntil, lastShrink = Long.MIN_VALUE / 2;
    private long fgSince = -1, fgBaseline;

    public DhLodBudget(long initial) { budget = initial; }

    public long budget() { return budget; }

    /**
     * VRAM to keep free for frame generation. DLSS-G allocates its history after it is switched on; whatever the rest
     * of the game has grown by since then is already in the heap usage, so only the remainder is still reserved.
     */
    long frameGenerationReserve(boolean enabled, long otherUsage, long frame) {
        if (!enabled) { fgSince = -1; return 0L; }
        if (fgSince < 0) { fgSince = frame; fgBaseline = otherUsage; }
        if (frame - fgSince >= FG_START_FRAMES) return 0L;
        return Math.clamp(FG_HISTORY - (otherUsage - fgBaseline), 0L, FG_HISTORY);
    }

    /**
     * Follow a new target. A drop counts only when two readings in a row show it (a one-off allocation spike is not
     * pressure) and then takes the milder of the two. Growth waits after a drop, longer when drops keep coming:
     * a budget that saws up and down builds and evicts the outer ring over and over, which is seen as LOD flicker.
     *
     * @return the frame of the next reading
     */
    long refresh(long target, long frame) {
        if (target < budget - 32 * MIB) {
            if (pendingShrink < 0) { pendingShrink = target; return frame + CONFIRM_FRAMES; }
            budget = Math.max(pendingShrink, target);
            pendingShrink = -1;
            growHoldUntil = frame + (frame - lastShrink < 2 * LONG_HOLD ? LONG_HOLD : HOLD);
            lastShrink = frame;
        } else {
            pendingShrink = -1;
            if (frame >= growHoldUntil && target > budget + 64 * MIB) budget = Math.min(target - 32 * MIB, budget + 64 * MIB);
        }
        return frame + REFRESH_FRAMES;
    }

    /** Room new sections may fill. The margin scales: a fixed 96 MiB was over a third of a 256 MiB budget. */
    static long softLimit(long budget) { return budget - Math.min(96 * MIB, budget / 8); }

    /** Below this fill level a section that was once dropped for budget may return: it will not be dropped again soon. */
    static long returnLimit(long budget) { return budget - budget / 4; }
}
