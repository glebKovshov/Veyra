package dev.veyra.smoke.mixin;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import dev.veyra.smoke.ShadowRouteEvidence;
import dev.veyra.vulkan.VeyraPipelineResources;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Associate the native pipeline with its shader-pack location before geometry routing starts. */
@Mixin(value = VeyraPipelineResources.class, remap = false)
public abstract class GraphicsShadowPipelineMixin {
    @Inject(method = "nativePipeline", at = @At("RETURN"))
    private static void veyra$recordShadowPipeline(RenderPipeline pipeline, CallbackInfoReturnable<GraphicsPipeline> ci) {
        GraphicsPipeline nativePipeline = ci.getReturnValue();
        if (nativePipeline != null) ShadowRouteEvidence.remember(nativePipeline, pipeline.getLocation().toString());
    }
}
