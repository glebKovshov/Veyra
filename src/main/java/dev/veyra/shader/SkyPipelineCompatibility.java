package dev.veyra.shader;

/** Exact vanilla pipeline/shader combinations used by the sky across the supported renderer generations. */
final class SkyPipelineCompatibility {
    private static final String POSITION = "minecraft:core/position";
    private static final String POSITION_COLOR = "minecraft:core/position_color";
    private static final String POSITION_TEX = "minecraft:core/position_tex";
    private static final String POSITION_TEX_COLOR = "minecraft:core/position_tex_color";

    private SkyPipelineCompatibility() { }

    static boolean basic(String location, String vertex, String fragment) {
        if (!vertex.equals(fragment)) return false;
        return switch (location) {
            case "pipeline/sky" -> vertex.equals("minecraft:core/sky") || vertex.equals(POSITION);
            case "pipeline/stars" -> vertex.equals("minecraft:core/stars") || vertex.equals(POSITION);
            case "pipeline/sunrise_sunset" -> vertex.equals(POSITION_COLOR);
            default -> false;
        };
    }

    static boolean textured(String location, String vertex, String fragment) {
        if (!vertex.equals(fragment)) return false;
        return switch (location) {
            // 1.21.4/1.21.5 batch celestial vertices with per-vertex color; other ports use a global color.
            case "pipeline/celestial" -> vertex.equals(POSITION_TEX) || vertex.equals(POSITION_TEX_COLOR);
            case "pipeline/end_sky" -> vertex.equals(POSITION_TEX_COLOR);
            default -> false;
        };
    }

    static boolean legacyPosition(String vertexShader) {
        return POSITION.equals(vertexShader);
    }
}
