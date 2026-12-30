package dev.veyra.shader;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SkyPipelineCompatibilityTest {
    @Test
    void matchesBothSkyGenerationsWithoutConfusingTheSharedPositionShader() {
        for (String stage : new String[] {"sky", "stars"}) {
            assertTrue(SkyPipelineCompatibility.basic("pipeline/" + stage,
                    "minecraft:core/" + stage, "minecraft:core/" + stage));
            assertTrue(SkyPipelineCompatibility.basic("pipeline/" + stage,
                    "minecraft:core/position", "minecraft:core/position"));
        }
        assertTrue(SkyPipelineCompatibility.basic("pipeline/sunrise_sunset",
                "minecraft:core/position_color", "minecraft:core/position_color"));
        assertFalse(SkyPipelineCompatibility.basic("pipeline/dragon_rays_depth",
                "minecraft:core/position", "minecraft:core/position"));
        assertFalse(SkyPipelineCompatibility.basic("pipeline/stars",
                "minecraft:core/position", "minecraft:core/stars"));
        assertFalse(SkyPipelineCompatibility.basic("pipeline/sky", "other:core/position", "other:core/position"));
    }

    @Test
    void recognizesBothCelestialFormatsAndRequiresTheColoredEndSky() {
        for (String shader : new String[] {"minecraft:core/position_tex", "minecraft:core/position_tex_color"}) {
            assertTrue(SkyPipelineCompatibility.textured("pipeline/celestial", shader, shader));
        }
        assertTrue(SkyPipelineCompatibility.textured("pipeline/end_sky",
                "minecraft:core/position_tex_color", "minecraft:core/position_tex_color"));
        assertFalse(SkyPipelineCompatibility.textured("pipeline/end_sky",
                "minecraft:core/position_tex", "minecraft:core/position_tex"));
        assertFalse(SkyPipelineCompatibility.textured("pipeline/other",
                "minecraft:core/position_tex_color", "minecraft:core/position_tex_color"));
        assertTrue(SkyPipelineCompatibility.legacyPosition("minecraft:core/position"));
        assertFalse(SkyPipelineCompatibility.legacyPosition("minecraft:core/sky"));
    }
}
