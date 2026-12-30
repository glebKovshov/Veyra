package dev.veyra.shader;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import dev.veyra.vulkan.VeyraDeviceFeatures;
import org.lwjgl.vulkan.VK10;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public record ShaderPack(Path path, String name, String shaderDirectory,
                         boolean hasPostProcessing, Set<String> terrainPrograms,
                         boolean hasCloudFragment, Set<String> entityPrograms, Set<String> particlePrograms,
                         Set<String> weatherPrograms,
                         boolean hasBeaconBeamFragment, boolean hasLightningFragment,
                         boolean hasBasicFragment, boolean hasLineFragment, boolean hasGlintFragment,
                         boolean hasSkyBasicFragment, boolean hasSkyTexturedFragment,
                         boolean hasTexturedFragment, boolean hasTexturedLitFragment,
                         boolean hasHandFragment, boolean hasHandWaterFragment,
                         boolean hasDamagedBlockFragment, Set<String> blockPrograms, String issue, ShaderPackConfiguration configuration) {
    private static final int MAX_SHADER_BYTES = 1024 * 1024;
    // Textures are larger than sources (Photon's galaxy.png is 1.9 MB).
    private static final int MAX_ASSET_BYTES = 64 * 1024 * 1024;
    private static final int MAX_PASS_SUFFIX = 99;
    private static final List<String> MULTI_PASS_PROGRAMS = List.of("begin", "prepare", "deferred", "composite");
    private static final List<String> SHADOW_PROGRAMS = List.of(
            "shadow", "shadow_solid", "shadow_cutout", "shadow_water", "shadow_entities", "shadow_block");
    private static final List<String> TERRAIN_PROGRAMS = List.of(
            "gbuffers_terrain", "gbuffers_terrain_solid", "gbuffers_terrain_cutout", "gbuffers_water");
    private static final List<String> ENTITY_PROGRAMS = List.of(
            "gbuffers_entities", "gbuffers_entities_translucent", "gbuffers_spidereyes");
    // Iris intentionally ignores this legacy OptiFine program and its stages.
    // gbuffers_voxels belongs to the Photonics mod, which supplies its /photonics includes and draw route;
    // without it Iris never loads the program (Photon ships one).
    private static final Set<String> IGNORED_IRIS_PROGRAMS = Set.of("gbuffers_entities_glowing", "gbuffers_voxels");
    private static final List<String> PARTICLE_PROGRAMS = List.of(
            "gbuffers_particles", "gbuffers_particles_translucent");
    private static final List<String> WEATHER_PROGRAMS = List.of("gbuffers_weather");
    private static final List<String> BLOCK_PROGRAMS = List.of("gbuffers_block", "gbuffers_block_translucent");
    private static final String BEACON_BEAM_PROGRAM = "gbuffers_beaconbeam";
    private static final String LIGHTNING_PROGRAM = "gbuffers_lightning";
    private static final String BASIC_PROGRAM = "gbuffers_basic";
    private static final String LINE_PROGRAM = "gbuffers_line";
    private static final String GLINT_PROGRAM = "gbuffers_armor_glint";
    private static final String SKY_BASIC_PROGRAM = "gbuffers_skybasic";
    private static final String SKY_TEXTURED_PROGRAM = "gbuffers_skytextured";
    private static final String TEXTURED_PROGRAM = "gbuffers_textured";
    private static final String TEXTURED_LIT_PROGRAM = "gbuffers_textured_lit";
    private static final String HAND_PROGRAM = "gbuffers_hand";
    private static final String HAND_WATER_PROGRAM = "gbuffers_hand_water";
    private static final String DAMAGED_BLOCK_PROGRAM = "gbuffers_damagedblock";
    private static final int MAX_COLOR_TARGET_INDEX = 15;
    private static final Pattern GLSL_COMMENTS = Pattern.compile("(?s)/\\*.*?\\*/|//[^\\r\\n]*");
    private static final String COLOR_TARGET_NAME = "(colortex\\d+|" + String.join("|", GeometryColorSamplers.LEGACY) + ")";
    private static final Pattern COLOR_TARGET_CLEAR = Pattern.compile(
            "(?m)^[\\t ]*const\\s+bool\\s+" + COLOR_TARGET_NAME + "Clear\\s*=\\s*(true|false)\\s*;");
    private static final Pattern COLOR_TARGET_CLEAR_COLOR = Pattern.compile(
            "(?ims)^[\\t ]*const\\s+vec4\\s+" + COLOR_TARGET_NAME + "ClearColor\\s*=\\s*vec4\\s*\\(([^)]*)\\)\\s*;");
    private static final Pattern COLOR_TARGET_FORMAT = Pattern.compile(
            "(?m)^[\\t ]*const\\s+int\\s+" + COLOR_TARGET_NAME + "Format\\s*=\\s*([A-Za-z_][A-Za-z0-9_]*)\\s*;");
    private static final Pattern COLOR_TARGET_SIZE_PROPERTY = Pattern.compile("^size\\.buffer\\.colortex(\\d+)$");
    private static final Pattern READONLY_QUALIFIER = Pattern.compile("\\breadonly\\b");
    private static final Map<String, Integer> COLOR_TARGET_FORMATS = Map.ofEntries(
            Map.entry("R8", VK10.VK_FORMAT_R8_UNORM),
            Map.entry("RGB8", VK10.VK_FORMAT_R8G8B8_UNORM),
            Map.entry("RGB8_SNORM", VK10.VK_FORMAT_R8G8B8_SNORM),
            Map.entry("RGBA8", VK10.VK_FORMAT_R8G8B8A8_UNORM),
            Map.entry("RGB10_A2", VK10.VK_FORMAT_A2B10G10R10_UNORM_PACK32),
            Map.entry("RGBA8_SNORM", VK10.VK_FORMAT_R8G8B8A8_SNORM),
            Map.entry("RGBA16", VK10.VK_FORMAT_R16G16B16A16_UNORM),
            Map.entry("R16F", VK10.VK_FORMAT_R16_SFLOAT),
            Map.entry("RGB16F", VK10.VK_FORMAT_R16G16B16_SFLOAT),
            Map.entry("RG16F", VK10.VK_FORMAT_R16G16_SFLOAT),
            Map.entry("RGBA16F", VK10.VK_FORMAT_R16G16B16A16_SFLOAT),
            Map.entry("R11F_G11F_B10F", VK10.VK_FORMAT_B10G11R11_UFLOAT_PACK32),
            Map.entry("R32F", VK10.VK_FORMAT_R32_SFLOAT));
    private static final Pattern FLOAT_LITERAL = Pattern.compile(
            "([+-]?(?:(?:\\d+(?:\\.\\d*)?)|(?:\\.\\d+))(?:[eE][+-]?\\d+)?)[fF]?");
    private static final Pattern SHADOW_SETTING = Pattern.compile(
            "(?m)^[\\t ]*const\\s+(int|float)\\s+(shadowMapResolution|shadowDistance|shadowNearPlane|shadowFarPlane|shadowIntervalSize|sunPathRotation|shadowDistanceRenderMul|entityShadowDistanceMul)\\s*=\\s*([^;]+);");
    private static final Pattern NOISE_TEXTURE_RESOLUTION = Pattern.compile(
            "\\bconst\\s+int\\s+noiseTextureResolution\\s*=\\s*([+-]?\\d+)\\s*;");
    private static final Pattern EYE_BRIGHTNESS_HALF_LIFE = Pattern.compile(
            "\\bconst\\s+float\\s+eyeBrightnessHalflife\\s*=\\s*([+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?)[fF]?\\s*;");
    private static final Pattern INTEGER_LITERAL = Pattern.compile("[+-]?\\d+");
    private static final String DEFAULT_SHADOW_FRAGMENT = """
            #version 120
            varying vec2 texcoord;
            varying vec4 glcolor;
            void main() {
                float alpha = texture2D(texture, texcoord).a * glcolor.a;
                if (alpha < alphaTestRef) {
                    discard;
                }
                gl_FragColor = vec4(1.0);
            }
            """;

    public record Program(String name, String source, Optional<String> vertexSource) {
    }

    private record Inspection(String shaderDirectory, boolean hasPostProcessing,
                              Set<String> terrainPrograms, boolean hasCloudFragment,
                              Set<String> entityPrograms, Set<String> particlePrograms, Set<String> weatherPrograms,
                              boolean hasBeaconBeamFragment, boolean hasLightningFragment,
                              boolean hasBasicFragment, boolean hasLineFragment, boolean hasGlintFragment,
                              boolean hasSkyBasicFragment, boolean hasSkyTexturedFragment,
                              boolean hasTexturedFragment, boolean hasTexturedLitFragment,
                              boolean hasHandFragment, boolean hasHandWaterFragment,
                              boolean hasDamagedBlockFragment, Set<String> blockPrograms) {
    }

    public static ShaderPack inspect(Path path) {
        return inspect(path, new ShaderPackConfiguration(Map.of(), 0));
    }

    public static ShaderPack inspect(Path path, ShaderPackConfiguration configuration) {
        String name = displayName(path);
        try {
            Inspection inspection = Files.isDirectory(path) ? inspectDirectory(path, configuration.dimension()) : inspectArchive(path, configuration.dimension());
            return new ShaderPack(path, name,
                    inspection == null ? null : inspection.shaderDirectory(),
                    inspection != null && inspection.hasPostProcessing(),
                    inspection == null ? Set.of() : inspection.terrainPrograms(),
                    inspection != null && inspection.hasCloudFragment(),
                    inspection == null ? Set.of() : inspection.entityPrograms(),
                    inspection == null ? Set.of() : inspection.particlePrograms(),
                    inspection == null ? Set.of() : inspection.weatherPrograms(),
                    inspection != null && inspection.hasBeaconBeamFragment(),
                    inspection != null && inspection.hasLightningFragment(),
                    inspection != null && inspection.hasBasicFragment(),
                    inspection != null && inspection.hasLineFragment(),
                    inspection != null && inspection.hasGlintFragment(),
                    inspection != null && inspection.hasSkyBasicFragment(),
                    inspection != null && inspection.hasSkyTexturedFragment(),
                    inspection != null && inspection.hasTexturedFragment(),
                    inspection != null && inspection.hasTexturedLitFragment(),
                    inspection != null && inspection.hasHandFragment(),
                    inspection != null && inspection.hasHandWaterFragment(),
                    inspection != null && inspection.hasDamagedBlockFragment(),
                    inspection == null ? Set.of() : inspection.blockPrograms(),
                    inspection == null
                            ? "No supported terrain, clouds, sky, entities, block entities, hand, damaged-block, particles, weather, beacon beam, lightning, basic, line, glint, textured, begin, prepare, deferred, composite, or final fragment programs were found."
                            : "Supported terrain, clouds, sky, entities, block entities, hand, damaged-block, particles, weather, beacon beam, lightning, basic, line, glint, textured, and/or post-processing fragment programs are available.", configuration);
        } catch (IOException | RuntimeException exception) {
            return new ShaderPack(path, name, null, false, Set.of(), false, Set.of(), Set.of(), Set.of(), false, false,
                    false, false, false, false, false, false, false, false, false, false,
                    Set.of(),
                    "Could not read pack: " + exception.getMessage(), configuration);
        }
    }

    public boolean supportsShaderPrograms() {
        return shaderDirectory != null;
    }

    public boolean hasTerrainFragment() {
        return !terrainPrograms.isEmpty() || hasTexturedLitFragment || hasTexturedFragment;
    }

    /** Resolves Iris' terrain fallback chain to the source program whose stages should execute. */
    public String terrainFallbackProgram(String requestedProgram) throws IOException {
        if (!TERRAIN_PROGRAMS.contains(requestedProgram)) return null;
        if (terrainPrograms.contains(requestedProgram) && hasEnabledProgramFragment(requestedProgram)) {
            return requestedProgram;
        }
        if (!requestedProgram.equals("gbuffers_terrain")
                && terrainPrograms.contains("gbuffers_terrain")
                && hasEnabledProgramFragment("gbuffers_terrain")) {
            return "gbuffers_terrain";
        }
        if (hasTexturedLitFragment && hasEnabledProgramFragment(TEXTURED_LIT_PROGRAM)) {
            return TEXTURED_LIT_PROGRAM;
        }
        if (hasTexturedFragment && hasEnabledProgramFragment(TEXTURED_PROGRAM)) {
            return TEXTURED_PROGRAM;
        }
        return null;
    }

    /** Returns the requested terrain route when any stage is available through Iris' fallback chain. */
    public String terrainRouteProgram(String requestedProgram) throws IOException {
        return terrainFallbackProgram(requestedProgram) == null ? null : requestedProgram;
    }

    public boolean hasShadowFragment() {
        Boolean cached = configuration.shadowFragment();
        if (cached != null) return cached;
        try {
            for (String programName : SHADOW_PROGRAMS) {
                if (readRawShader(programPath(programName + ".fsh")).isPresent() && isProgramEnabled(programName)) {
                    configuration.cacheShadowFragment(true);
                    return true;
                }
            }
            configuration.cacheShadowFragment(false);
            return false;
        } catch (IOException exception) {
            return false;
        }
    }

    public Optional<String> readShadowFragment() throws IOException {
        return readShadowFragment("shadow");
    }

    public Optional<String> readShadowFragment(String programName) throws IOException {
        return readShadowFragment(programName, false);
    }

    Optional<String> readShadowFragment(String programName, boolean customImages) throws IOException {
        if (!supportsShaderPrograms()) {
            return Optional.empty();
        }
        if (!SHADOW_PROGRAMS.contains(programName)) {
            throw new IOException("Unsupported Iris shadow program '" + programName + "'.");
        }
        String fileName = programName + ".fsh";
        Optional<String> source = readShader(fileName);
        if (source.isEmpty() && !programName.equals("shadow")) {
            fileName = "shadow.fsh";
            source = readShader(fileName);
        }
        if (source.isEmpty()) {
            return hasShadowFragment() ? Optional.of(DEFAULT_SHADOW_FRAGMENT) : Optional.empty();
        }
        return customImages ? readCustomImageStage(fileName) : Optional.of(expandIncludes(fileName, source.get()));
    }

    public boolean hasShadowWaterFragment() {
        try {
            return readRawShader(programPath("shadow_water.fsh")).isPresent() && isProgramEnabled("shadow_water");
        } catch (IOException exception) {
            return false;
        }
    }

    public Optional<String> readShadowWaterFragment() throws IOException {
        return readShadowFragment("shadow_water");
    }

    /** Selects the vertex stage from the same fallback program as the shadow fragment. */
    public Optional<String> readShadowVertex(String programName) throws IOException {
        return readShadowVertex(programName, false);
    }

    Optional<String> readShadowVertex(String programName, boolean customImages) throws IOException {
        if (!supportsShaderPrograms()) return Optional.empty();
        if (!SHADOW_PROGRAMS.contains(programName)) {
            throw new IOException("Unsupported Iris shadow program '" + programName + "'.");
        }
        String selected = programName;
        if (!programName.equals("shadow") && readShader(programName + ".fsh").isEmpty()) selected = "shadow";
        return customImages ? readCustomImageStage(selected + ".vsh") : readStage(selected + ".vsh");
    }

    public boolean hasDamagedBlockPipeline() {
        return hasDamagedBlockFragment || terrainPrograms.contains("gbuffers_terrain");
    }

    public Optional<String> readDamagedBlockFragment() throws IOException {
        return hasDamagedBlockFragment
                ? readColorDistanceFragment(DAMAGED_BLOCK_PROGRAM, true)
                : readTerrainFragment("gbuffers_terrain");
    }

    public Optional<String> readDamagedBlockVertex() throws IOException {
        return readStage(DAMAGED_BLOCK_PROGRAM + ".vsh");
    }

    public List<Program> readPrograms() throws IOException {
        if (!supportsShaderPrograms()) {
            throw new IOException(issue);
        }
        if (!hasPostProcessing) {
            return List.of();
        }

        List<Program> programs = new ArrayList<>();
        Set<String> availableFiles = listShaderFiles();
        for (String prefix : MULTI_PASS_PROGRAMS) {
            for (int suffix = 0; suffix <= MAX_PASS_SUFFIX; suffix++) {
                String programName = suffix == 0 ? prefix : prefix + suffix;
                String fileName = programName + ".fsh";
                if (availableFiles.contains(fileName)) {
                    Optional<String> source = readShader(fileName);
                    if (source.isPresent()) {
                        Optional<String> vertexSource = readExpandedVertexProgram(programName, availableFiles);
                        programs.add(new Program(programName, expandIncludes(
                                fileName, source.get()), vertexSource));
                    }
                }
            }
        }
        if (availableFiles.contains("final.fsh")) {
            Optional<String> source = readShader("final.fsh");
            if (source.isPresent()) {
                programs.add(new Program("final", expandIncludes(
                        "final.fsh", source.get()),
                        readExpandedVertexProgram("final", availableFiles)));
            }
        }

        return List.copyOf(programs);
    }

    private Optional<String> readExpandedVertexProgram(String programName, Set<String> availableFiles)
            throws IOException {
        String fileName = programName + ".vsh";
        if (!availableFiles.contains(fileName)) {
            return Optional.empty();
        }
        Optional<String> source = readShader(fileName);
        if (source.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(expandIncludes(fileName, source.get()));
    }

    public Map<Integer, ColorTargetSettings> readColorTargetSettings(
            int viewportWidth, int viewportHeight, int maxTextureSize) throws IOException {
        // Every compute stage and pipeline family asks for these; each read scans all pack sources.
        List<Integer> key = List.of(viewportWidth, viewportHeight, maxTextureSize);
        Map<Integer, ColorTargetSettings> cached = configuration.colorTargetSettings(key);
        if (cached != null) return cached;
        Map<Integer, ColorTargetSettings> settings = parseColorTargetSettings(viewportWidth, viewportHeight, maxTextureSize);
        configuration.cacheColorTargetSettings(key, settings);
        return settings;
    }

    private Map<Integer, ColorTargetSettings> parseColorTargetSettings(
            int viewportWidth, int viewportHeight, int maxTextureSize) throws IOException {
        Map<Integer, MutableColorTargetSettings> parsed = new HashMap<>();
        for (String fileName : listShaderFiles().stream().sorted().toList()) {
            if (!isGlslSource(fileName)) {
                continue;
            }
            Optional<String> source = readShader(fileName);
            if (source.isEmpty()) {
                continue;
            }
            String expanded = expandIncludes(fileName, source.get());
            parseColorTargetSettings(expanded.replaceAll("(?m)//[^\\r\\n]*", ""), parsed, fileName);
        }

        Optional<String> propertiesSource = readShader("shaders.properties");
        if (propertiesSource.isPresent()) {
            Properties properties = new Properties();
            try (StringReader reader = new StringReader(propertiesSource.get())) {
                properties.load(reader);
            } catch (IllegalArgumentException exception) {
                throw new IOException("Could not parse shaders.properties: " + exception.getMessage(), exception);
            }
            for (String key : properties.stringPropertyNames()) {
                Matcher sizeMatcher = COLOR_TARGET_SIZE_PROPERTY.matcher(key.trim());
                if (!sizeMatcher.matches()) {
                    continue;
                }
                int index = Integer.parseInt(sizeMatcher.group(1));
                if (index < 1 || index > MAX_COLOR_TARGET_INDEX) {
                    continue;
                }
                int[] size = parseColorTargetSize(properties.getProperty(key), index,
                        viewportWidth, viewportHeight, maxTextureSize);
                MutableColorTargetSettings target = parsed.computeIfAbsent(index,
                        ignored -> new MutableColorTargetSettings());
                target.width = size[0];
                target.height = size[1];
            }
        }

        Map<Integer, ColorTargetSettings> settings = new HashMap<>();
        parsed.forEach((index, value) -> {
            ColorTargetSettings defaults = ColorTargetSettings.defaults(index, viewportWidth, viewportHeight);
            settings.put(index, new ColorTargetSettings(
                    value.clearEachFrame == null || value.clearEachFrame,
                    value.clearColor == null ? defaults.clearColor() : value.clearColor,
                    value.width == null ? defaults.width() : value.width,
                    value.height == null ? defaults.height() : value.height,
                    value.format == null ? defaults.format() : value.format));
        });
        for (Map.Entry<Integer, ColorTargetSettings> entry : settings.entrySet()) {
            ColorTargetSettings target = entry.getValue();
            long byteSize = (long) target.width() * target.height() * ColorTargetSettings.formatSize(target.format());
            if (byteSize > Integer.MAX_VALUE) {
                throw new IOException("colortex" + entry.getKey()
                        + " is too large for VulkanMod's texture allocation limits.");
            }
        }
        return Map.copyOf(settings);
    }

    public ShadowSettings readShadowSettings() throws IOException {
        Map<String, String> values = new HashMap<>();
        for (String fileName : listShaderFiles().stream().filter(ShaderPack::isSupportedProgramFile).sorted().toList()) {
            Optional<String> source = readShader(fileName);
            if (source.isEmpty()) {
                continue;
            }
            // Iris reads line-start const directives even inside block comments (for example Sildur's sun path).
            String directives = expandIncludes(fileName, source.get()).replaceAll("(?m)//[^\\r\\n]*", "");
            Matcher matcher = SHADOW_SETTING.matcher(directives);
            while (matcher.find()) {
                values.putIfAbsent(matcher.group(2), matcher.group(3).trim());
            }
        }

        int resolution = values.containsKey("shadowMapResolution")
                ? parseShadowResolution(values.get("shadowMapResolution"))
                : ShadowSettings.DEFAULT_RESOLUTION;
        float distance = parseShadowFloat(values, "shadowDistance", ShadowSettings.DEFAULT_DISTANCE);
        float nearPlane = parseShadowFloat(values, "shadowNearPlane", ShadowSettings.DEFAULT_NEAR_PLANE);
        float farPlane = parseShadowFloat(values, "shadowFarPlane", ShadowSettings.DEFAULT_FAR_PLANE);
        float intervalSize = parseShadowFloat(values, "shadowIntervalSize", ShadowSettings.DEFAULT_INTERVAL_SIZE);
        float sunPathRotation = parseShadowFloat(values, "sunPathRotation", ShadowSettings.DEFAULT_SUN_PATH_ROTATION);
        float distanceRenderMultiplier = parseShadowFloat(values, "shadowDistanceRenderMul",
                ShadowSettings.DEFAULT_DISTANCE_RENDER_MULTIPLIER);
        float entityShadowDistanceMultiplier = parseShadowFloat(values, "entityShadowDistanceMul",
                ShadowSettings.DEFAULT_ENTITY_SHADOW_DISTANCE_MULTIPLIER);
        boolean shadowTranslucent = readBooleanProperty("shadowTranslucent", false);
        // Iris shaders.properties toggles; both default to rendering into the shadow map.
        boolean shadowEntities = readBooleanProperty("shadowEntities", true);
        boolean shadowBlockEntities = readBooleanProperty("shadowBlockEntities", true);
        try {
            return new ShadowSettings(resolution, distance, intervalSize, sunPathRotation, nearPlane, farPlane,
                    distanceRenderMultiplier, entityShadowDistanceMultiplier, shadowTranslucent,
                    shadowEntities, shadowBlockEntities);
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid Iris shadow setting: " + exception.getMessage(), exception);
        }
    }

    /** Collects shadowcolor attachments written by shadow programs or sampled by active fragment programs. */
    public Set<Integer> readShadowColorTargetIndices() throws IOException {
        Set<Integer> indices = new java.util.TreeSet<>();
        for (String file : stageFiles().stream().filter(name -> name.endsWith(".fsh")).sorted().toList()) {
            String program = file.substring(0, file.length() - 4);
            // Iris never loads disabled programs; Photon's DoF composite #errors when its option is off.
            if (!isProgramEnabled(program)) continue;
            Optional<String> source = configuration.customImages() ? readCustomImageStage(file) : readStage(file);
            if (source.isEmpty()) continue;
            String active = UnreachableGlslFunctions.removeUnreachable(
                    GlslPreprocessor.process(file, source.get()), "main");
            indices.addAll(ShadowColorSampler.indices(active));
            if (SHADOW_PROGRAMS.contains(program)) {
                indices.addAll(FragmentOutputs.parse(active).targets());
            }
        }
        if (indices.stream().anyMatch(index -> index > 1)) {
            throw new IOException("Shadow color targets 2..7 require Iris' HIGHER_SHADOWCOLOR feature, which Veyra does not advertise yet.");
        }
        if (hasShadowFragment()) indices.add(0);
        return Set.copyOf(indices);
    }

    /** Iris' endFlashShadows directive: End shadows follow the end flash instead of the sun or moon. */
    public boolean readEndFlashShadows() throws IOException {
        Properties properties = ShaderPackOptions.loadProperties(readShader("shaders.properties").orElse(""));
        return Boolean.parseBoolean(properties.getProperty("endFlashShadows", "false").strip());
    }

    /** Reads item.properties ids, preprocessed with the pack options like shaders.properties. */
    public ItemIdMap readItemIds() throws IOException {
        return ItemIdMap.parse(readIdProperties("item.properties"));
    }

    /** Reads entity.properties using the same shader-pack option environment as Iris. */
    public EntityIdMap readEntityIds() throws IOException {
        return EntityIdMap.parse(readIdProperties("entity.properties"));
    }

    /** Reads block.properties using the same shader-pack option environment as Iris. */
    public BlockIdMap readBlockIds() throws IOException {
        return BlockIdMap.parse(readIdProperties("block.properties"));
    }

    private String readIdProperties(String fileName) throws IOException {
        Optional<String> source = readRawShader(programPath(fileName));
        if (source.isEmpty()) {
            return "";
        }
        return GlslPreprocessor.properties(source.get(),
                readOptions().effective(configuration.options()));
    }

    /** Reads uniform./variable. definitions from the preprocessed shaders.properties. */
    public CustomUniforms readCustomUniforms() throws IOException {
        CustomUniforms uniforms = CustomUniforms.parse(readShader("shaders.properties").orElse(""));
        if (!uniforms.circularDefinitions().isEmpty()) {
            throw new IOException("Circular custom uniform dependencies: "
                    + String.join(", ", uniforms.circularDefinitions()));
        }
        return uniforms;
    }

    /** Iris defaults noisetex to 256 square pixels and exposes this shader-pack directive. */
    public int readNoiseTextureResolution() throws IOException {
        String properties = readShader("shaders.properties").orElse("");
        Matcher matcher = NOISE_TEXTURE_RESOLUTION.matcher(GLSL_COMMENTS.matcher(properties).replaceAll(""));
        if (!matcher.find()) {
            return 256;
        }
        int resolution;
        try {
            resolution = Integer.parseInt(matcher.group(1));
        } catch (NumberFormatException exception) {
            throw new IOException("noiseTextureResolution is outside the supported integer range.", exception);
        }
        if (resolution < 1 || resolution > 4096) {
            throw new IOException("noiseTextureResolution must be between 1 and 4096 for VulkanMod.");
        }
        return resolution;
    }

    /** Reads Iris' GLSL eye-brightness smoothing constant, defaulting to ten game ticks. */
    public float readEyeBrightnessHalflife() throws IOException {
        float halfLife = EyeBrightnessSmoother.DEFAULT_HALF_LIFE_TICKS;
        boolean found = false;
        for (String fileName : listShaderSourceFiles()) {
            String source = readRawShader(fileName).orElse("");
            Matcher matcher = EYE_BRIGHTNESS_HALF_LIFE.matcher(GLSL_COMMENTS.matcher(source).replaceAll(""));
            while (matcher.find()) {
                float parsed;
                try {
                    parsed = Float.parseFloat(matcher.group(1));
                } catch (NumberFormatException exception) {
                    throw new IOException("eyeBrightnessHalflife is outside the supported float range.", exception);
                }
                if (!Float.isFinite(parsed) || parsed < 0.0F) {
                    throw new IOException("eyeBrightnessHalflife must be finite and non-negative.");
                }
                if (found && Float.compare(halfLife, parsed) != 0) {
                    throw new IOException("The shader pack declares conflicting eyeBrightnessHalflife values.");
                }
                halfLife = parsed;
                found = true;
            }
        }
        return halfLife;
    }

    /** Iris' oldLighting directive (default false): keep vanilla directional block shading under this pack. */
    public boolean readOldLighting() throws IOException {
        return readBooleanProperty("oldLighting", false);
    }

    private boolean readBooleanProperty(String propertyName, boolean defaultValue) throws IOException {
        Optional<String> source = readShader("shaders.properties");
        if (source.isEmpty()) {
            return defaultValue;
        }
        Properties properties = new Properties();
        try (StringReader reader = new StringReader(source.get())) {
            properties.load(reader);
        } catch (IllegalArgumentException exception) {
            throw new IOException("Could not parse shaders.properties: " + exception.getMessage(), exception);
        }
        String value = properties.getProperty(propertyName);
        if (value == null) {
            return defaultValue;
        }
        String normalized = value.trim();
        if (normalized.equalsIgnoreCase("true")) {
            return true;
        }
        if (normalized.equalsIgnoreCase("false")) {
            return false;
        }
        throw new IOException(propertyName + " in shaders.properties must be true or false.");
    }

    private static int parseShadowResolution(String value) throws IOException {
        if (!INTEGER_LITERAL.matcher(value).matches()) {
            throw new IOException("shadowMapResolution must be an integer literal.");
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException exception) {
            throw new IOException("shadowMapResolution is outside the supported integer range.", exception);
        }
    }

    private static float parseShadowFloat(Map<String, String> values, String name, float defaultValue)
            throws IOException {
        String value = values.get(name);
        if (value == null) {
            return defaultValue;
        }
        Matcher matcher = FLOAT_LITERAL.matcher(value);
        if (!matcher.matches()) {
            throw new IOException(name + " must be a numeric GLSL literal.");
        }
        float parsed = Float.parseFloat(matcher.group(1));
        if (!Float.isFinite(parsed)) {
            throw new IOException(name + " must be finite.");
        }
        return parsed;
    }

    private static void parseColorTargetSettings(String source,
                                                 Map<Integer, MutableColorTargetSettings> settings,
                                                 String sourceFile) throws IOException {
        Matcher clearMatcher = COLOR_TARGET_CLEAR.matcher(source);
        while (clearMatcher.find()) {
            int index = colorTargetIndex(clearMatcher.group(1));
            if (index < 1 || index > MAX_COLOR_TARGET_INDEX) {
                continue;
            }
            boolean clear = Boolean.parseBoolean(clearMatcher.group(2));
            MutableColorTargetSettings target = settings.computeIfAbsent(index,
                    ignored -> new MutableColorTargetSettings());
            if (target.clearEachFrame != null && target.clearEachFrame != clear) {
                throw new IOException("Shader pack declares conflicting colortex" + index + "Clear values in "
                        + sourceFile + ".");
            }
            target.clearEachFrame = clear;
        }

        Matcher colorMatcher = COLOR_TARGET_CLEAR_COLOR.matcher(source);
        while (colorMatcher.find()) {
            int index = colorTargetIndex(colorMatcher.group(1));
            if (index < 1 || index > MAX_COLOR_TARGET_INDEX) {
                continue;
            }
            int color = parseClearColor(colorMatcher.group(2), index, sourceFile);
            MutableColorTargetSettings target = settings.computeIfAbsent(index,
                    ignored -> new MutableColorTargetSettings());
            if (target.clearColor != null && target.clearColor != color) {
                throw new IOException("Shader pack declares conflicting colortex" + index + "ClearColor values in "
                        + sourceFile + ".");
            }
            target.clearColor = color;
        }

        Matcher formatMatcher = COLOR_TARGET_FORMAT.matcher(source);
        while (formatMatcher.find()) {
            setColorTargetFormat(settings, colorTargetIndex(formatMatcher.group(1)),
                    formatMatcher.group(2), sourceFile);
        }
    }

    private static int colorTargetIndex(String name) {
        name = name.toLowerCase(java.util.Locale.ROOT);
        return name.startsWith("colortex") ? Integer.parseInt(name.substring(8)) : GeometryColorSamplers.LEGACY.indexOf(name);
    }

    private static void setColorTargetFormat(Map<Integer, MutableColorTargetSettings> settings,
                                             int index, String declaredFormat, String sourceFile) throws IOException {
        if (index < 0 || index > MAX_COLOR_TARGET_INDEX) {
            return;
        }
        String formatName = declaredFormat.toUpperCase(java.util.Locale.ROOT);
        Integer format = COLOR_TARGET_FORMATS.get(formatName);
        if (format == null) {
            throw new IOException("Unsupported colortex" + index + "Format '" + formatName
                    + "' in " + sourceFile + ". Supported formats: "
                    + String.join(", ", COLOR_TARGET_FORMATS.keySet().stream().sorted().toList()) + ".");
        }
        MutableColorTargetSettings target = settings.computeIfAbsent(index,
                ignored -> new MutableColorTargetSettings());
        if (target.format != null && target.format != format) {
            throw new IOException("Shader pack declares conflicting colortex" + index + "Format values in "
                    + sourceFile + ".");
        }
        target.format = format;
    }

    private static int[] parseColorTargetSize(String value, int index, int viewportWidth,
                                              int viewportHeight, int maxTextureSize) throws IOException {
        String[] dimensions = value.trim().split("\\s+");
        if (dimensions.length != 2) {
            throw new IOException("size.buffer.colortex" + index + " in shaders.properties must contain width and height.");
        }
        return new int[]{
                parseColorTargetDimension(dimensions[0], viewportWidth, maxTextureSize, index, "width"),
                parseColorTargetDimension(dimensions[1], viewportHeight, maxTextureSize, index, "height")};
    }

    private static int parseColorTargetDimension(String value, int viewportDimension, int maxTextureSize,
                                                 int index, String axis) throws IOException {
        try {
            boolean relative = value.contains(".") || value.contains("e") || value.contains("E");
            double dimension = relative
                    ? Math.max(1L, Math.round(Double.parseDouble(value) * viewportDimension))
                    : Long.parseLong(value);
            if (!Double.isFinite(dimension) || dimension < 1 || dimension > maxTextureSize) {
                throw new IOException("size.buffer.colortex" + index + " " + axis
                        + " must resolve to a positive value no larger than " + maxTextureSize + ".");
            }
            return (int) dimension;
        } catch (NumberFormatException exception) {
            throw new IOException("size.buffer.colortex" + index + " has an invalid " + axis + " value '" + value + "'.",
                    exception);
        }
    }

    private static int parseClearColor(String componentsText, int index, String sourceFile) throws IOException {
        String[] components = componentsText.split(",");
        if (components.length != 1 && components.length != 4) {
            throw new IOException("colortex" + index + "ClearColor in " + sourceFile
                    + " must use vec4(value) or vec4(red, green, blue, alpha).");
        }

        int[] channels = new int[4];
        for (int component = 0; component < components.length; component++) {
            Matcher matcher = FLOAT_LITERAL.matcher(components[component].trim());
            if (!matcher.matches()) {
                throw new IOException("colortex" + index + "ClearColor in " + sourceFile
                        + " must use numeric float literals.");
            }
            float value = Float.parseFloat(matcher.group(1));
            if (!Float.isFinite(value)) {
                throw new IOException("colortex" + index + "ClearColor in " + sourceFile
                        + " contains a non-finite value.");
            }
            int channel = Math.round(Math.clamp(value, 0.0F, 1.0F) * 255.0F);
            if (components.length == 1) {
                java.util.Arrays.fill(channels, channel);
            } else {
                channels[component] = channel;
            }
        }
        return channels[3] << 24 | channels[0] << 16 | channels[1] << 8 | channels[2];
    }

    private static boolean isGlslSource(String fileName) {
        String lower = fileName.toLowerCase(java.util.Locale.ROOT);
        return lower.endsWith(".fsh") || lower.endsWith(".vsh") || lower.endsWith(".gsh")
                || lower.endsWith(".glsl") || lower.endsWith(".csh")
                || lower.endsWith(".tcs") || lower.endsWith(".tes");
    }

    private static final class MutableColorTargetSettings {
        private Boolean clearEachFrame;
        private Integer clearColor;
        private Integer width;
        private Integer height;
        private Integer format;
    }

    public Optional<String> readTerrainFragment() throws IOException {
        return readTerrainFragment("gbuffers_terrain");
    }

    public Optional<String> readTerrainFragment(String programName) throws IOException {
        if (!supportsShaderPrograms() || !terrainPrograms.contains(programName)) {
            return Optional.empty();
        }
        String fileName = programName + ".fsh";
        Optional<String> source = readShader(fileName);
        if (source.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(expandIncludes(fileName, source.get()));
    }

    public Optional<String> readCloudFragment() throws IOException {
        if (!supportsShaderPrograms() || !hasCloudFragment) {
            return Optional.empty();
        }
        String fileName = "gbuffers_clouds.fsh";
        Optional<String> source = readShader(fileName);
        if (source.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(expandIncludes(fileName, source.get()));
    }

    public Optional<String> readCloudVertex() throws IOException {
        if (!supportsShaderPrograms() || !hasCloudFragment) {
            return Optional.empty();
        }
        String fileName = "gbuffers_clouds.vsh";
        Optional<String> source = readShader(fileName);
        if (source.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(expandIncludes(fileName, source.get()));
    }

    public boolean hasEntityFragment() {
        return !entityPrograms.isEmpty() || hasTexturedLitFragment || hasTexturedFragment;
    }

    public boolean supportsHandPipeline() {
        return hasHandFragment || hasHandWaterFragment || hasTexturedLitFragment || hasTexturedFragment;
    }

    public boolean hasEnabledHandFragment() throws IOException {
        return hasHandFragment(HAND_PROGRAM);
    }

    public boolean hasEnabledHandWaterFragment() throws IOException {
        return hasHandFragment(HAND_WATER_PROGRAM);
    }

    /** Returns whether the pack contains an enabled fragment for this Iris program. */
    public boolean hasEnabledProgramFragment(String programName) throws IOException {
        return readRawShader(programPath(programName + ".fsh")).isPresent() && isProgramEnabled(programName);
    }

    /** Returns whether any of the discovered programs has an enabled fragment stage. */
    public boolean hasEnabledProgramFragment(Set<String> programNames) throws IOException {
        for (String programName : programNames) {
            if (hasEnabledProgramFragment(programName)) return true;
        }
        return false;
    }

    private boolean hasHandFragment(String programName) throws IOException {
        return (HAND_PROGRAM.equals(programName) && hasHandFragment
                || HAND_WATER_PROGRAM.equals(programName) && hasHandWaterFragment)
                && hasEnabledProgramFragment(programName);
    }

    public boolean supportsBlockEntityPipeline() {
        return !blockPrograms.isEmpty() || terrainPrograms.contains("gbuffers_terrain")
                || hasTexturedLitFragment || hasTexturedFragment;
    }

    /** Selects the Iris text program used by block-entity text or ordinary world text. */
    public String blockTextProgram(boolean blockEntityText) throws IOException {
        if (blockEntityText && blockPrograms.contains("gbuffers_block_translucent")) {
            return "gbuffers_block_translucent";
        }
        if (blockPrograms.contains("gbuffers_block") && hasEnabledProgramFragment("gbuffers_block")) {
            return "gbuffers_block";
        }
        if (terrainPrograms.contains("gbuffers_terrain") && hasEnabledProgramFragment("gbuffers_terrain")) {
            return "gbuffers_terrain";
        }
        if (hasTexturedLitFragment && hasEnabledProgramFragment(TEXTURED_LIT_PROGRAM)) {
            return TEXTURED_LIT_PROGRAM;
        }
        return hasTexturedFragment && hasEnabledProgramFragment(TEXTURED_PROGRAM) ? TEXTURED_PROGRAM : null;
    }

    public Optional<String> readBlockFragment(String programName) throws IOException {
        if (!supportsShaderPrograms()) {
            return Optional.empty();
        }
        boolean supported = blockPrograms.contains(programName)
                || terrainPrograms.contains(programName)
                || TEXTURED_LIT_PROGRAM.equals(programName) && hasTexturedLitFragment
                || TEXTURED_PROGRAM.equals(programName) && hasTexturedFragment;
        if (!supported) {
            return Optional.empty();
        }
        String fileName = programName + ".fsh";
        Optional<String> source = readShader(fileName);
        if (source.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(expandIncludes(fileName, source.get()));
    }

    /** Iris selects BlockTrans for sign text even when its regular translucent pass is disabled. */
    public Optional<String> readBlockTextFragment(String programName) throws IOException {
        if (!"gbuffers_block_translucent".equals(programName)) return readBlockFragment(programName);
        if (!supportsShaderPrograms() || !blockPrograms.contains(programName)) return Optional.empty();
        String fileName = programName + ".fsh";
        Optional<String> source = readShader(fileName, true);
        return source.isPresent() ? Optional.of(expandIncludes(fileName, source.get())) : Optional.empty();
    }

    public Optional<String> readHandFragment(String programName) throws IOException {
        if (!supportsShaderPrograms()
                || (!HAND_PROGRAM.equals(programName) && !HAND_WATER_PROGRAM.equals(programName)
                && !hasGeometryFallbackFragment(programName))) {
            return Optional.empty();
        }
        String fileName = programName + ".fsh";
        Optional<String> source = readShader(fileName);
        if (source.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(expandIncludes(fileName, source.get()));
    }

    public Optional<String> readEntityFragment(String programName) throws IOException {
        if (!supportsShaderPrograms()
                || (!entityPrograms.contains(programName) && !hasGeometryFallbackFragment(programName))) {
            return Optional.empty();
        }
        String fileName = programName + ".fsh";
        Optional<String> source = readShader(fileName);
        if (source.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(expandIncludes(fileName, source.get()));
    }

    public boolean hasParticleFragment() {
        return !particlePrograms.isEmpty() || hasTexturedLitFragment || hasTexturedFragment;
    }

    public Optional<String> readParticleFragment(String programName) throws IOException {
        if (!supportsShaderPrograms()
                || (!particlePrograms.contains(programName) && !hasGeometryFallbackFragment(programName))) {
            return Optional.empty();
        }
        String fileName = programName + ".fsh";
        Optional<String> source = readShader(fileName);
        if (source.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(expandIncludes(fileName, source.get()));
    }

    public boolean hasWeatherFragment() {
        return !weatherPrograms.isEmpty() || hasTexturedLitFragment || hasTexturedFragment;
    }

    public Optional<String> readWeatherFragment(String programName) throws IOException {
        if (!supportsShaderPrograms()
                || (!weatherPrograms.contains(programName) && !hasGeometryFallbackFragment(programName))) {
            return Optional.empty();
        }
        String fileName = programName + ".fsh";
        Optional<String> source = readShader(fileName);
        if (source.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(expandIncludes(fileName, source.get()));
    }

    public Optional<String> readBeaconBeamFragment() throws IOException {
        if (!supportsShaderPrograms() || !hasBeaconBeamFragment) {
            return Optional.empty();
        }
        String fileName = BEACON_BEAM_PROGRAM + ".fsh";
        Optional<String> source = readShader(fileName);
        if (source.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(expandIncludes(fileName, source.get()));
    }

    public Optional<String> readBeaconBeamVertex() throws IOException {
        if (!supportsShaderPrograms()) return Optional.empty();
        return readStage(BEACON_BEAM_PROGRAM + ".vsh");
    }

    public Optional<String> readLightningFragment() throws IOException {
        if (!supportsShaderPrograms() || !hasLightningFragment) {
            return Optional.empty();
        }
        String fileName = LIGHTNING_PROGRAM + ".fsh";
        Optional<String> source = readShader(fileName);
        if (source.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(expandIncludes(fileName, source.get()));
    }

    public Optional<String> readBasicFragment() throws IOException {
        return readColorDistanceFragment(BASIC_PROGRAM, hasBasicFragment);
    }

    public Optional<String> readLineFragment() throws IOException {
        return readColorDistanceFragment(LINE_PROGRAM, hasLineFragment);
    }

    public Optional<String> readGlintFragment() throws IOException {
        return hasGlintFragment
                ? readColorDistanceFragment(GLINT_PROGRAM, true)
                : readTexturedFragment();
    }

    public Optional<String> readSkyBasicFragment() throws IOException {
        return hasSkyBasicFragment
                ? readColorDistanceFragment(SKY_BASIC_PROGRAM, true)
                : readBasicFragment();
    }

    public Optional<String> readSkyTexturedFragment() throws IOException {
        return hasSkyTexturedFragment
                ? readColorDistanceFragment(SKY_TEXTURED_PROGRAM, true)
                : readTexturedFragment();
    }

    public Optional<String> readTexturedFragment() throws IOException {
        return readColorDistanceFragment(TEXTURED_PROGRAM, hasTexturedFragment);
    }

    private boolean hasGeometryFallbackFragment(String programName) {
        return (TEXTURED_LIT_PROGRAM.equals(programName) && hasTexturedLitFragment)
                || (TEXTURED_PROGRAM.equals(programName) && hasTexturedFragment);
    }

    private Optional<String> readColorDistanceFragment(String programName, boolean present) throws IOException {
        if (!supportsShaderPrograms() || !present) {
            return Optional.empty();
        }
        String fileName = programName + ".fsh";
        Optional<String> source = readShader(fileName);
        if (source.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(expandIncludes(fileName, source.get()));
    }

    private Set<String> listShaderFiles() throws IOException {
        if (Files.isDirectory(path)) {
            Path shaders = path.resolve(shaderDirectory);
            try (var entries = Files.walk(shaders, 2)) {
                return entries.filter(Files::isRegularFile)
                        .filter(entry -> entry.getParent().equals(shaders) || entry.getParent().equals(shaders.resolve("world" + configuration.dimension())))
                        .map(entry -> entry.getFileName().toString())
                        .collect(java.util.stream.Collectors.toUnmodifiableSet());
            }
        }

        String prefix = shaderDirectory + "/";
        Set<String> files = new HashSet<>();
        try (ZipFile zip = new ZipFile(path.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (!entry.isDirectory() && entry.getName().startsWith(prefix)) {
                    String fileName = entry.getName().substring(prefix.length());
                    String local = dimensionFile(fileName, configuration.dimension());
                    if (local != null) files.add(local);
                }
            }
        }
        return Set.copyOf(files);
    }

    private List<String> listShaderSourceFiles() throws IOException {
        if (Files.isDirectory(path)) {
            Path shaders = path.resolve(shaderDirectory);
            try (var entries = Files.walk(shaders)) {
                return entries.filter(Files::isRegularFile)
                        .map(shaders::relativize)
                        .map(relative -> relative.toString().replace('\\', '/'))
                        .filter(ShaderPack::isGlslSource)
                        .sorted()
                        .toList();
            }
        }

        String prefix = shaderDirectory + "/";
        try (ZipFile zip = new ZipFile(path.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            List<String> files = new ArrayList<>();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory() || !entry.getName().startsWith(prefix)) {
                    continue;
                }
                String fileName = entry.getName().substring(prefix.length());
                if (isGlslSource(fileName)) {
                    files.add(fileName);
                }
            }
            return files.stream().sorted().toList();
        }
    }

    private static String dimensionFile(String path, int dimension) {
        if (!path.contains("/")) return path;
        String prefix = "world" + dimension + "/";
        if (path.startsWith(prefix) && !path.substring(prefix.length()).contains("/")) return path.substring(prefix.length());
        return null;
    }

    public ShaderPackOptions readOptions() throws IOException {
        if (configuration.definitions() != null) return configuration.definitions();
        Map<String, String> sources = new java.util.LinkedHashMap<>();
        int total = 0;
        List<String> files = listShaderSourceFiles();
        if (files.size() > 4096) throw new IOException("Too many shader source files for option discovery.");
        java.util.ArrayDeque<String> pending = new java.util.ArrayDeque<>(files);
        Set<String> seen = new HashSet<>();
        Pattern include = Pattern.compile("(?m)^[\\t ]*#[\\t ]*include[\\t ]+(?:\"([^\"]+)\"|<([^>]+)>)");
        while (!pending.isEmpty()) {
            String file = pending.removeFirst();
            if (!seen.add(file)) continue;
            if (seen.size() > 4096) throw new IOException("Too many reachable shader include files.");
            Optional<String> raw = readRawShader(file);
            if (raw.isEmpty()) continue; // Missing files in inactive branches are handled during preprocessing.
            String source = raw.get();
            total += source.length();
            if (total > 16 * 1024 * 1024) throw new IOException("Shader option sources exceed 16 MiB.");
            sources.put(file, source);
            Matcher matcher = include.matcher(ShaderSource.maskBlockAndLineComments(source));
            while (matcher.find()) pending.addLast(ShaderIncludes.resolve(file, matcher.group(1) != null ? matcher.group(1) : matcher.group(2)));
        }
        String properties = readRawShader("shaders.properties").orElse("");
        String language = readRawShader("lang/en_US.lang").orElse("");
        ShaderPackOptions definitions = ShaderPackOptions.parse(sources, properties, language);
        ShaderPackOptions resolved = ShaderPackOptions.parse(sources, GlslPreprocessor.properties(properties,
                featureOptions(definitions.effective(configuration.options()))), language);
        configuration.cacheDefinitions(resolved);
        return resolved;
    }

    public Set<String> stageFiles() throws IOException {
        return listShaderFiles().stream().filter(name -> name.matches("[A-Za-z0-9_]+\\.(?:fsh|vsh|gsh|tcs|tes|csh)"))
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    public List<String> activeComputeStageFiles() throws IOException {
        return activeComputeStageFiles(null);
    }

    public boolean hasComputeStageFiles() throws IOException {
        return stageFiles().stream().anyMatch(name -> name.endsWith(".csh"));
    }

    /** Returns active compute files for one composite pass family, in Iris pass/component order. */
    public List<String> activeComputeStageFiles(String programFamily) throws IOException {
        if (programFamily != null && !programFamily.matches("[A-Za-z_][A-Za-z0-9_]*")) {
            throw new IllegalArgumentException("Invalid compute program family: " + programFamily);
        }
        List<String> active = new ArrayList<>();
        Comparator<String> order = Comparator.comparingInt((String file) -> computeStageFamilyOrder(file))
                .thenComparingInt(ShaderPack::computePassIndex)
                .thenComparingInt(ShaderPack::computeComponentIndex)
                .thenComparing(Comparator.naturalOrder());
        Set<String> shaderFiles = stageFiles();
        for (String file : shaderFiles.stream().filter(name -> name.endsWith(".csh")).sorted(order).toList()) {
            if (!isReachableShadowComponent(file, shaderFiles)) continue;
            if (programFamily != null && !computeStageFamily(file).equals(programFamily)) continue;
            String program = file.substring(0, file.length() - 4);
            String parent = program.replaceFirst("_[a-z]+$", "");
            if (isProgramEnabled(parent)) active.add(file);
        }
        return List.copyOf(active);
    }

    private static boolean isReachableShadowComponent(String file, Set<String> shaderFiles) {
        if (!file.matches("shadow_[a-z]\\.csh")) return true;
        char component = file.charAt("shadow_".length());
        for (char previous = 'a'; previous < component; previous++) {
            if (!shaderFiles.contains("shadow_" + previous + ".csh")) return false;
        }
        return true;
    }

    private static String computeStageFamily(String file) {
        String program = computeProgramName(file);
        // Iris has no numbered pre-shadow compute programs.
        if (program.matches("shadow[0-9]+")) return program;
        int suffix = trailingDigitsStart(program);
        return program.substring(0, suffix);
    }

    private static int computeStageFamilyOrder(String file) {
        return switch (computeStageFamily(file)) {
            case "setup" -> 0;
            case "shadow" -> 1;
            case "begin" -> 2;
            case "shadowcomp" -> 3;
            case "prepare" -> 4;
            case "deferred" -> 5;
            case "composite" -> 6;
            case "final" -> 7;
            default -> Integer.MAX_VALUE;
        };
    }

    private static int computePassIndex(String file) {
        String program = computeProgramName(file);
        int suffix = trailingDigitsStart(program);
        if (suffix == program.length()) return 0;
        try {
            return Integer.parseInt(program.substring(suffix));
        } catch (NumberFormatException ignored) {
            return Integer.MAX_VALUE;
        }
    }

    private static int computeComponentIndex(String file) {
        String program = file.substring(0, file.length() - ".csh".length());
        int separator = program.length() - 2;
        if (separator < 0 || program.charAt(separator) != '_') return 0;
        char component = program.charAt(separator + 1);
        return component >= 'a' && component <= 'z' ? component - 'a' + 1 : 0;
    }

    private static String computeProgramName(String file) {
        String program = file.substring(0, file.length() - ".csh".length());
        if (program.length() >= 2) {
            int separator = program.length() - 2;
            char component = program.charAt(separator + 1);
            if (program.charAt(separator) == '_' && component >= 'a' && component <= 'z') {
                return program.substring(0, separator);
            }
        }
        return program;
    }

    private static int trailingDigitsStart(String value) {
        int suffix = value.length();
        while (suffix > 0) {
            char character = value.charAt(suffix - 1);
            if (character < '0' || character > '9') break;
            suffix--;
        }
        return suffix;
    }

    public GeometryBlendSettings readGeometryBlendSettings(String program) throws IOException {
        return GeometryBlendSettings.read(ShaderPackOptions.loadProperties(readShader("shaders.properties").orElse("")), program);
    }

    /** Reads active Iris image declarations after the selected profile and dimension options are applied. */
    public ShaderPackImageProperties readImageProperties() throws IOException {
        return ShaderPackImageProperties.parse(readShader("shaders.properties").orElse(""));
    }

    /** Reads Iris storage-buffer allocations after the selected profile and dimension options are applied. */
    public ShaderPackStorageBufferProperties readStorageBufferProperties() throws IOException {
        return ShaderPackStorageBufferProperties.parse(readShader("shaders.properties").orElse(""));
    }

    /** Reads active Iris custom texture aliases after shader-pack options and profiles are applied. */
    public ShaderPackCustomTextureProperties readCustomTextureProperties() throws IOException {
        ShaderPackCustomTextureProperties cached = configuration.customTextureProperties();
        if (cached != null) return cached;
        ShaderPackCustomTextureProperties parsed = ShaderPackCustomTextureProperties.parse(
                readShader("shaders.properties").orElse(""));
        configuration.cacheCustomTextureProperties(parsed);
        return parsed;
    }

    private static final Pattern EXPLICIT_FLIP = Pattern.compile("flip\\.([A-Za-z0-9_]+)\\." + COLOR_TARGET_NAME);

    /**
     * Iris {@code flip.<program>.<buffer> = true|false}: after that program, swap the buffer's read and write
     * sides even if the program did not draw to it, or keep them when it did. Photon flips colortex6 after
     * composite1 so the next frame's ambient-occlusion pass reads its own history, not the fog it shares with.
     */
    public Map<String, Map<Integer, Boolean>> readExplicitFlips() throws IOException {
        Properties properties = ShaderPackOptions.loadProperties(readShader("shaders.properties").orElse(""));
        Map<String, Map<Integer, Boolean>> flips = new HashMap<>();
        for (String key : properties.stringPropertyNames()) {
            Matcher flip = EXPLICIT_FLIP.matcher(key.strip());
            if (!flip.matches()) continue;
            int index = colorTargetIndex(flip.group(2));
            if (index < 0 || index > MAX_COLOR_TARGET_INDEX) continue;
            String value = properties.getProperty(key).strip();
            if (!value.equals("true") && !value.equals("false")) continue;
            flips.computeIfAbsent(flip.group(1), ignored -> new HashMap<>()).put(index, Boolean.parseBoolean(value));
        }
        Map<String, Map<Integer, Boolean>> result = new HashMap<>();
        flips.forEach((program, buffers) -> result.put(program, Map.copyOf(buffers)));
        return Map.copyOf(result);
    }

    /** Reject requirements that this backend cannot execute, before allocating GPU resources. */
    public void validatePipelineCapabilities() throws IOException {
        // A configuration is an immutable source snapshot, so one successful pass covers every later
        // pipeline rebuild of it (Photon's full validation takes seconds on the render thread).
        if (configuration.capabilitiesValidated()) return;
        Properties properties = ShaderPackOptions.loadProperties(readShader("shaders.properties").orElse(""));
        readCustomTextureProperties();
        readCustomUniforms();
        String required = properties.getProperty("iris.features.required", "").strip();
        Set<String> supportedFeatures = supportedFeatures();
        List<String> unsupportedFeatures = java.util.Arrays.stream(required.split("\\s+")).filter(name -> !name.isEmpty())
                .filter(name -> !supportedFeatures.contains(name.toUpperCase(java.util.Locale.ROOT))).toList();
        if (!unsupportedFeatures.isEmpty()) {
            throw new IOException("This pack requires Iris features not implemented by Veyra: " + String.join(" ", unsupportedFeatures));
        }
        validateComputeDispatchTiming();
        if (configuration.customImages()) validateShadowComputeCapabilities();
        validateVertexStorageBufferCapabilities();
        for (String program : TERRAIN_PROGRAMS.stream().sorted().toList()) {
            if (!isProgramEnabled(program) || !terrainPrograms.contains(program)) continue;
            Optional<String> vertex = readStage(program + ".vsh");
            if (vertex.isEmpty()) continue;
            Optional<String> fragment = readTerrainFragment(program);
            if (fragment.isPresent()) {
                String vertexSource = vertex.get(), fragmentSource = fragment.get();
                if (configuration.customImages()) {
                    var images = readImageProperties();
                    vertexSource = ShaderPackImageBindings.prepare(program + ".vsh", vertexSource, images).source();
                    fragmentSource = ShaderPackImageBindings.prepare(program + ".fsh", fragmentSource, images).source();
                }
                Map<String, TerrainVertexShaderAdapter.PackVarying> descriptions =
                        TerrainVertexShaderAdapter.describeVaryings(program, vertexSource);
                Set<Integer> freeOutputLocations = TerrainShaderAdapter.unusedTerrainVertexOutputs(
                        fragmentSource, descriptions);
                Map<String, TerrainVertexShaderAdapter.PackVarying> varyings =
                        TerrainVertexShaderAdapter.validateAndGetVaryings(program, vertexSource, freeOutputLocations);
                TerrainShaderAdapter.validatePackVaryingLinks(program, fragmentSource, varyings);
            }
        }
        validateShadowTerrainVertexCapabilities();
        validateBasicLineCapabilities();
        validateSkyBasicCapabilities();
        validateBeaconBeamCapabilities();
        validateLightningVertexCapabilities();
        validateSkyTexturedVertexCapabilities();
        validateTexturedVertexCapabilities();
        validateWeatherVertexCapabilities();
        if (hasGlintFragment() && readStage(GLINT_PROGRAM + ".vsh").isEmpty()) {
            String fragment = readGlintFragment().orElseThrow(
                    () -> new IOException("The pack no longer contains an armor-glint fragment shader."));
            String activeFragment = GlslPreprocessor.process(GLINT_PROGRAM + ".fsh", fragment);
            FragmentOutputs.parse(activeFragment);
            readGeometryBlendSettings(GLINT_PROGRAM);
            TextureColorDistanceShaderAdapter.adaptFragment(fragment, GLINT_PROGRAM, false);
        }
        for (String file : stageFiles().stream().sorted().toList()) {
            int dot = file.lastIndexOf('.');
            String program = file.substring(0, dot);
            String extension = file.substring(dot + 1);
            // Iris allows suffixed compute stages belonging to one parent program.
            String parent = extension.equals("csh") ? program.replaceFirst("_[a-z]+$", "") : program;
            // Colorwheel adds optional Flywheel-only programs that Veyra has no draw route for.
            // They remain inert here, as they do when Colorwheel itself is not installed.
            if (IGNORED_IRIS_PROGRAMS.contains(parent) || parent.startsWith("clrwl_")) continue;
            if (!isProgramEnabled(parent)) continue;
            if (configuration.customImages() && Set.of("vsh", "fsh").contains(extension)
                    && !TERRAIN_PROGRAMS.contains(program) && !SHADOW_PROGRAMS.contains(program)) {
                var images = ShaderPackImageBindings.prepare(
                        file, readCustomImageStage(file).orElseThrow(), readImageProperties());
                if (!images.resources().isEmpty()) {
                    boolean basicLineStage = Set.of(BASIC_PROGRAM, LINE_PROGRAM).contains(program);
                    boolean texturedFragment = program.equals(TEXTURED_PROGRAM) && extension.equals("fsh");
                    boolean entityFragment = extension.equals("fsh") && isNativeEntityFragment(program);
                    boolean postFragment = extension.equals("fsh") && isPostProcessingProgram(program);
                    if (!program.equals("gbuffers_clouds") && !basicLineStage && !texturedFragment
                            && !entityFragment && !postFragment) {
                        throw new IOException("Custom images for " + file + " are not integrated yet.");
                    }
                    if ((basicLineStage || texturedFragment || entityFragment || postFragment)
                            && images.resources().stream().anyMatch(ComputeShaderAdapter.OpaqueResource::storageImage)) {
                        throw new IOException(program
                                + " cannot write graphics storage images through Minecraft's native RenderPipeline.");
                    }
                    if (program.equals("gbuffers_clouds") && extension.equals("fsh")) {
                        Set<String> customSamplers = images.resources().stream()
                                .filter(resource -> !resource.storageImage()).map(ComputeShaderAdapter.OpaqueResource::name)
                                .collect(java.util.stream.Collectors.toUnmodifiableSet());
                        CloudShaderAdapter.adapt(images.source(), List.of(), 2,
                                customSamplers);
                    }
                }
            }
            if (extension.equals("vsh") && program.startsWith("gbuffers_")
                    && !program.equals("gbuffers_clouds")
                    && (readRawShader(programPath(program + ".fsh")).isPresent()
                            || program.equals(SKY_BASIC_PROGRAM) && hasBasicFragment
                            || program.equals(WEATHER_PROGRAMS.getFirst()) && hasWeatherFragment())) {
                if (TERRAIN_PROGRAMS.contains(program)) {
                    // Terrain VSH signatures, capacity, and fragment links were checked above with
                    // locations freed by unused VulkanMod outputs.
                } else if (program.equals("gbuffers_armor_glint")) {
                    String vertexSource = readStage(file).orElseThrow(
                            () -> new IOException("The pack no longer contains " + file + "."));
                    String fragmentProgram = hasGlintFragment() ? program : "gbuffers_textured";
                    String fragmentSource = readGlintFragment().orElseThrow(
                            () -> new IOException("The pack no longer contains an armor-glint fragment shader."));
                    GlintVertexShaderAdapter.link(null, vertexSource, fragmentSource, fragmentProgram,
                            hasShadowFragment(), false);
                } else if (program.equals(BASIC_PROGRAM) || program.equals(LINE_PROGRAM)) {
                    // The leash/line vertex formats and cross-stage varyings were checked above.
                } else if (program.equals(SKY_BASIC_PROGRAM)) {
                    // The three native sky pipeline formats and their cross-stage links were checked above.
                } else if (program.equals(BEACON_BEAM_PROGRAM)) {
                    // The beacon vertex/fragment interface was linked and its outputs validated above.
                } else if (program.equals(LIGHTNING_PROGRAM)) {
                    // The Position/Color lightning format and linked fragment inputs were checked above.
                } else if (program.equals(SKY_TEXTURED_PROGRAM)) {
                    // Both Position/Tex and Position/Tex/Color sky formats were checked above.
                } else if (program.equals(TEXTURED_PROGRAM)) {
                    // The world-border Position/Tex format and linked fragment inputs were checked above.
                } else if (program.equals(WEATHER_PROGRAMS.getFirst())) {
                    // The particle format and the weather/fallback fragment interface were checked above.
                } else if (particlePrograms.contains(program)) {
                    String vertexSource = readStage(file).orElseThrow(
                            () -> new IOException("The pack no longer contains " + file + "."));
                    String fragment = readParticleFragment(program).orElseThrow(
                            () -> new IOException("The pack no longer contains " + program + ".fsh."));
                    validateTextureVertexProgram(program, program, fragment, vertexSource,
                            BasicVertexShaderAdapter.Format.WEATHER, null);
                    readGeometryBlendSettings(program);
                } else if (isEntityVertexProgram(program)) {
                    String vertexSource = readStage(file).orElseThrow(
                            () -> new IOException("The pack no longer contains " + file + "."));
                    validateEntityVertexProgram(program, vertexSource);
                } else {
                    throw new IOException("Cannot execute " + file
                            + ": custom vertex shaders for this gbuffers program are not implemented by Veyra.");
                }
            }
            if (Set.of("csh", "gsh", "tcs", "tes").contains(extension)) {
                if (extension.equals("csh") && configuration.customImages()) continue; // Validated with the complete active sequence above.
                throw new IOException("Cannot execute " + file + ": " + extension + " shader stages are not implemented by Veyra's Vulkan backend.");
            }
        }
        configuration.markCapabilitiesValidated();
    }

    private void validateVertexStorageBufferCapabilities() throws IOException {
        if (VeyraDeviceFeatures.vertexPipelineStoresAndAtomicsEnabled) return;
        for (String file : stageFiles().stream().filter(name -> name.endsWith(".vsh")).sorted().toList()) {
            String program = file.substring(0, file.length() - 4);
            if (IGNORED_IRIS_PROGRAMS.contains(program) || program.startsWith("clrwl_")) continue;
            if ((program.equals("shadow") || program.startsWith("shadow_")) && !hasShadowFragment()) continue;
            if (!isProgramEnabled(program)) continue;
            Optional<String> source = readStage(file);
            if (source.isEmpty()) continue;
            String reachable = UnreachableGlslFunctions.removeUnreachable(source.get(), "main");
            if (ShaderPackStorageBuffers.hasWritableActiveBuffer(reachable)) {
                throw new IOException("This Vulkan device cannot run writable storage buffers in vertex stage "
                        + file + ": vertexPipelineStoresAndAtomics is unavailable.");
            }
        }
    }

    private void validateShadowTerrainVertexCapabilities() throws IOException {
        if (!hasShadowFragment()) return;
        for (String program : List.of("shadow_solid", "shadow_cutout", "shadow_water")) {
            String fragment = readShadowFragment(program).orElseThrow();
            Optional<String> vertex = readShadowVertex(program);
            if (vertex.isEmpty()) continue;
            String vertexSource = vertex.get();
            if (configuration.customImages()) {
                var images = readImageProperties();
                vertexSource = ShaderPackImageBindings.prepare(program + ".vsh", vertexSource, images).source();
                fragment = ShaderPackImageBindings.prepare(program + ".fsh", fragment, images).source();
            }
            var descriptions = TerrainVertexShaderAdapter.describeVaryings(program, vertexSource);
            Set<Integer> freeLocations = TerrainShaderAdapter.unusedTerrainVertexOutputs(fragment, descriptions);
            var varyings = TerrainVertexShaderAdapter.validateAndGetVaryings(program, vertexSource, freeLocations);
            TerrainShaderAdapter.validatePackVaryingLinks(program, fragment, varyings);
        }
    }

    private void validateShadowComputeCapabilities() throws IOException {
        var properties = readImageProperties();
        if (hasShadowFragment()) {
            for (String program : SHADOW_PROGRAMS) {
                if (!isProgramEnabled(program)) continue;
                Optional<String> vertex = readShadowVertex(program, true);
                if (vertex.isEmpty()) continue;
                var prepared = ShaderPackImageBindings.prepare(program + ".vsh", vertex.get(), properties);
                var writableImage = prepared.resources().stream()
                        .filter(resource -> resource.storageImage()
                                && !READONLY_QUALIFIER.matcher(resource.qualifier()).find())
                        .findFirst();
                if (writableImage.isPresent() && !VeyraDeviceFeatures.vertexPipelineStoresAndAtomicsEnabled) {
                    throw new IOException("The Vulkan device cannot run writable storage image '"
                            + writableImage.get().name() + "' in shadow vertex stage " + program
                            + ": vertexPipelineStoresAndAtomics is unavailable.");
                }
            }
        }

        List<String> computeFiles = activeComputeStageFiles();
        boolean hasShadowCompositeCompute = false;
        for (String file : computeFiles) {
            if (file.matches("shadowcomp(?:[1-9][0-9]?)?(?:_[a-z])?\\.csh")) {
                hasShadowCompositeCompute = true;
            }
        }
        if (hasShadowCompositeCompute && !VeyraDeviceFeatures.supportsShadowVoxelWrites()) {
            throw new IOException("The Vulkan device cannot run shadow-compute custom images: "
                    + "vertexPipelineStoresAndAtomics and shaderStorageImageExtendedFormats are required.");
        }
        ShaderPackStorageBufferProperties storageBufferProperties = readStorageBufferProperties();
        boolean computeUsesStorageImage = false;
        Map<Integer, ColorTargetSettings> colorSettings = computeFiles.isEmpty() ? Map.of()
                : readColorTargetSettings(1, 1, 16384);
        for (String file : computeFiles) {
            String source = readComputeStage(file).orElseThrow();
            ShaderPackImageBindings.prepare(file, source, properties); // Validate image numeric types too.
            var shader = ComputeShaderAdapter.adapt(file, source, properties, colorSettings);
            boolean hasStorageImage = shader.resources().stream()
                    .anyMatch(ComputeShaderAdapter.OpaqueResource::storageImage);
            var storageBuffers = ShaderPackStorageBuffers.validateForVulkanParser(
                    shader.source(), storageBufferProperties);
            boolean hasStorageBuffer = !storageBuffers.storageBlocks().isEmpty();
            if (!hasStorageImage && !hasStorageBuffer) {
                throw new IOException(file + " must use an active storage image or an allocated bufferObject SSBO.");
            }
            computeUsesStorageImage |= hasStorageImage;
        }
        if (computeUsesStorageImage && !VeyraDeviceFeatures.shaderStorageImageExtendedFormatsEnabled) {
            throw new IOException("The Vulkan device cannot run compute custom images: "
                    + "shaderStorageImageExtendedFormats is required.");
        }
    }

    private void validateComputeDispatchTiming() throws IOException {
        for (String file : activeComputeStageFiles()) {
            boolean shadowStage = file.matches("shadow(?:_[a-z])?\\.csh")
                    || file.matches("shadowcomp(?:[1-9][0-9]?)?(?:_[a-z])?\\.csh");
            if (shadowStage) {
                if (!hasShadowFragment()) {
                    throw new IOException(file + " requires an active shadow pass.");
                }
            } else if (!isPostProcessingProgramFile(file)) {
                throw new IOException("Compute dispatch timing for " + file + " is not implemented yet.");
            }
        }
    }

    private void validateLightningVertexCapabilities() throws IOException {
        if (!hasLightningFragment || !isProgramEnabled(LIGHTNING_PROGRAM)) return;
        Optional<String> vertex = readStage(LIGHTNING_PROGRAM + ".vsh");
        if (vertex.isEmpty()) return;
        String fragment = readLightningFragment().orElseThrow(
                () -> new IOException("The pack no longer contains gbuffers_lightning.fsh."));
        validateTextureVertexProgram(LIGHTNING_PROGRAM, LIGHTNING_PROGRAM, fragment, vertex.get(),
                BasicVertexShaderAdapter.Format.LIGHTNING, null);
    }

    private void validateSkyTexturedVertexCapabilities() throws IOException {
        if ((!hasSkyTexturedFragment && !hasTexturedFragment)
                || !isProgramEnabled(SKY_TEXTURED_PROGRAM)) return;
        Optional<String> vertex = readStage(SKY_TEXTURED_PROGRAM + ".vsh");
        if (vertex.isEmpty()) return;
        String fragmentProgram = hasSkyTexturedFragment ? SKY_TEXTURED_PROGRAM : TEXTURED_PROGRAM;
        String fragment = readSkyTexturedFragment().orElseThrow(
                () -> new IOException("The pack no longer contains a sky-textured or textured fragment shader."));
        fragment = prepareColorDistanceImageFragment(fragmentProgram, fragment);
        List<Integer> renderStages = IrisRenderStages.hasRenderStageUniform(fragment)
                ? IrisRenderStages.skyTexturedStages("pipeline/celestial") : java.util.Collections.singletonList(null);
        for (Integer renderStage : renderStages) {
            validateTextureVertexProgram(SKY_TEXTURED_PROGRAM, fragmentProgram, fragment, vertex.get(),
                    BasicVertexShaderAdapter.Format.SKY_TEXTURED, renderStage);
            validateTextureVertexProgram(SKY_TEXTURED_PROGRAM, fragmentProgram, fragment, vertex.get(),
                    BasicVertexShaderAdapter.Format.SKY_TEXTURED_COLOR, renderStage);
        }
    }

    private void validateTexturedVertexCapabilities() throws IOException {
        if (!hasTexturedFragment || !isProgramEnabled(TEXTURED_PROGRAM)) return;
        Optional<String> vertex = readStage(TEXTURED_PROGRAM + ".vsh");
        if (vertex.isEmpty()) return;
        String fragment = readTexturedFragment().orElseThrow(
                () -> new IOException("The pack no longer contains gbuffers_textured.fsh."));
        fragment = prepareColorDistanceImageFragment(TEXTURED_PROGRAM, fragment);
        validateTextureVertexProgram(TEXTURED_PROGRAM, TEXTURED_PROGRAM, fragment, vertex.get(),
                BasicVertexShaderAdapter.Format.TEXTURED, null);
    }

    private void validateWeatherVertexCapabilities() throws IOException {
        String program = WEATHER_PROGRAMS.getFirst();
        if (!isProgramEnabled(program)) return;
        Optional<String> vertex = readStage(program + ".vsh");
        if (vertex.isEmpty()) return;
        String fragmentProgram = weatherPrograms.contains(program) ? program
                : hasTexturedLitFragment ? TEXTURED_LIT_PROGRAM : TEXTURED_PROGRAM;
        String fragment = readWeatherFragment(fragmentProgram).orElseThrow(
                () -> new IOException("The pack no longer contains a weather or textured fallback fragment shader."));
        fragment = prepareColorDistanceImageFragment(fragmentProgram, fragment);
        validateTextureVertexProgram(program, fragmentProgram, fragment, vertex.get(),
                BasicVertexShaderAdapter.Format.WEATHER, null);
        readGeometryBlendSettings(fragmentProgram);
    }

    private void validateTextureVertexProgram(String vertexProgram, String fragmentProgram, String fragment,
            String vertex, BasicVertexShaderAdapter.Format format, Integer renderStage) throws IOException {
        BasicVertexShaderAdapter.AdaptedStage adapted = BasicVertexShaderAdapter.validate(
                vertexProgram, vertex, format);
        validateTextureFragmentLink(fragmentProgram, fragment, adapted.varyings(),
                renderStage == null ? adapted.renderStage() : renderStage);
    }

    private void validateTextureFragmentLink(String program, String fragment,
            Map<String, TerrainVertexShaderAdapter.PackVarying> vertexOutputs, Integer renderStage) throws IOException {
        fragment = prepareColorDistanceImageFragment(program, fragment);
        String activeFragment = GlslPreprocessor.process(program + ".fsh", fragment);
        FragmentOutputs.parse(activeFragment);
        readGeometryBlendSettings(program);
        if (renderStage == null) {
            TextureColorDistanceShaderAdapter.adaptFragment(fragment, program, vertexOutputs,
                    hasShadowFragment(), true);
        } else {
            TextureColorDistanceShaderAdapter.adaptFragment(fragment, program, vertexOutputs,
                    hasShadowFragment(), true, renderStage);
        }
    }

    private boolean isEntityVertexProgram(String program) {
        return blockPrograms.contains(program) || entityPrograms.contains(program)
                || HAND_PROGRAM.equals(program) && hasHandFragment
                || HAND_WATER_PROGRAM.equals(program) && hasHandWaterFragment
                || DAMAGED_BLOCK_PROGRAM.equals(program) && hasDamagedBlockFragment;
    }

    private void validateEntityVertexProgram(String program, String vertexSource) throws IOException {
        boolean hand = HAND_PROGRAM.equals(program) || HAND_WATER_PROGRAM.equals(program);
        Map<String, TerrainVertexShaderAdapter.PackVarying> varyings =
                EntityVertexShaderAdapter.validate(program, vertexSource, hand).varyings();
        if (DAMAGED_BLOCK_PROGRAM.equals(program)) {
            String fragment = readDamagedBlockFragment().orElseThrow(
                    () -> new IOException("The pack no longer contains gbuffers_damagedblock.fsh."));
            DamagedBlockShaderAdapter.adaptFragment(fragment, program, varyings,
                    hasShadowFragment(), false);
            readGeometryBlendSettings(program);
            return;
        }
        Optional<String> fragment = hand ? readHandFragment(program)
                : blockPrograms.contains(program) ? readBlockFragment(program) : readEntityFragment(program);
        if (fragment.isEmpty()) {
            throw new IOException("The pack no longer contains " + program + ".fsh.");
        }
        String fragmentSource = configuration.customImages()
                ? prepareEntityImageFragment(program, fragment.get()) : fragment.get();
        EntityShaderAdapter.adaptGeometryFragment(fragmentSource, program, hand, hasShadowFragment(),
                EntityIdMap.UNMAPPED, BlockIdMap.UNMAPPED, ItemIdMap.UNMAPPED,
                true, false, varyings);
        readGeometryBlendSettings(program);
    }

    private String prepareColorDistanceImageFragment(String program, String fragment) throws IOException {
        if (!configuration.customImages() || !program.equals(TEXTURED_PROGRAM)) return fragment;
        var prepared = ShaderPackImageBindings.prepare(program + ".fsh", fragment, readImageProperties());
        if (prepared.resources().stream().anyMatch(ComputeShaderAdapter.OpaqueResource::storageImage)) {
            throw new IOException(program + " cannot write graphics storage images through Minecraft's native RenderPipeline.");
        }
        return prepared.source();
    }

    private String prepareEntityImageFragment(String program, String fragment) throws IOException {
        var prepared = ShaderPackImageBindings.prepare(program + ".fsh", fragment, readImageProperties());
        if (prepared.resources().stream().anyMatch(ComputeShaderAdapter.OpaqueResource::storageImage)) {
            throw new IOException(program + " cannot write graphics storage images through Minecraft's native RenderPipeline.");
        }
        return prepared.source();
    }

    private static boolean isNativeEntityFragment(String program) {
        return program.startsWith("gbuffers_entities") || program.startsWith("gbuffers_hand")
                || program.startsWith("gbuffers_block") || program.equals("gbuffers_spidereyes");
    }

    private static boolean isPostProcessingProgram(String program) {
        if (program.equals("final")) return true;
        for (String prefix : MULTI_PASS_PROGRAMS) {
            if (program.equals(prefix)) return true;
            if (!program.startsWith(prefix)) continue;
            String suffix = program.substring(prefix.length());
            if (suffix.isEmpty() || !suffix.chars().allMatch(Character::isDigit)) continue;
            try {
                if (Integer.parseInt(suffix) <= MAX_PASS_SUFFIX) return true;
            } catch (NumberFormatException ignored) {
                // The pass suffix is outside the names supported by readPrograms().
            }
        }
        return false;
    }

    private void validateBeaconBeamCapabilities() throws IOException {
        if (!isProgramEnabled(BEACON_BEAM_PROGRAM) || !hasBeaconBeamFragment) return;
        String fragment = readBeaconBeamFragment().orElseThrow(
                () -> new IOException("The pack no longer contains gbuffers_beaconbeam.fsh."));
        String activeFragment = GlslPreprocessor.process(BEACON_BEAM_PROGRAM + ".fsh", fragment);
        FragmentOutputs.parse(activeFragment);
        readGeometryBlendSettings(BEACON_BEAM_PROGRAM);
        Optional<String> vertex = readBeaconBeamVertex();
        Map<String, TerrainVertexShaderAdapter.PackVarying> outputs = BeaconBeamVertexShaderAdapter.nativeVaryings();
        if (vertex.isPresent()) outputs = BeaconBeamVertexShaderAdapter.validateAny(BEACON_BEAM_PROGRAM, vertex.get()).varyings();
        TextureColorDistanceShaderAdapter.adaptFragment(fragment, BEACON_BEAM_PROGRAM, outputs,
                hasShadowFragment(), true);
    }

    private void validateBasicLineCapabilities() throws IOException {
        Optional<String> basicVertex = configuration.customImages()
                ? readCustomImageStage(BASIC_PROGRAM + ".vsh") : readStage(BASIC_PROGRAM + ".vsh");
        if (basicVertex.isPresent() && configuration.customImages()) {
            basicVertex = Optional.of(prepareBasicImageStage(BASIC_PROGRAM, "vsh", basicVertex.get()));
        }
        if (hasBasicFragment) {
            String fragment = (configuration.customImages()
                    ? readCustomImageStage(BASIC_PROGRAM + ".fsh") : readBasicFragment()).orElseThrow(
                    () -> new IOException("The pack no longer contains gbuffers_basic.fsh."));
            fragment = prepareBasicImageStage(BASIC_PROGRAM, "fsh", fragment);
            validateBasicLineProgram(BASIC_PROGRAM, fragment, basicVertex,
                    BasicVertexShaderAdapter.Format.LEASH);
            readGeometryBlendSettings(BASIC_PROGRAM);
        }

        if (hasLineFragment || hasBasicFragment) {
            String fragmentProgram = hasLineFragment ? LINE_PROGRAM : BASIC_PROGRAM;
            String fragment = hasLineFragment
                    ? (configuration.customImages() ? readCustomImageStage(LINE_PROGRAM + ".fsh") : readLineFragment())
                            .orElseThrow(() -> new IOException("The pack no longer contains gbuffers_line.fsh."))
                    : (configuration.customImages() ? readCustomImageStage(BASIC_PROGRAM + ".fsh") : readBasicFragment())
                            .orElseThrow(() -> new IOException("The pack no longer contains gbuffers_basic.fsh."));
            fragment = prepareBasicImageStage(fragmentProgram, "fsh", fragment);
            Optional<String> explicitLineVertex = configuration.customImages()
                    ? readCustomImageStage(LINE_PROGRAM + ".vsh") : readStage(LINE_PROGRAM + ".vsh");
            if (explicitLineVertex.isPresent() && configuration.customImages()) {
                explicitLineVertex = Optional.of(prepareBasicImageStage(LINE_PROGRAM, "vsh", explicitLineVertex.get()));
            }
            Optional<String> lineVertex = explicitLineVertex.isPresent() ? explicitLineVertex : basicVertex;
            validateBasicLineProgram(fragmentProgram, fragment, lineVertex,
                    BasicVertexShaderAdapter.Format.LINE);
            readGeometryBlendSettings(fragmentProgram);
        }
    }

    private String prepareBasicImageStage(String programName, String extension, String source) throws IOException {
        if (!configuration.customImages()) return source;
        var prepared = ShaderPackImageBindings.prepare(programName + "." + extension, source, readImageProperties());
        if (prepared.resources().stream().anyMatch(ComputeShaderAdapter.OpaqueResource::storageImage)) {
            throw new IOException(programName
                    + " cannot write graphics storage images through Minecraft's native RenderPipeline.");
        }
        return prepared.source();
    }

    private void validateSkyBasicCapabilities() throws IOException {
        if (!hasSkyBasicFragment && !hasBasicFragment) return;
        Optional<String> vertex = readStage(SKY_BASIC_PROGRAM + ".vsh");
        if (vertex.isEmpty()) return;

        String fragmentProgram = hasSkyBasicFragment ? SKY_BASIC_PROGRAM : BASIC_PROGRAM;
        String fragment = readSkyBasicFragment().orElseThrow(
                () -> new IOException("The pack no longer contains a sky-basic or basic fragment shader."));
        if (!hasSkyBasicFragment) fragment = prepareBasicImageStage(BASIC_PROGRAM, "fsh", fragment);
        FragmentOutputs.parse(GlslPreprocessor.process(fragmentProgram + ".fsh", fragment));
        readGeometryBlendSettings(fragmentProgram);
        for (BasicVertexShaderAdapter.Format format : List.of(
                BasicVertexShaderAdapter.Format.SKY,
                BasicVertexShaderAdapter.Format.STARS,
                BasicVertexShaderAdapter.Format.SUNRISE_SUNSET)) {
            Map<String, TerrainVertexShaderAdapter.PackVarying> outputs = BasicVertexShaderAdapter
                    .validate(SKY_BASIC_PROGRAM, vertex.get(), format).varyings();
            TextureColorDistanceShaderAdapter.adaptFragment(fragment, fragmentProgram, outputs,
                    hasShadowFragment(), false, IrisRenderStages.forSkyFormat(format));
        }
    }

    private static void validateBasicLineProgram(String programName, String fragment,
            Optional<String> vertex, BasicVertexShaderAdapter.Format format) throws IOException {
        if (vertex.isPresent()) {
            Map<String, TerrainVertexShaderAdapter.PackVarying> outputs =
                    BasicVertexShaderAdapter.describeVaryings(programName, vertex.get(), format);
            TextureColorDistanceShaderAdapter.adaptFragment(fragment, programName, outputs, true, true,
                    IrisRenderStages.forSkyFormat(format));
        } else {
            ColorDistanceShaderAdapter.adaptFragment(fragment, programName, format == BasicVertexShaderAdapter.Format.LEASH);
        }
    }

    public Optional<String> readStage(String fileName) throws IOException {
        if (!fileName.matches("[A-Za-z0-9_]+\\.(?:fsh|vsh|gsh|tcs|tes|csh)")) throw new IOException("Invalid stage name: " + fileName);
        Optional<String> source = readRawShader(programPath(fileName));
        return source.isEmpty() ? Optional.empty() : Optional.of(expandIncludes(fileName,
                ShaderPackOptions.apply(source.get(), configuration.options())));
    }

    /** Reads a compute source with options and negotiated optional-feature macros applied. */
    public Optional<String> readComputeStage(String fileName) throws IOException {
        if (!fileName.matches("[A-Za-z0-9_]+\\.csh")) throw new IOException("Invalid compute stage name: " + fileName);
        return readCustomImageStage(fileName);
    }

    /** Reads an image-capable stage using this configuration's negotiated feature environment. */
    Optional<String> readCustomImageStage(String fileName) throws IOException {
        if (!fileName.matches("[A-Za-z0-9_]+\\.(?:vsh|fsh|csh)")) throw new IOException("Invalid custom-image stage name: " + fileName);
        String actualFile = programPath(fileName);
        // Validation and every pipeline family re-read the same stages; the result depends only on this snapshot.
        String cacheKey = "custom-image:" + actualFile;
        String cached = configuration.processed(cacheKey);
        if (cached != null) return Optional.of(cached);
        Optional<String> source = readRawShader(actualFile);
        if (source.isEmpty()) return Optional.empty();
        String expanded = ShaderIncludes.expand(actualFile,
                ShaderPackOptions.apply(source.get(), configuration.options()),
                included -> readRawShader(included).map(text ->
                        ShaderPackOptions.apply(text, configuration.options())));
        String active = GlslPreprocessor.process(actualFile, expanded,
                shaderFeatureMacros());
        Set<String> customUniforms = readCustomUniforms().uniforms().stream()
                .map(CustomUniforms.Uniform::name).collect(java.util.stream.Collectors.toUnmodifiableSet());
        String result = IrisUnsetUniforms.apply(active, customUniforms);
        configuration.cacheProcessed(cacheKey, result);
        return Optional.of(result);
    }

    public ShaderPack configured(Map<String, String> options, int dimension) {
        return inspect(path, new ShaderPackConfiguration(options, dimension, configuration.customImages()));
    }

    /** A new source snapshot prevents feature-on sources from sharing feature-off cached preprocessing. */
    public ShaderPack withRuntimeFeatures() throws IOException {
        if (configuration.customImages()) return this;
        ShaderPack candidate = inspect(path, new ShaderPackConfiguration(configuration.options(), configuration.dimension(), true));
        return candidate.activeComputeStageFiles().isEmpty() && candidate.readImageProperties().images().isEmpty()
                ? this : candidate;
    }

    private Set<String> supportedFeatures() {
        return configuration.customImages()
                ? Set.of("SSBO", "CUSTOM_IMAGES", "COMPUTE_SHADERS") : Set.of("SSBO");
    }

    /** Iris exposes every usable feature to properties so a pack can select its optional flags. */
    private Map<String, String> featureOptions(Map<String, String> options) {
        Map<String, String> effective = new java.util.LinkedHashMap<>(options);
        supportedFeatures().forEach(feature -> effective.put("IRIS_FEATURE_" + feature, "1"));
        return effective;
    }

    /** GLSL only receives supported optional flags, not every available or required feature. */
    private Map<String, String> shaderFeatureMacros() throws IOException {
        if (configuration.shaderFeatureMacros() != null) return configuration.shaderFeatureMacros();
        Properties properties = ShaderPackOptions.loadProperties(readShader("shaders.properties").orElse(""));
        Map<String, String> macros = new java.util.LinkedHashMap<>();
        for (String feature : properties.getProperty("iris.features.optional", "").strip().split("\\s+")) {
            if (supportedFeatures().contains(feature.toUpperCase(java.util.Locale.ROOT))) {
                macros.put("IRIS_FEATURE_" + feature, "1");
            }
        }
        configuration.cacheShaderFeatureMacros(macros);
        return configuration.shaderFeatureMacros();
    }

    private String programPath(String fileName) throws IOException {
        if (!fileName.contains("/") && fileName.matches(".+\\.(?:fsh|vsh|gsh|tcs|tes|csh)")) {
            String override = "world" + configuration.dimension() + "/" + fileName;
            if (readRawShader(override).isPresent()) return override;
        }
        return fileName;
    }

    boolean isProgramEnabled(String program) throws IOException {
        Boolean cached = configuration.enabled(program);
        if (cached != null) return cached;
        String resolved = program;
        String dimensionProgram = "world" + configuration.dimension() + "/" + program;
        for (String extension : List.of("fsh", "vsh", "csh", "gsh", "tcs", "tes")) {
            if (readRawShader(dimensionProgram + "." + extension).isPresent()) {
                resolved = dimensionProgram;
                break;
            }
        }
        if (configuration.options().containsKey("program." + resolved)) {
            boolean enabled = Boolean.parseBoolean(configuration.options().get("program." + resolved));
            configuration.cacheEnabled(program, enabled);
            return enabled;
        }
        Properties properties = ShaderPackOptions.loadProperties(readShader("shaders.properties").orElse(""));
        String expression = properties.getProperty("program." + resolved + ".enabled");
        boolean enabled = expression == null || GlslPreprocessor.condition(expression, featureOptions(readOptions().effective(configuration.options())));
        configuration.cacheEnabled(program, enabled);
        return enabled;
    }

    private Optional<String> readShader(String fileName) throws IOException {
        return readShader(fileName, false);
    }

    private Optional<String> readShader(String fileName, boolean allowDisabledProgram) throws IOException {
        if (!fileName.contains("/") && fileName.matches(".+\\.(?:fsh|vsh|gsh|tcs|tes|csh)")
                && !allowDisabledProgram
                && !isProgramEnabled(fileName.substring(0, fileName.lastIndexOf('.')))) return Optional.empty();
        if (fileName.equals("shaders.properties") && configuration.processed(fileName) != null)
            return Optional.of(configuration.processed(fileName));
        Optional<String> source = readRawShader(programPath(fileName));
        if (source.isEmpty()) return source;
        if (fileName.equals("shaders.properties")) {
            String processed = GlslPreprocessor.properties(source.get(), featureOptions(readOptions().effective(configuration.options())));
            configuration.cacheProcessed(fileName, processed);
            return Optional.of(processed);
        }
        return Optional.of(ShaderPackOptions.apply(source.get(), configuration.options()));
    }

    private Optional<String> readRawShader(String fileName) throws IOException {
        Optional<String> cached = configuration.source(fileName);
        if (cached != null) return cached;
        Optional<String> source = readUncachedShader(fileName);
        configuration.cacheSource(fileName, source);
        return source;
    }

    private Optional<String> readUncachedShader(String fileName) throws IOException {
        Optional<byte[]> source = readShaderBytes(fileName, MAX_SHADER_BYTES);
        if (source.isEmpty()) return Optional.empty();
        String portable = fileName.replace('\\', '/');
        String basename = portable.substring(portable.lastIndexOf('/') + 1);
        boolean idProperties = basename.equals("item.properties")
                || basename.equals("entity.properties") || basename.equals("block.properties");
        return Optional.of(new String(source.get(),
                idProperties ? StandardCharsets.ISO_8859_1 : StandardCharsets.UTF_8));
    }

    /** Reads a binary asset inside this pack's shaders directory with the same path checks as shader sources. */
    public Optional<byte[]> readShaderAsset(String fileName) throws IOException {
        return readShaderBytes(fileName, MAX_ASSET_BYTES);
    }

    private Optional<byte[]> readShaderBytes(String fileName, int limit) throws IOException {
        String portable = fileName.replace('\\', '/');
        if (portable.startsWith("/") || java.util.Arrays.asList(portable.split("/")).contains(".."))
            throw new IOException("Shader source escapes its directory: " + fileName);
        byte[] bytes;
        if (Files.isDirectory(path)) {
            Path packRoot = path.toRealPath();
            Path shaderRoot = packRoot.resolve(shaderDirectory).normalize();
            if (!shaderRoot.startsWith(packRoot)) {
                throw new IOException("Shader directory escapes the pack directory.");
            }
            Path realShaderRoot = shaderRoot.toRealPath();
            if (!realShaderRoot.startsWith(packRoot)) {
                throw new IOException("Shader directory resolves outside the pack directory.");
            }
            Path shader = realShaderRoot.resolve(fileName).normalize();
            if (!shader.startsWith(realShaderRoot)) {
                throw new IOException("Shader path escapes the shaders directory.");
            }
            if (!Files.exists(shader)) {
                return Optional.empty();
            }
            Path realShader = shader.toRealPath();
            if (!realShader.startsWith(realShaderRoot)) {
                throw new IOException("Shader path resolves outside the shaders directory.");
            }
            if (!Files.isRegularFile(realShader)) {
                return Optional.empty();
            }
            try (InputStream input = Files.newInputStream(realShader)) {
                bytes = readBounded(input, limit);
            }
        } else {
            try (ZipFile zip = new ZipFile(path.toFile())) {
                ZipEntry entry = zip.getEntry(shaderDirectory + "/" + fileName);
                if (entry == null || entry.isDirectory()) {
                    return Optional.empty();
                }
                try (InputStream input = zip.getInputStream(entry)) {
                    bytes = readBounded(input, limit);
                }
            }
        }
        return Optional.of(bytes);
    }

    private String expandIncludes(String fileName, String source)
            throws IOException {
        String actualFile = programPath(fileName);
        String cached = configuration.processed(actualFile);
        if (cached != null) return cached;
        String processed = GlslPreprocessor.process(actualFile, ShaderIncludes.expand(actualFile, source,
                included -> readRawShader(included).map(text -> ShaderPackOptions.apply(text, configuration.options()))), shaderFeatureMacros());
        // Uniforms Iris never sets read their initializer or 0 there; mirror that with constants.
        Set<String> customUniforms = readCustomUniforms().uniforms().stream()
                .map(CustomUniforms.Uniform::name).collect(java.util.stream.Collectors.toUnmodifiableSet());
        processed = IrisUnsetUniforms.apply(processed, customUniforms);
        configuration.cacheProcessed(actualFile, processed);
        return processed;
    }

    private static Inspection inspectDirectory(Path path, int dimension) throws IOException {
        Path shaders = path.resolve("shaders");
        if (!Files.isDirectory(shaders)) {
            return null;
        }
        try (var entries = Files.walk(shaders, 2)) {
            Set<String> files = entries.filter(Files::isRegularFile)
                    .filter(entry -> entry.getParent().equals(shaders) || entry.getParent().equals(shaders.resolve("world" + dimension)))
                    .map(entry -> entry.getFileName().toString())
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
            boolean hasPostProcessing = files.stream().anyMatch(ShaderPack::isPostProcessingProgramFile);
            Set<String> terrainPrograms = files.stream()
                    .filter(ShaderPack::isSupportedTerrainProgramFile)
                    .map(fileName -> fileName.substring(0, fileName.length() - 4))
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
            Set<String> blockPrograms = files.stream()
                    .filter(ShaderPack::isSupportedBlockProgramFile)
                    .map(fileName -> fileName.substring(0, fileName.length() - 4))
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
            boolean hasCloudFragment = files.contains("gbuffers_clouds.fsh");
            boolean hasBeaconBeamFragment = files.contains(BEACON_BEAM_PROGRAM + ".fsh");
            boolean hasLightningFragment = files.contains(LIGHTNING_PROGRAM + ".fsh");
            boolean hasBasicFragment = files.contains(BASIC_PROGRAM + ".fsh");
            boolean hasLineFragment = files.contains(LINE_PROGRAM + ".fsh");
            boolean hasGlintFragment = files.contains(GLINT_PROGRAM + ".fsh");
            boolean hasSkyBasicFragment = files.contains(SKY_BASIC_PROGRAM + ".fsh");
            boolean hasSkyTexturedFragment = files.contains(SKY_TEXTURED_PROGRAM + ".fsh");
            boolean hasTexturedFragment = files.contains(TEXTURED_PROGRAM + ".fsh");
            boolean hasTexturedLitFragment = files.contains(TEXTURED_LIT_PROGRAM + ".fsh");
            boolean hasHandFragment = files.contains(HAND_PROGRAM + ".fsh");
            boolean hasHandWaterFragment = files.contains(HAND_WATER_PROGRAM + ".fsh");
            boolean hasDamagedBlockFragment = files.contains(DAMAGED_BLOCK_PROGRAM + ".fsh");
            Set<String> entityPrograms = files.stream()
                    .filter(ShaderPack::isSupportedEntityProgramFile)
                    .map(fileName -> fileName.substring(0, fileName.length() - 4))
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
            Set<String> particlePrograms = files.stream()
                    .filter(ShaderPack::isSupportedParticleProgramFile)
                    .map(fileName -> fileName.substring(0, fileName.length() - 4))
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
            Set<String> weatherPrograms = files.stream()
                    .filter(ShaderPack::isSupportedWeatherProgramFile)
                    .map(fileName -> fileName.substring(0, fileName.length() - 4))
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
            return hasPostProcessing || hasShadowProgram(files)
                    || !terrainPrograms.isEmpty() || hasCloudFragment || !entityPrograms.isEmpty()
                    || !particlePrograms.isEmpty() || !weatherPrograms.isEmpty() || hasBeaconBeamFragment
                    || hasLightningFragment || hasBasicFragment || hasLineFragment || hasGlintFragment
                    || hasSkyBasicFragment || hasSkyTexturedFragment || hasTexturedFragment || hasTexturedLitFragment
                    || hasHandFragment || hasHandWaterFragment || hasDamagedBlockFragment || !blockPrograms.isEmpty()
                    ? new Inspection("shaders", hasPostProcessing, terrainPrograms, hasCloudFragment,
                            entityPrograms, particlePrograms, weatherPrograms, hasBeaconBeamFragment, hasLightningFragment,
                            hasBasicFragment, hasLineFragment, hasGlintFragment,
                            hasSkyBasicFragment, hasSkyTexturedFragment, hasTexturedFragment, hasTexturedLitFragment,
                            hasHandFragment, hasHandWaterFragment, hasDamagedBlockFragment, blockPrograms) : null;
        }
    }

    private static Inspection inspectArchive(Path path, int dimension) throws IOException {
        try (ZipFile zip = new ZipFile(path.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            List<String> paths = Collections.list(entries).stream()
                    .filter(entry -> !entry.isDirectory())
                    .map(ZipEntry::getName)
                    .filter(ShaderPack::isSupportedArchiveProgramPath)
                    .map(entryName -> entryName.substring(0, entryName.lastIndexOf("shaders/") + 7))
                    .distinct()
                    .toList();
            String shaderDirectory = paths.stream()
                    .min((left, right) -> Integer.compare(left.length(), right.length()))
                    .orElse(null);
            if (shaderDirectory == null) {
                return null;
            }

            Set<String> files = new HashSet<>();
            Enumeration<? extends ZipEntry> allEntries = zip.entries();
            while (allEntries.hasMoreElements()) {
                ZipEntry entry = allEntries.nextElement();
                String prefix = shaderDirectory + "/";
                if (!entry.isDirectory() && entry.getName().startsWith(prefix)) {
                    String fileName = entry.getName().substring(prefix.length());
                    String local = dimensionFile(fileName, dimension);
                    if (local != null && isSupportedProgramFile(local)) files.add(local);
                }
            }
            boolean hasPostProcessing = files.stream().anyMatch(ShaderPack::isPostProcessingProgramFile);
            Set<String> terrainPrograms = files.stream()
                    .filter(ShaderPack::isSupportedTerrainProgramFile)
                    .map(fileName -> fileName.substring(0, fileName.length() - 4))
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
            Set<String> blockPrograms = files.stream()
                    .filter(ShaderPack::isSupportedBlockProgramFile)
                    .map(fileName -> fileName.substring(0, fileName.length() - 4))
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
            boolean hasCloudFragment = files.contains("gbuffers_clouds.fsh");
            boolean hasBeaconBeamFragment = files.contains(BEACON_BEAM_PROGRAM + ".fsh");
            boolean hasLightningFragment = files.contains(LIGHTNING_PROGRAM + ".fsh");
            boolean hasBasicFragment = files.contains(BASIC_PROGRAM + ".fsh");
            boolean hasLineFragment = files.contains(LINE_PROGRAM + ".fsh");
            boolean hasGlintFragment = files.contains(GLINT_PROGRAM + ".fsh");
            boolean hasSkyBasicFragment = files.contains(SKY_BASIC_PROGRAM + ".fsh");
            boolean hasSkyTexturedFragment = files.contains(SKY_TEXTURED_PROGRAM + ".fsh");
            boolean hasTexturedFragment = files.contains(TEXTURED_PROGRAM + ".fsh");
            boolean hasTexturedLitFragment = files.contains(TEXTURED_LIT_PROGRAM + ".fsh");
            boolean hasHandFragment = files.contains(HAND_PROGRAM + ".fsh");
            boolean hasHandWaterFragment = files.contains(HAND_WATER_PROGRAM + ".fsh");
            boolean hasDamagedBlockFragment = files.contains(DAMAGED_BLOCK_PROGRAM + ".fsh");
            Set<String> entityPrograms = files.stream()
                    .filter(ShaderPack::isSupportedEntityProgramFile)
                    .map(fileName -> fileName.substring(0, fileName.length() - 4))
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
            Set<String> particlePrograms = files.stream()
                    .filter(ShaderPack::isSupportedParticleProgramFile)
                    .map(fileName -> fileName.substring(0, fileName.length() - 4))
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
            Set<String> weatherPrograms = files.stream()
                    .filter(ShaderPack::isSupportedWeatherProgramFile)
                    .map(fileName -> fileName.substring(0, fileName.length() - 4))
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
            return new Inspection(shaderDirectory, hasPostProcessing, terrainPrograms, hasCloudFragment,
                    entityPrograms, particlePrograms, weatherPrograms, hasBeaconBeamFragment, hasLightningFragment,
                    hasBasicFragment, hasLineFragment, hasGlintFragment,
                    hasSkyBasicFragment, hasSkyTexturedFragment, hasTexturedFragment, hasTexturedLitFragment,
                    hasHandFragment, hasHandWaterFragment, hasDamagedBlockFragment, blockPrograms);
        }
    }

    private static boolean isSupportedArchiveProgramPath(String entryName) {
        int shadersIndex = entryName.lastIndexOf("shaders/");
        if (shadersIndex < 0) return false;
        String local = entryName.substring(shadersIndex + 8);
        if (local.matches("world(?:-1|0|1)/[^/]+")) local = local.substring(local.indexOf('/') + 1);
        return !local.contains("/") && isSupportedProgramFile(local);
    }

    private static boolean isSupportedProgramFile(String fileName) {
        return isSupportedShadowProgramFile(fileName)
                || fileName.equals("gbuffers_clouds.fsh")
                || fileName.equals(BEACON_BEAM_PROGRAM + ".fsh")
                || fileName.equals(LIGHTNING_PROGRAM + ".fsh")
                || fileName.equals(BASIC_PROGRAM + ".fsh")
                || fileName.equals(LINE_PROGRAM + ".fsh")
                || fileName.equals(GLINT_PROGRAM + ".fsh")
                || fileName.equals(SKY_BASIC_PROGRAM + ".fsh")
                || fileName.equals(SKY_TEXTURED_PROGRAM + ".fsh")
                || fileName.equals(TEXTURED_PROGRAM + ".fsh")
                || fileName.equals(TEXTURED_LIT_PROGRAM + ".fsh")
                || fileName.equals(HAND_PROGRAM + ".fsh")
                || fileName.equals(HAND_WATER_PROGRAM + ".fsh")
                || fileName.equals(DAMAGED_BLOCK_PROGRAM + ".fsh")
                || isSupportedBlockProgramFile(fileName)
                || isSupportedTerrainProgramFile(fileName)
                || isSupportedEntityProgramFile(fileName)
                || isSupportedParticleProgramFile(fileName)
                || isSupportedWeatherProgramFile(fileName)
                || isPostProcessingProgramFile(fileName);
    }

    private static boolean hasShadowProgram(Set<String> files) {
        return SHADOW_PROGRAMS.stream().anyMatch(programName -> files.contains(programName + ".fsh"));
    }

    private static boolean isSupportedShadowProgramFile(String fileName) {
        return fileName.endsWith(".fsh")
                && SHADOW_PROGRAMS.contains(fileName.substring(0, fileName.length() - 4));
    }

    private static boolean isSupportedTerrainProgramFile(String fileName) {
        return fileName.endsWith(".fsh")
                && TERRAIN_PROGRAMS.contains(fileName.substring(0, fileName.length() - 4));
    }

    private static boolean isSupportedEntityProgramFile(String fileName) {
        return fileName.endsWith(".fsh")
                && ENTITY_PROGRAMS.contains(fileName.substring(0, fileName.length() - 4));
    }

    private static boolean isSupportedBlockProgramFile(String fileName) {
        return fileName.endsWith(".fsh")
                && BLOCK_PROGRAMS.contains(fileName.substring(0, fileName.length() - 4));
    }

    private static boolean isSupportedParticleProgramFile(String fileName) {
        return fileName.endsWith(".fsh")
                && PARTICLE_PROGRAMS.contains(fileName.substring(0, fileName.length() - 4));
    }

    private static boolean isSupportedWeatherProgramFile(String fileName) {
        return fileName.endsWith(".fsh")
                && WEATHER_PROGRAMS.contains(fileName.substring(0, fileName.length() - 4));
    }

    private static boolean isPostProcessingProgramFile(String fileName) {
        if (fileName.matches("setup(?:[1-9][0-9]?)?(?:_[a-z])?\\.csh")) {
            return true;
        }
        if (fileName.matches("begin(?:[1-9][0-9]?)?(?:_[a-z])?\\.csh")) {
            return true;
        }
        if (fileName.equals("final.fsh") || fileName.equals("final.csh")
                || fileName.matches("final_[a-z]\\.csh")) {
            return true;
        }
        for (String prefix : MULTI_PASS_PROGRAMS) {
            if (fileName.equals(prefix + ".fsh") || fileName.equals(prefix + ".csh")
                    || fileName.matches(Pattern.quote(prefix) + "_[a-z]\\.csh")) {
                return true;
            }
            for (int suffix = 1; suffix <= MAX_PASS_SUFFIX; suffix++) {
                if (fileName.equals(prefix + suffix + ".fsh")
                        || fileName.equals(prefix + suffix + ".csh")
                        || fileName.matches(Pattern.quote(prefix + suffix) + "_[a-z]\\.csh")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static byte[] readBounded(InputStream input, int limit) throws IOException {
        byte[] bytes = input.readNBytes(limit + 1);
        if (bytes.length > limit) {
            throw new IOException("Shader-pack file exceeds the " + (limit >> 20) + " MiB size limit.");
        }
        return bytes;
    }

    private static String displayName(Path path) {
        String name = path.getFileName().toString();
        if (name.toLowerCase(java.util.Locale.ROOT).endsWith(".zip")) {
            return name.substring(0, name.length() - 4);
        }
        return name;
    }
}
