package dev.comfyfluffy.caustica.rt.terrain;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SpriteAlphaTest {
    @Test void strayAlphaDoesNotMakeAPlantTranslucent() {
        assertTrue(SpriteAlpha.cutout(new int[]{0, 2, 0, 255, 255, 3, 252}));
    }

    @Test void realTranslucencyAndOpaqueSpritesAreNotCutouts() {
        assertFalse(SpriteAlpha.cutout(new int[]{0, 0, 128, 255})); // soft edge / stained glass
        assertFalse(SpriteAlpha.cutout(new int[]{160, 160, 160}));  // ice
        assertFalse(SpriteAlpha.cutout(new int[]{0, 4, 255}));
        assertFalse(SpriteAlpha.cutout(new int[]{255, 254, 255}));  // no hole
    }
}
