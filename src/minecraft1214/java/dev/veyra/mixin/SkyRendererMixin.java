package dev.veyra.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.PoseStack;
import dev.veyra.compat.RenderPipelines;
import dev.veyra.shader.IrisSkyHorizon;
import dev.veyra.shader.VeyraRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.client.renderer.SkyRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SkyRenderer.class)
public abstract class SkyRendererMixin {
    @Shadow @Final private static ResourceLocation SUN_LOCATION;
    @Shadow @Final private static ResourceLocation MOON_LOCATION;
    @Unique private VertexBuffer veyra$horizon;
    @Unique private int veyra$horizonDistance;

    // Iris draws a horizon fan below the sky disc; shader packs expect it in the sky basic stage.
    @WrapOperation(method = "renderSkyDisc", at = @At(value = "INVOKE", target =
            "Lcom/mojang/blaze3d/vertex/VertexBuffer;drawWithRenderType(Lnet/minecraft/client/renderer/RenderType;)V"))
    private void veyra$drawShaderHorizon(VertexBuffer buffer, RenderType type, Operation<Void> original) {
        if (VeyraRenderer.isRenderingEnabled() && VeyraRenderer.getSkyBasicPipeline(RenderPipelines.sky()) != null) {
            int distance = Minecraft.getInstance().options.getEffectiveRenderDistance();
            if (veyra$horizon == null || veyra$horizonDistance != distance) {
                veyra$releaseHorizon();
                float[] vertices = IrisSkyHorizon.vertices(distance);
                veyra$horizon = VertexBuffer.uploadStatic(type.mode(), type.format(), consumer -> {
                    for (int index = 0; index < vertices.length; index += 3) {
                        consumer.addVertex(vertices[index], vertices[index + 1], vertices[index + 2]);
                    }
                });
                veyra$horizonDistance = distance;
            }
            // Legacy VulkanMod draws from the currently bound buffer. Preserve vanilla's binding.
            veyra$horizon.bind();
            try {
                original.call(veyra$horizon, type);
            } finally {
                buffer.bind();
            }
        } else {
            veyra$releaseHorizon();
        }
        original.call(buffer, type);
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void veyra$closeHorizon(CallbackInfo ci) {
        veyra$releaseHorizon();
    }

    @Unique
    private void veyra$releaseHorizon() {
        if (veyra$horizon != null) {
            veyra$horizon.close();
            veyra$horizon = null;
        }
    }

    @Inject(method = "renderSun", at = @At("HEAD"))
    private void veyra$beginSunStage(CallbackInfo ci) { VeyraRenderer.beginSkySunStage(); }

    @Inject(method = "renderSun", at = @At("RETURN"))
    private void veyra$endSunStage(float alpha, MultiBufferSource buffers, PoseStack pose, CallbackInfo ci) {
        // 1.21.4 queues celestial vertices and flushes later, after the stage has changed.
        try {
            if (VeyraRenderer.isRenderingEnabled() && buffers instanceof MultiBufferSource.BufferSource batch) {
                batch.endBatch(RenderType.celestial(SUN_LOCATION));
            }
        } finally { VeyraRenderer.endSkyRenderStage(); }
    }

    @Inject(method = "renderMoon", at = @At("HEAD"))
    private void veyra$beginMoonStage(CallbackInfo ci) { VeyraRenderer.beginSkyMoonStage(); }

    @Inject(method = "renderMoon", at = @At("RETURN"))
    private void veyra$endMoonStage(int phase, float alpha, MultiBufferSource buffers, PoseStack pose, CallbackInfo ci) {
        try {
            if (VeyraRenderer.isRenderingEnabled() && buffers instanceof MultiBufferSource.BufferSource batch) {
                batch.endBatch(RenderType.celestial(MOON_LOCATION));
            }
        } finally { VeyraRenderer.endSkyRenderStage(); }
    }

    @Inject(method = "renderEndSky", at = @At("HEAD"))
    private void veyra$beginEndSkyStage(CallbackInfo ci) { VeyraRenderer.beginSkyVoidStage(); }

    @Inject(method = "renderEndSky", at = @At("RETURN"))
    private void veyra$endEndSkyStage(CallbackInfo ci) { VeyraRenderer.endSkyRenderStage(); }
}
