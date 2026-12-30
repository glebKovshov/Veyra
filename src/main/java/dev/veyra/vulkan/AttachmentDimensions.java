package dev.veyra.vulkan;

import java.util.List;
import java.util.function.ToIntFunction;

/** Compares the live attachment extents without allocating temporary extent objects. */
final class AttachmentDimensions {
    private AttachmentDimensions() { }

    static <T> boolean matches(List<T> colors, T depth, ToIntFunction<T> width, ToIntFunction<T> height) {
        if (colors.isEmpty() || colors.getFirst() == null) return false;
        int expectedWidth = width.applyAsInt(colors.getFirst());
        int expectedHeight = height.applyAsInt(colors.getFirst());
        if (expectedWidth <= 0 || expectedHeight <= 0) return false;
        for (int i = 1; i < colors.size(); i++) {
            T color = colors.get(i);
            if (color == null || width.applyAsInt(color) != expectedWidth || height.applyAsInt(color) != expectedHeight)
                return false;
        }
        return depth == null || width.applyAsInt(depth) == expectedWidth && height.applyAsInt(depth) == expectedHeight;
    }
}
