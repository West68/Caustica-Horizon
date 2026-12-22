package dev.comfyfluffy.caustica.rt;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Ray origins offset along a normal-mapped normal step through the adjoining wall at inner corners. */
class GeometricRayOriginTest {
    private static String shader(String name) throws Exception {
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.exists(root.resolve("shaders/world"))) root = root.getParent();
        assertNotNull(root);
        return Files.readString(root.resolve("shaders/world").resolve(name)).replace("\r\n", "\n");
    }

    @Test void everyOpaqueHitWritesItsFlatNormal() throws Exception {
        String hit = shader("world.rchit.slang");
        int entity = hit.indexOf("packGeometricNormal(entityBoundaryNormal)");
        assertTrue(entity > 0 && entity < hit.indexOf("payload.iorTransmission |= FIRST_PERSON_RECEIVER"));
        assertTrue(hit.contains("packGeometricNormal(boundaryNormal)"));
        assertTrue(shader("dh_shading.slang").contains("if(!water && !glass)payload.iorTransmission=packGeometricNormal(n);"));
    }

    @Test void noOriginFollowsTheShadingNormal() throws Exception {
        for (String line : shader("world.rgen.slang").split("\n")) {
            if (line.stripLeading().startsWith("//") || line.contains("volumetricParticle")) continue;
            assertFalse(line.matches(".*[+\\-*(] ?(n|hitNormal|rd) ?\\* ?SURF_BIAS.*"), line);
        }
    }
}
