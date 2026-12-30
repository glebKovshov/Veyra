package dev.veyra.shader;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class GeometrySamplerPlanTest {
    @Test
    void keepsOnlyPresentDescriptorsInIndexOrderAndDoesNotResolveAgainDuringDraw() {
        var calls = new AtomicInteger();
        Object one = new Object(), eight = new Object(), fifteen = new Object();
        var plan = GeometrySamplerPlan.collect(index -> {
            calls.incrementAndGet();
            return switch (index) {
                case 1 -> one;
                case 8 -> eight;
                case 15 -> fifteen;
                default -> null;
            };
        });
        assertEquals(15, calls.get());
        assertEquals(List.of(1, 8, 15), plan.stream().map(GeometrySamplerPlan.Binding::index).toList());
        assertSame(one, plan.getFirst().descriptor());
        assertSame(eight, plan.get(1).descriptor());
        assertSame(fifteen, plan.getLast().descriptor());
        for (int draw = 0; draw < 100; draw++) for (var binding : plan) assertNotNull(binding.descriptor());
        assertEquals(15, calls.get());
        assertThrows(UnsupportedOperationException.class, () -> plan.clear());
    }

    @Test
    void emptyPlanIsValidAndDoesNotReuseAnotherPipelinesDescriptors() {
        assertTrue(GeometrySamplerPlan.collect(index -> null).isEmpty());
        var first = GeometrySamplerPlan.collect(index -> index == 1 ? "first" : null);
        var second = GeometrySamplerPlan.collect(index -> index == 2 ? "second" : null);
        assertEquals("first", first.getFirst().descriptor());
        assertEquals("second", second.getFirst().descriptor());
    }
}
