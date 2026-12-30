package dev.veyra.shader;

import net.minecraft.world.level.block.state.BlockState;

/** Per chunk-build-thread values appended to VulkanMod's compressed terrain vertices. */
public final class TerrainMaterialContext {
    private static final ThreadLocal<Attributes> CURRENT = ThreadLocal.withInitial(Attributes::new);

    private TerrainMaterialContext() {
    }

    public static void setBlock(BlockState state) {
        CURRENT.get().setMaterial(BlockIdMap.active().id(state), -1.0F, state.getLightEmission());
    }

    /** Fluid quads take the material of the fluid's legacy block and the light emission of the containing block. */
    public static void setFluid(BlockState fluidBlock, int lightEmission) {
        CURRENT.get().setMaterial(BlockIdMap.active().id(fluidBlock), 1.0F, lightEmission);
    }

    public static void setOrigin(float x, float y, float z) {
        Attributes attributes = CURRENT.get();
        attributes.x = x;
        attributes.y = y;
        attributes.z = z;
    }

    public static int packedMidBlock(float x, float y, float z) {
        Attributes attributes = CURRENT.get();
        return TerrainMidTexCoord.packMidBlock(TerrainMidTexCoord.midBlockOffset(attributes.x, x),
                TerrainMidTexCoord.midBlockOffset(attributes.y, y), TerrainMidTexCoord.midBlockOffset(attributes.z, z),
                attributes.emission);
    }

    public static int materialId() {
        return CURRENT.get().materialId;
    }

    public static float renderType() {
        return CURRENT.get().renderType;
    }

    public static void clear() {
        // Keep only primitive fields per worker; reset all state without allocating for the next block.
        Attributes attributes = CURRENT.get();
        attributes.setMaterial(BlockIdMap.UNMAPPED, -1.0F, 0);
        attributes.x = attributes.y = attributes.z = 0.0F;
    }

    private static final class Attributes {
        private int materialId = BlockIdMap.UNMAPPED;
        private float renderType = -1.0F;
        private int emission;
        private float x, y, z;

        private void setMaterial(int materialId, float renderType, int emission) {
            this.materialId = materialId;
            this.renderType = renderType;
            this.emission = emission;
        }
    }
}
