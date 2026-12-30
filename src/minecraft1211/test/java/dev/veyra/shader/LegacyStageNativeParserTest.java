package dev.veyra.shader;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import net.vulkanmod.vulkan.shader.converter.GLSLParser;
import net.vulkanmod.vulkan.shader.converter.Lexer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Exercise the actual VulkanMod 0.6.7 parser used by Minecraft 1.21 and 1.21.1. */
class LegacyStageNativeParserTest {
    @Test void linksShadowVaryingAndPreservesMrtLocations() {
        var sources = LegacyStageInterfaces.link("""
                #version 450
                in vec3 Position;
                layout(location = 16) out vec4 veyraEntityVarying_color;
                void main() {
                    gl_Position = vec4(Position, 1.0);
                    veyraEntityVarying_color = vec4(1.0);
                }
                """, """
                #version 450
                layout(location = 16) in vec4 veyraEntityPackInput_16;
                layout(location = 3) out vec4 secondColor;
                layout(location = 0) out vec4 baseColor;
                void main() {
                    baseColor = vec4(1.0);
                    secondColor = veyraEntityPackInput_16;
                }
                """);
        var outputs = LegacyStageInterfaces.hideFragmentOutputs(sources.fragment());
        var parser = new GLSLParser();
        parser.setVertexFormat(DefaultVertexFormat.POSITION);
        parser.parse(new Lexer(LegacyStageInterfaces.stripIoLocations(sources.vertex())), GLSLParser.Stage.VERTEX);
        parser.parse(new Lexer(LegacyStageInterfaces.stripIoLocations(outputs.source())), GLSLParser.Stage.FRAGMENT);
        parser.createUBOs();
        String vertex = parser.getOutput(GLSLParser.Stage.VERTEX);
        String fragment = outputs.restore(parser.getOutput(GLSLParser.Stage.FRAGMENT));
        assertTrue(vertex.contains("out vec4 veyraLegacyLinked_16;"), vertex);
        assertTrue(fragment.contains("in vec4 veyraLegacyLinked_16;"), fragment);
        assertTrue(fragment.contains("layout(location = 3) out vec4 secondColor;"), fragment);
        assertTrue(fragment.contains("layout(location = 0) out vec4 baseColor;"), fragment);
    }
}
