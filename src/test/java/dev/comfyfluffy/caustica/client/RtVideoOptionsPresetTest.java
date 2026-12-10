package dev.comfyfluffy.caustica.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.comfyfluffy.caustica.CausticaConfig;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** Regression test: applying the ITRP Select preset must not double-convert radian-backed settings. */
class RtVideoOptionsPresetTest {

    @Test
    void itrpSelectPreservesDefaultSunAngularRadiusInRadians() throws Exception {
        Path configPath = CausticaConfig.configPath();
        boolean existed = Files.exists(configPath);
        byte[] previousBytes = existed ? Files.readAllBytes(configPath) : null;
        if (configPath.getParent() != null) {
            Files.createDirectories(configPath.getParent());
        }
        float expectedRad = (float) Math.toRadians(0.6);
        try {
            CausticaConfig.Rt.Composite.SUN_ANGULAR_RADIUS.set(2.0f);
            RtVideoOptions.applyVisualPreset("itrp_select");

            assertEquals(expectedRad, CausticaConfig.Rt.Composite.SUN_ANGULAR_RADIUS.value(), 1.0e-6f);
            assertTrue(RtVideoOptions.matchesItrpSelect());
            assertEquals("itrp_select", RtVideoOptions.visualPresetName());
            String savedToml = Files.readString(configPath);
            assertTrue(savedToml.contains("sun-angular-radius-deg = 0.6"),
                    "Expected saved TOML to preserve 0.6 degrees");

            CausticaConfig.Rt.Composite.SUN_ANGULAR_RADIUS.set(2.0f);
            assertFalse(RtVideoOptions.matchesItrpSelect());
        } finally {
            CausticaConfig.Rt.Composite.SUN_ANGULAR_RADIUS.set(null);
            RtVideoOptions.applyVisualPreset("original");
            if (existed) {
                Files.write(configPath, previousBytes);
            } else {
                Files.deleteIfExists(configPath);
            }
        }
    }
}
