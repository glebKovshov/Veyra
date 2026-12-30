package dev.veyra.vulkan;

import dev.veyra.shader.FragmentOutputs;
import dev.veyra.shader.GeometryBlendSettings;
import dev.veyra.shader.GeometryColorSamplers;
import dev.veyra.shader.GeometrySamplerPlan;
import dev.veyra.shader.VeyraRenderer;
import dev.veyra.shader.VeyraShadowRenderer;
import dev.veyra.mixin.accessor.RendererFramebufferAccessor;
import dev.veyra.mixin.accessor.NativePipelineRegistryAccessor;
import org.lwjgl.system.MemoryStack;
import net.vulkanmod.vulkan.memory.MemoryManager;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.framebuffer.Framebuffer;
import net.vulkanmod.vulkan.framebuffer.RenderPass;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.shader.descriptor.ImageDescriptor;
import net.vulkanmod.vulkan.texture.VulkanImage;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Collections;

import static org.lwjgl.vulkan.VK10.*;

/** Routes registered geometry programs without changing vanilla/offscreen pipeline targets. */
public final class VeyraGeometryTargets {
    private static final Map<GraphicsPipeline, GeometryRoute> routes = new IdentityHashMap<>();
    private static final Map<GraphicsPipeline, GeometryBlendSettings> blends = new IdentityHashMap<>();
    private static final Set<GraphicsPipeline> terrainInputs = Collections.newSetFromMap(new IdentityHashMap<>());
    private static final Set<GraphicsPipeline> specularInputs = Collections.newSetFromMap(new IdentityHashMap<>());
    private static final Set<GraphicsPipeline> opaqueDepthInputs = Collections.newSetFromMap(new IdentityHashMap<>());
    private static final Set<GraphicsPipeline> shadowPipelines = Collections.newSetFromMap(new IdentityHashMap<>());
    private static final Map<Key, VeyraMrtFramebuffer> framebuffers = new HashMap<>();
    private static final Map<Framebuffer, RenderPass> resumePasses = new IdentityHashMap<>();
    private static Framebuffer scene;
    private static boolean shadowRouteActive;
    private static String lastIncompatibleExtentWarning;
    private VeyraGeometryTargets() { }

    public static void register(GraphicsPipeline pipeline, FragmentOutputs layout, GeometryBlendSettings blend) {
        register(pipeline, layout, blend, true);
    }

    public static void register(GraphicsPipeline pipeline, FragmentOutputs layout, GeometryBlendSettings blend,
                                boolean terrainPipeline) {
        if (layout.targets().size() > VeyraDeviceFeatures.maxColorAttachments)
            throw new IllegalStateException("This geometry program exceeds the Vulkan device's color attachment limit.");
        if (!VeyraDeviceFeatures.independentBlendEnabled && java.util.stream.IntStream.range(0, layout.targets().size())
                .filter(layout::writes).count() != layout.targets().size())
            throw new IllegalStateException("Sparse geometry output masks require Vulkan independentBlend support.");
        if (!VeyraDeviceFeatures.independentBlendEnabled && layout.targets().size() > 1 && !blend.targets().isEmpty())
            throw new IllegalStateException("Per-buffer geometry blend properties require Vulkan independentBlend support.");
        routes.put(pipeline, new GeometryRoute(layout, GeometrySamplerPlan.collect(
                index -> pipeline.getImageDescriptor(GeometryColorSamplers.samplerName(index)))));
        blends.put(pipeline, blend);
        shadowPipelines.remove(pipeline);
        if (terrainPipeline) terrainInputs.add(pipeline);
        else terrainInputs.remove(pipeline);
    }
    public static void registerShadow(GraphicsPipeline pipeline, FragmentOutputs layout, GeometryBlendSettings blend) {
        register(pipeline, layout, blend, false);
        shadowPipelines.add(pipeline);
    }
    public static FragmentOutputs layout(GraphicsPipeline pipeline) {
        GeometryRoute route = routes.get(pipeline);
        return route == null ? null : route.outputs();
    }
    public static GeometryBlendSettings blend(GraphicsPipeline pipeline) { return blends.get(pipeline); }
    public static boolean isShadowPipeline(GraphicsPipeline pipeline) { return shadowPipelines.contains(pipeline); }
    static boolean shouldBindTerrainShadowSampler(boolean terrain, boolean shadowPass) { return terrain && !shadowPass; }
    public static void registerSpecularInput(GraphicsPipeline pipeline) { specularInputs.add(pipeline); }
    /** Non-terrain geometry (translucent entities, hands) that samples the depthtex1 snapshot. */
    public static void registerOpaqueDepthInput(GraphicsPipeline pipeline) { opaqueDepthInputs.add(pipeline); }
    public static boolean hasOpaqueDepthInputs() { return !opaqueDepthInputs.isEmpty(); }
    public static void unregister(GraphicsPipeline pipeline) {
        routes.remove(pipeline); blends.remove(pipeline); terrainInputs.remove(pipeline);
        specularInputs.remove(pipeline); shadowPipelines.remove(pipeline); opaqueDepthInputs.remove(pipeline);
    }

    public static void beforeBind(GraphicsPipeline pipeline) {
        GeometryRoute route = routes.get(pipeline);
        FragmentOutputs layout = route == null ? null : route.outputs();
        boolean terrain = terrainInputs.contains(pipeline);
        VeyraShadowRenderer.bindTerrainShadowColor(pipeline);
        VeyraShadowRenderer.bindTerrainOpaqueDepth(pipeline);
        VeyraNoiseTexture.bind(pipeline);
        if (terrain || specularInputs.contains(pipeline) || (pipeline.name != null && pipeline.name.startsWith("veyra_shadow_")))
            VeyraSpecularTextures.bindTerrain(pipeline);
        VeyraNormalTextures.bindTerrain(pipeline);
        if (terrain) VeyraRenderer.bindTerrainOpaqueDepth(pipeline);
        else if (opaqueDepthInputs.contains(pipeline)) VeyraRenderer.bindEntityOpaqueDepth(pipeline);
        boolean bindTerrainShadowSampler = shouldBindTerrainShadowSampler(terrain, VeyraShadowRenderer.isRendering());
        if (bindTerrainShadowSampler) VeyraShadowRenderer.bindTerrainShadowSampler(pipeline);
        Renderer renderer = Renderer.getInstance();
        Framebuffer bound = renderer.getBoundFramebuffer();
        if (shadowPipelines.contains(pipeline)) {
            if (VeyraShadowRenderer.isRendering() && layout != null) routeShadow(renderer, layout);
            return;
        }
        if (VeyraShadowRenderer.isRendering()) {
            if (bound instanceof VeyraMrtFramebuffer) resumeShadow(renderer);
            return;
        }
        if (layout == null) {
            if (bound instanceof VeyraMrtFramebuffer) resumeScene(renderer);
            return;
        }
        // Minecraft 1.21.11 renders GUI item icons into a small atlas framebuffer.
        // Shaderpack geometry outputs belong to the world scene and must not borrow
        // its colortex attachments while a pipeline is drawing into that atlas.
        if (!(bound instanceof VeyraMrtFramebuffer)
                && bound != renderer.getMainPass().getMainFramebuffer()) return;
        if (!(bound instanceof VeyraMrtFramebuffer)) scene = bound;
        if (scene == null) throw new IllegalStateException("Geometry color targets require an active scene render pass.");
        boolean pipelineChanged = renderer.getBoundPipeline() != pipeline;
        if (layout.sceneOnly()) {
            boolean endedForSampling = VeyraRenderer.prepareGeometryColorSamplers(pipeline, layout, route.samplers(), pipelineChanged);
            if (bound instanceof VeyraMrtFramebuffer || endedForSampling) resumeScene(renderer);
            return;
        }
        List<VulkanImage> colors = new ArrayList<>(layout.targets().size());
        for (int target : layout.targets()) colors.add(target == 0 ? scene.getColorAttachment() : VeyraRenderer.geometryColorAttachment(target));
        VulkanImage depth = scene.getDepthAttachment();
        if (!hasMatchingImageDimensions(colors, depth)) {
            if (bound instanceof VeyraMrtFramebuffer) resumeScene(renderer);
            boolean endedForSampling = VeyraRenderer.prepareGeometryColorSamplers(pipeline, layout, route.samplers(), pipelineChanged);
            if (endedForSampling) resumeScene(renderer);
            warnIncompatibleDimensions(layout, colors, depth);
            return;
        }
        VeyraRenderer.prepareGeometryColorSamplers(pipeline, layout, route.samplers(), pipelineChanged);
        VeyraMrtFramebuffer framebuffer = framebufferFor(colors, depth);
        beginPreservingDynamicState(renderer, framebuffer.renderPass(), framebuffer);
        shadowRouteActive = false;
    }

    private static boolean hasMatchingImageDimensions(List<VulkanImage> colors, VulkanImage depth) {
        return AttachmentDimensions.matches(colors, depth, image -> image.width, image -> image.height);
    }

    static boolean hasMatchingDimensions(List<AttachmentExtent> colors, AttachmentExtent depth) {
        return AttachmentDimensions.matches(colors, depth, AttachmentExtent::width, AttachmentExtent::height);
    }

    private static VeyraMrtFramebuffer framebufferFor(List<VulkanImage> colors, VulkanImage depth) {
        // The temporary list is only used for lookup. Keep an immutable key on cache misses.
        VeyraMrtFramebuffer framebuffer = framebuffers.get(new Key(colors, depth));
        if (framebuffer == null) {
            Key owned = new Key(List.copyOf(colors), depth);
            framebuffer = new VeyraMrtFramebuffer(owned.colors(), owned.depth());
            framebuffers.put(owned, framebuffer);
        }
        return framebuffer;
    }

    private static void warnIncompatibleDimensions(FragmentOutputs layout, List<VulkanImage> colors, VulkanImage depth) {
        StringBuilder message = new StringBuilder("Skipping geometry MRT for outputs ")
                .append(layout.targets()).append(" because attachment dimensions differ: ");
        for (int i = 0; i < colors.size(); i++) {
            if (i > 0) message.append(", ");
            VulkanImage image = colors.get(i);
            message.append("color[").append(i).append("]=").append(image.width).append('x').append(image.height);
        }
        if (depth != null) message.append(", depth=").append(depth.width).append('x').append(depth.height);
        message.append(". Rendering this pipeline against the active scene framebuffer for this frame.");
        String warning = message.toString();
        if (!warning.equals(lastIncompatibleExtentWarning)) {
            dev.veyra.VeyraClient.LOGGER.warn(warning);
            lastIncompatibleExtentWarning = warning;
        }
    }

    private static void routeShadow(Renderer renderer, FragmentOutputs layout) {
        Framebuffer shadow = VeyraShadowRenderer.shadowFramebuffer();
        if (shadow == null) throw new IllegalStateException("The shaderpack shadow framebuffer is unavailable.");
        List<VulkanImage> colors = new ArrayList<>(layout.targets().size());
        for (int target : layout.targets()) colors.add(VeyraShadowRenderer.shadowColorAttachment(target));
        VeyraMrtFramebuffer framebuffer = framebufferFor(colors, shadow.getDepthAttachment());
        beginPreservingDynamicState(renderer, framebuffer.renderPass(), framebuffer);
        shadowRouteActive = true;
    }

    private static void resumeShadow(Renderer renderer) {
        Framebuffer shadow = VeyraShadowRenderer.shadowFramebuffer();
        RenderPass pass = VeyraShadowRenderer.shadowResumePass();
        if (shadow == null || pass == null) throw new IllegalStateException("The shaderpack shadow pass was lost while routing shadow MRT.");
        beginPreservingDynamicState(renderer, pass, shadow);
        shadowRouteActive = false;
    }

    private static void resumeScene(Renderer renderer) {
        if (scene == null) throw new IllegalStateException("The scene framebuffer was lost while rendering geometry MRT.");
        RenderPass pass = resumePasses.computeIfAbsent(scene, target -> {
            var builder = RenderPass.builder(target).setLoadOp(VK_ATTACHMENT_LOAD_OP_LOAD);
            if (builder.getColorAttachmentInfo() != null)
                builder.getColorAttachmentInfo().setOps(VK_ATTACHMENT_LOAD_OP_LOAD, VK_ATTACHMENT_STORE_OP_STORE);
            if (builder.getDepthAttachmentInfo() != null)
                builder.getDepthAttachmentInfo().setOps(VK_ATTACHMENT_LOAD_OP_LOAD, VK_ATTACHMENT_STORE_OP_STORE);
            return builder.build();
        });
        beginPreservingDynamicState(renderer, pass, scene);
        shadowRouteActive = false;
    }

    private static void beginPreservingDynamicState(Renderer renderer, RenderPass pass, Framebuffer target) {
        if (renderer.getBoundFramebuffer() == target && renderer.getBoundRenderPass() == pass) return;
        // This runs after VkCommandEncoder has applied the draw's viewport/scissor. The normal
        // beginRenderPass API resets both to the full framebuffer and would erase that state.
        renderer.endRenderPass();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            target.beginRenderPass(Renderer.getCommandBuffer(), pass, stack);
        }
        ((RendererFramebufferAccessor) renderer).veyra$setBoundFramebuffer(target);
        renderer.setBoundRenderPass(pass);
    }

    public static void releaseTargets() {
        if (framebuffers.isEmpty() && resumePasses.isEmpty()) {
            scene = null;
            shadowRouteActive = false;
            lastIncompatibleExtentWarning = null;
            return;
        }
        Renderer renderer = Renderer.getInstance();
        if (renderer.getBoundFramebuffer() instanceof VeyraMrtFramebuffer) {
            if (VeyraShadowRenderer.isRendering() || shadowRouteActive) resumeShadow(renderer);
            else resumeScene(renderer);
        }
        Set<RenderPass> retired = Collections.newSetFromMap(new IdentityHashMap<>());
        framebuffers.values().forEach(target -> retired.add(target.renderPass()));
        retired.addAll(resumePasses.values());
        framebuffers.values().forEach(VeyraMrtFramebuffer::close);
        resumePasses.values().forEach(RenderPass::cleanUp);
        // Later draws in this same frame can still cache a variant for a retiring resume pass.
        // Prune at its completion fence, after every submission using that pass has finished.
        MemoryManager.getInstance().addFrameOp(() -> List.copyOf(NativePipelineRegistryAccessor.veyra$getPipelines())
                .forEach(pipeline -> {
                    if (pipeline instanceof VeyraPipelinePassCache cache) cache.veyra$retireRenderPasses(retired);
                }));
        framebuffers.clear(); resumePasses.clear(); scene = null; shadowRouteActive = false;
        lastIncompatibleExtentWarning = null;
    }

    private record GeometryRoute(FragmentOutputs outputs,
                                 List<GeometrySamplerPlan.Binding<ImageDescriptor>> samplers) { }
    record AttachmentExtent(int width, int height) { }
    private record Key(List<VulkanImage> colors, VulkanImage depth) { }
}
