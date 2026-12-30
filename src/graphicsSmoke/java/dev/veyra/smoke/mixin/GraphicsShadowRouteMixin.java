package dev.veyra.smoke.mixin;

import dev.veyra.smoke.ShadowRouteEvidence;
import dev.veyra.vulkan.VeyraGeometryTargets;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = VeyraGeometryTargets.class, remap = false)
public abstract class GraphicsShadowRouteMixin {
    @Inject(method = "beforeBind", at = @At("RETURN"))
    private static void veyra$recordShadowRoute(GraphicsPipeline pipeline, CallbackInfo ci) {
        ShadowRouteEvidence.record(pipeline);
    }
}
