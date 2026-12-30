package dev.veyra.shader;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LegacyStageInterfacesTest {
    @Test void linksEntityShadowVaryingsByLocationBeforeLegacyNameMatching() {
        var linked = LegacyStageInterfaces.link("""
                #version 450
                layout(location = 16) out vec4 veyraEntityVarying_color;
                void main() { veyraEntityVarying_color = vec4(1); }
                """, """
                #version 450
                layout(location = 16) in vec4 veyraEntityPackInput_16;
                layout(location = 1) out vec4 secondColor;
                void main() { secondColor = veyraEntityPackInput_16; }
                """);
        assertTrue(LegacyStageInterfaces.stripIoLocations(linked.vertex())
                .contains("out vec4 veyraLegacyLinked_16;"));
        assertTrue(LegacyStageInterfaces.stripIoLocations(linked.fragment())
                .contains("in vec4 veyraLegacyLinked_16;"));
        assertTrue(linked.fragment().contains("secondColor = veyraLegacyLinked_16;"));
        assertTrue(linked.vertex().contains("veyraLegacyLinked_16 = vec4(1);"));
    }

    @Test void preservesNameLinkedAndImplicitInterfacesAndAvoidsCollisions() {
        String vertex = """
                layout(location = 16) flat out int a;
                layout(location = 17) out vec4 b;
                out vec2 implicit;
                int veyraLegacyLinked_16;
                """;
        String fragment = """
                layout(location = 16) flat in int value;
                layout(location = 17) in vec4 b;
                in vec2 implicit;
                int calculated = value;
                """;
        var linked = LegacyStageInterfaces.link(vertex, fragment);
        assertTrue(linked.vertex().contains("flat out int veyraLegacyLinked_16_;"));
        assertTrue(linked.fragment().contains("flat in int veyraLegacyLinked_16_;"));
        assertTrue(linked.fragment().contains("calculated = veyraLegacyLinked_16_;"));
        assertTrue(linked.fragment().contains("in vec4 b;"));
        assertTrue(linked.fragment().contains("in vec2 implicit;"));
    }

    @Test void retainsSparseAndOutOfOrderFragmentTargets() {
        var outputs = LegacyStageInterfaces.hideFragmentOutputs("""
                #version 450
                layout(location = 3) out vec4 third;
                layout(location = 0) out vec4 base;
                out vec4 extra;
                void main() { third = base = extra = vec4(1); }
                """);
        assertFalse(outputs.source().contains("out vec4"));
        String restored = outputs.restore(outputs.source());
        assertTrue(restored.startsWith("#version 450\nlayout(location = 3) out vec4 third;"));
        assertTrue(restored.contains("layout(location = 0) out vec4 base;"));
        assertTrue(restored.contains("layout(location = 1) out vec4 extra;"));
    }

    @Test void rejectsDuplicateOutputLocationsAndMismatchedTypes() {
        assertThrows(IllegalArgumentException.class, () -> LegacyStageInterfaces.hideFragmentOutputs("""
                layout(location = 2) out vec4 a;
                layout(location = 2) out vec4 b;
                """));
        assertThrows(IllegalArgumentException.class, () -> LegacyStageInterfaces.link(
                "layout(location = 16) out vec4 a;", "layout(location = 16) in vec3 b;"));
    }
}
