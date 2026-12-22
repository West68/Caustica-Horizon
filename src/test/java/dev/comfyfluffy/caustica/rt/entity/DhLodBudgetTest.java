package dev.comfyfluffy.caustica.rt.entity;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DhLodBudgetTest {
    private static final long MIB = 1L << 20;

    @Test void oneSpikeDoesNotShrinkTheBudget() {
        var b = new DhLodBudget(768 * MIB);
        assertEquals(DhLodBudget.CONFIRM_FRAMES, b.refresh(256 * MIB, 0));
        assertEquals(768 * MIB, b.budget());
        b.refresh(768 * MIB, 15);
        assertEquals(768 * MIB, b.budget());
        b.refresh(256 * MIB, 75); // a later, separate spike starts over
        assertEquals(768 * MIB, b.budget());
    }

    @Test void lastingPressureShrinksThenRecoversSoonerThanBefore() {
        var b = new DhLodBudget(768 * MIB);
        b.refresh(512 * MIB, 0);
        b.refresh(600 * MIB, 15);
        assertEquals(600 * MIB, b.budget());
        b.refresh(1024 * MIB, 500);
        assertEquals(600 * MIB, b.budget());
        b.refresh(1024 * MIB, 615);
        assertEquals(664 * MIB, b.budget());
    }

    @Test void repeatedDropsHoldLonger() {
        var b = new DhLodBudget(768 * MIB);
        b.refresh(600 * MIB, 0); b.refresh(600 * MIB, 15);
        b.refresh(512 * MIB, 700); b.refresh(512 * MIB, 715);
        b.refresh(1024 * MIB, 1400);
        assertEquals(512 * MIB, b.budget());
        b.refresh(1024 * MIB, 2515);
        assertEquals(576 * MIB, b.budget());
    }

    @Test void frameGenerationHistoryIsNotReservedTwice() {
        var b = new DhLodBudget(768 * MIB);
        assertEquals(512 * MIB, b.frameGenerationReserve(true, 4000 * MIB, 0));
        assertEquals(212 * MIB, b.frameGenerationReserve(true, 4300 * MIB, 60));
        assertEquals(0, b.frameGenerationReserve(true, 4900 * MIB, 120));
        assertEquals(512 * MIB, b.frameGenerationReserve(true, 3900 * MIB, 180));
        assertEquals(0, b.frameGenerationReserve(true, 4000 * MIB, 1200));
        assertEquals(0, b.frameGenerationReserve(false, 4000 * MIB, 1300));
        assertEquals(512 * MIB, b.frameGenerationReserve(true, 4000 * MIB, 1400));
    }

    @Test void marginsScaleWithTheBudget() {
        assertEquals(224 * MIB, DhLodBudget.softLimit(256 * MIB));
        assertEquals(1952 * MIB, DhLodBudget.softLimit(2048 * MIB));
        for (long b = 256; b <= 4096; b += 64) assertTrue(DhLodBudget.returnLimit(b * MIB) < DhLodBudget.softLimit(b * MIB));
    }
}
