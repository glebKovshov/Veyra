package dev.veyra.vulkan;

import org.junit.jupiter.api.Test;
import java.util.Arrays;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class AttachmentDimensionsTest {
    record Extent(int width, int height) {}
    private static boolean matches(List<Extent> colors, Extent depth) {
        return AttachmentDimensions.matches(colors, depth, Extent::width, Extent::height);
    }

    @Test
    void checksEveryAttachmentAndAllowsNoDepth() {
        var scene = new Extent(1920, 1080);
        assertTrue(matches(List.of(scene, scene), scene));
        assertTrue(matches(List.of(scene), null));
        assertFalse(matches(List.of(scene, new Extent(1920, 720)), scene));
        assertFalse(matches(List.of(scene), new Extent(1280, 1080)));
        assertFalse(matches(Arrays.asList(scene, null), scene));
        assertFalse(matches(Arrays.asList(null, scene), scene));
        assertFalse(matches(List.of(), scene));
        assertFalse(matches(List.of(new Extent(0, 1080)), null));
    }
}
