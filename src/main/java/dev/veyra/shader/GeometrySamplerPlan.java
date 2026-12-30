package dev.veyra.shader;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;

/** Immutable ordered list of actual geometry-color sampler bindings, built once per native pipeline. */
public final class GeometrySamplerPlan {
    private GeometrySamplerPlan() { }

    public record Binding<T>(int index, T descriptor) { }

    public static <T> List<Binding<T>> collect(IntFunction<T> resolve) {
        List<Binding<T>> bindings = new ArrayList<>();
        for (int index = 1; index <= GeometryColorSamplers.MAX_INPUTS; index++) {
            T descriptor = resolve.apply(index);
            if (descriptor != null) bindings.add(new Binding<>(index, descriptor));
        }
        return List.copyOf(bindings);
    }
}
