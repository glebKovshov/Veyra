package dev.veyra.shader;

import org.junit.jupiter.api.Test;
import java.util.concurrent.FutureTask;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TerrainMaterialContextTest {
    @Test
    void reusableContextResetsAllFieldsAndIsThreadLocal() throws Exception {
        TerrainMaterialContext.clear();
        try {
            TerrainMaterialContext.setFluid(null, 12);
            TerrainMaterialContext.setOrigin(2, 3, 4);
            assertEquals(1.0F, TerrainMaterialContext.renderType());
            assertEquals(0x0C202020, TerrainMaterialContext.packedMidBlock(2, 3, 4));
            FutureTask<Integer> worker = new FutureTask<>(() -> {
                assertEquals(-1.0F, TerrainMaterialContext.renderType());
                TerrainMaterialContext.setFluid(null, 5);
                return TerrainMaterialContext.packedMidBlock(0, 0, 0);
            });
            Thread.ofVirtual().start(worker);
            assertEquals(0x05202020, worker.get().intValue());
            assertEquals(0x0C202020, TerrainMaterialContext.packedMidBlock(2, 3, 4));
            TerrainMaterialContext.clear();
            assertEquals(BlockIdMap.UNMAPPED, TerrainMaterialContext.materialId());
            assertEquals(-1.0F, TerrainMaterialContext.renderType());
            assertEquals(0x00202020, TerrainMaterialContext.packedMidBlock(0, 0, 0));
        } finally {
            TerrainMaterialContext.clear();
        }
    }
}
