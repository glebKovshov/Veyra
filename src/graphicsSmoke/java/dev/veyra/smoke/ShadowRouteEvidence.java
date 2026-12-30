package dev.veyra.smoke;

import dev.veyra.shader.VeyraShadowRenderer;
import dev.veyra.vulkan.VeyraMrtFramebuffer;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.WeakHashMap;

/** Observe actual shadow attachments after geometry routing, not at the earlier descriptor bind. */
public final class ShadowRouteEvidence {
    private static final Map<GraphicsPipeline, String> entityPipelines = new WeakHashMap<>();
    private static final Map<VeyraMrtFramebuffer, Boolean> seen = new WeakHashMap<>();
    private static long routeSequence;

    private ShadowRouteEvidence() { }

    public static void remember(GraphicsPipeline pipeline, String location) {
        if (location.startsWith("veyra:pipeline/shadow_entities/")) entityPipelines.put(pipeline, location);
    }

    public static void record(GraphicsPipeline pipeline) {
        String location = entityPipelines.get(pipeline);
        if (location == null || !VeyraShadowRenderer.isRendering()
                || !VeyraShadowRenderer.shadowColorTargetIndices().contains(1)) return;
        Renderer renderer = Renderer.getInstance();
        if (!(renderer.getBoundFramebuffer() instanceof VeyraMrtFramebuffer mrt)) return;
        var pass = renderer.getBoundRenderPass();
        if (pass == null || pass.getFramebuffer() != mrt) return;
        var secondColor = VeyraShadowRenderer.shadowColorAttachment(1);
        if (mrt.colors().stream().noneMatch(image -> image == secondColor)) return;
        if (seen.putIfAbsent(mrt, Boolean.TRUE) == null)
            LoggerFactory.getLogger("veyra-graphics-smoke").info(
                    "Shadow MRT evidence: pipeline={} route={} shadowcolor1={}",
                    location, ++routeSequence, Long.toHexString(secondColor.getId()));
    }
}
