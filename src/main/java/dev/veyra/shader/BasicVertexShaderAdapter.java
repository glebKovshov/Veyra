package dev.veyra.shader;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Adapts Iris basic/leash and line vertex stages to Minecraft's distinct native vertex formats. */
final class BasicVertexShaderAdapter {
    private static final int NATIVE_TEXTURE_COORD_LOCATION = 6;

    enum Format {
        LEASH, LINE, SKY, STARS, SUNRISE_SUNSET,
        LIGHTNING, SKY_TEXTURED, SKY_TEXTURED_COLOR, TEXTURED, TEXTURED_COLOR, WEATHER,
        SIGN_TEXT, SIGN_TEXT_FULLBRIGHT,
        /** Minecraft's beacon pipelines draw DefaultVertexFormat.BLOCK; the vanilla shader reads only part of it. */
        BEACON_BEAM,
        /** Minecraft's glint pipelines: Position and UV0, with the vanilla shader's fog distances kept. */
        GLINT
    }

    private static final Pattern VERSION = Pattern.compile("(?m)^[\\t ]*#version[^\\r\\n]*(?:\\r?\\n|$)");
    private static final Pattern SIGN_TEXT_LIGHTMAP_INPUT = Pattern.compile(
            "(?m)^[\\t ]*(?:layout\\s*\\([^\\r\\n]*\\)\\s*)?in\\s+ivec2\\s+UV2\\s*;");
    private static final Pattern EXTENSION = Pattern.compile("(?m)^[\\t ]*#extension[^\\r\\n]*(?:\\r?\\n|$)");
    private static final Pattern PRECISION = Pattern.compile(
            "(?m)^[\\t ]*precision\\s+(?:lowp|mediump|highp)\\s+\\w+\\s*;[\\t ]*(?:\\r?\\n|$)");
    private static final Pattern OUTPUT = Pattern.compile(
            "(?m)^[\\t ]*(?:layout\\s*\\(\\s*location\\s*=\\s*(\\d+)\\s*\\)\\s*)?"
                    + "(?:(flat|smooth|noperspective)\\s+)?(?:varying|out)\\s+"
                    + "(?:(flat|smooth|noperspective)\\s+)?([A-Za-z_][A-Za-z0-9_]*)\\s+"
                    + "([A-Za-z_][A-Za-z0-9_]*)\\s*;[\\t ]*(?://[^\\r\\n]*)?(?:\\r?\\n|$)");
    private static final Pattern COMMA_OUTPUT = Pattern.compile(
            "(?m)^([\\t ]*(?:(?:layout\\s*\\([^)]*\\)\\s*)?)(?:(?:flat|smooth|noperspective)\\s+)?"
                    + "(?:varying|out|attribute|in)\\s+[A-Za-z_][A-Za-z0-9_]*\\s+)"
                    + "([A-Za-z_][A-Za-z0-9_]*(?:\\s*,\\s*[A-Za-z_][A-Za-z0-9_]*)+)"
                    + "(\\s*;[\\t ]*(?://[^\\r\\n]*)?(?:\\r?\\n|$))");
    private static final Pattern UNSUPPORTED_OUTPUT = Pattern.compile(
            "(?m)(?:^|;)[\\t ]*(?:layout\\s*\\([^)]*\\)\\s*)?"
                    + "(?:(?:flat|smooth|noperspective|centroid|sample|invariant)\\s+)*(?:varying|out)\\b[^\\r\\n;]*;");
    private static final Pattern ATTRIBUTE = Pattern.compile(
            "(?m)^[\\t ]*(?:layout\\s*\\([^)]*\\)\\s*)?(?:(?:flat|smooth|noperspective)\\s+)*"
                    + "(?:attribute|in)\\s+([A-Za-z_][A-Za-z0-9_]*)\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*;"
                    + "[\\t ]*(?://[^\\r\\n]*)?(?:\\r?\\n|$)");
    private static final Pattern LEGACY_SKY_DISTANCE = Pattern.compile(
            "(?m)^[\\t ]*out\\s+float\\s+vertexDistance\\s*;");
    private static final Pattern MAIN = Pattern.compile("\\bvoid\\s+main\\s*\\(\\s*\\)");
    private static final Pattern BASE_OUTPUT = Pattern.compile(
            "(?m)^([\\t ]*)(?:(?:layout\\s*\\([^)]*\\)\\s*)?)(?:(flat|smooth|noperspective)\\s+)?"
                    + "out\\s+([A-Za-z_][A-Za-z0-9_]*)\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*;");
    private static final Pattern UNSUPPORTED_LEGACY_INPUT = Pattern.compile(
            "\\b(gl_MultiTexCoord[3-7]|at_midBlock|mc_midBlock)\\b");
    private static final Pattern UNSUPPORTED_SKY_INPUT = Pattern.compile(
            "\\b(vaNormal|Normal|UV2|LineWidth)\\b");
    private static final Pattern UNSUPPORTED_WEATHER_INPUT = Pattern.compile(
            "\\b(vaNormal|Normal|LineWidth)\\b");
    /** BLOCK elements the vanilla beacon shader leaves undeclared; VulkanMod binds inputs by element name. */
    static final String BEACON_BLOCK_INPUTS = "layout(location=3) in ivec2 UV2;\nlayout(location=4) in vec3 Normal;\n";
    private static final Pattern CORE_MATRIX_UNIFORM = Pattern.compile(
            "(?m)^[\\t ]*uniform\\s+mat4\\s+(?:projectionMatrix|modelViewMatrix)\\s*;[\\t ]*(?://[^\\r\\n]*)?(?:\\r?\\n|$)");
    private static final Pattern UNSUPPORTED_SIGN_TEXT_INPUT =Pattern.compile("\\b(LineWidth)\\b");
    private static final Pattern TEXTURE_MATRIX = Pattern.compile("\\bgl_TextureMatrix\\s*\\[\\s*(\\d+)\\s*]");
    private static final Pattern FOG_COORD = Pattern.compile("\\bgl_FogFragCoord\\b");
    private static final Pattern UNSUPPORTED_UNIFORM = Pattern.compile(
            "(?m)^[\\t ]*uniform\\s+(?:sampler\\w+|\\w+)\\s+\\w+\\s*;");
    private static final String LIGHTMAP_TEXTURE_MATRIX = "mat4("
            + "0.00390625, 0.0, 0.0, 0.0, "
            + "0.0, 0.00390625, 0.0, 0.0, "
            + "0.0, 0.0, 0.00390625, 0.0, "
            + "0.03125, 0.03125, 0.03125, 1.0)";
    private static final Map<String, FixedOutput> FIXED_OUTPUTS = Map.ofEntries(
            Map.entry("color", new FixedOutput("vec4", 0, "vertexColor")),
            Map.entry("glColor", new FixedOutput("vec4", 0, "vertexColor")),
            Map.entry("glcolor", new FixedOutput("vec4", 0, "vertexColor")),
            Map.entry("vertexColor", new FixedOutput("vec4", 0, "vertexColor")),
            Map.entry("sphericalVertexDistance", new FixedOutput("float", 1, "sphericalVertexDistance")),
            Map.entry("cylindricalVertexDistance", new FixedOutput("float", 2, "cylindricalVertexDistance")),
            Map.entry("lmCoord", new FixedOutput("vec2", 3, "veyraBasicLightmapCoord")),
            Map.entry("lmcoord", new FixedOutput("vec2", 3, "veyraBasicLightmapCoord")),
            Map.entry("lightMapCoord", new FixedOutput("vec2", 3, "veyraBasicLightmapCoord")),
            Map.entry("normal", new FixedOutput("vec3", 4, "veyraBasicNormal")));

    private BasicVertexShaderAdapter() { }

    static Format signTextFormat(String minecraftSource) {
        return SIGN_TEXT_LIGHTMAP_INPUT.matcher(minecraftSource).find()
                ? Format.SIGN_TEXT : Format.SIGN_TEXT_FULLBRIGHT;
    }

    static AdaptedStage adaptStage(String minecraftSource, String shaderPackSource, String programName, Format format)
            throws IOException {
        return adaptStage(minecraftSource, shaderPackSource, programName, format, false);
    }

    static AdaptedStage adaptStage(String minecraftSource, String shaderPackSource, String programName, Format format,
                                   boolean widenFallbackLines)
            throws IOException {
        if (minecraftSource == null || minecraftSource.isBlank()) {
            throw new IOException("Minecraft's " + format.name().toLowerCase() + " vertex shader is empty.");
        }
        PreparedStage pack = prepare(shaderPackSource, programName, format,
                IrisFogUniformAdapter.nativeFogValuesDeclared(minecraftSource));
        Matcher version = VERSION.matcher(minecraftSource);
        if (!version.find()) throw new IOException("Minecraft's " + format.name().toLowerCase() + " vertex shader has no #version directive.");

        StringBuilder extensions = new StringBuilder();
        pack.extensions().forEach(extension -> extensions.append(extension).append('\n'));
        String base = minecraftSource.substring(0, version.end()) + extensions + minecraftSource.substring(version.end());
        // The pre-1.21.6 position vertex exposes only vertexDistance and keeps ColorModulator in
        // its fragment stage. The generated bridge must supply its own color and both distances.
        String maskedBase = ShaderSource.maskBlockAndLineComments(base);
        Matcher legacyDistance = LEGACY_SKY_DISTANCE.matcher(maskedBase);
        boolean legacySkyPosition = (format == Format.SKY || format == Format.STARS) && legacyDistance.find();
        if (legacySkyPosition) {
            base = base.substring(0, legacyDistance.start()) + "float vertexDistance;" + base.substring(legacyDistance.end());
        }
        base = patchBaseOutputs(base, pack.outputs(), programName, format);
        MainFunction baseMain = findMain(base, "Minecraft's " + format.name().toLowerCase() + " vertex shader");
        String nativeMainName = switch (format) {
            case LINE -> "veyraMinecraftLineMain";
            case LEASH -> "veyraMinecraftLeashMain";
            case LIGHTNING -> "veyraMinecraftLightningMain";
            default -> "veyraMinecraftSkyMain";
        };
        String generatedMain;
        base = base.substring(0, baseMain.start()) + "void " + nativeMainName + "();\n" + base.substring(baseMain.start());
        baseMain = findMain(base, "Minecraft's " + format.name().toLowerCase() + " vertex shader");
        base = base.substring(0, baseMain.start()) + "void " + nativeMainName + "()" + base.substring(baseMain.end());
        generatedMain = switch (format) {
            case LINE -> lineMain(widenFallbackLines);
            case LEASH -> leashMain();
            case LIGHTNING -> lightningMain();
            case WEATHER, SIGN_TEXT, SIGN_TEXT_FULLBRIGHT -> weatherMain();
            default -> skyMain(format, legacySkyPosition);
        };

        String bridge = nativeInputBridge(format);
        if (legacySkyPosition && !ShaderSource.declaresVariable(maskedBase, "ColorModulator")) {
            bridge = "uniform vec4 ColorModulator;\n" + bridge;
        }
        // Pre-1.21.6 sky stages do not bind a texture matrix. Their sky UV transform is identity.
        // Do not introduce a second declaration if native dynamic transforms already supply it.
        if ((isSkyFormat(format) || format == Format.SKY_TEXTURED || format == Format.SKY_TEXTURED_COLOR)
                && !ShaderSource.declaresVariable(maskedBase, "TextureMat")
                && !maskedBase.contains("dynamictransforms.glsl")) {
            bridge = "#define TextureMat mat4(1.0)\n" + bridge;
        }
        return new AdaptedStage(base + "\n" + pack.outputDeclarations() + bridge + pack.uniformBridge()
                + renameMain(pack.source(), "veyraShaderPackMain", programName)
                + "\n" + generatedMain, effectiveOutputs(pack.outputs(), format), pack.usesNoiseSampler(),
                IrisRenderStages.forBasicProgram(programName, format));
    }

    static AdaptedStage validate(String programName, String shaderPackSource, Format format) throws IOException {
        String inputs = switch (format) {
            case LEASH -> "layout(location=0) in vec3 Position;\nlayout(location=1) in vec4 Color;\n"
                    + "layout(location=2) in ivec2 UV2;\n";
            case LINE -> "layout(location=0) in vec3 Position;\nlayout(location=1) in vec4 Color;\n"
                    + "layout(location=2) in vec3 Normal;\nlayout(location=3) in float LineWidth;\n"
                    + "uniform vec2 ScreenSize;\n";
            case SKY, STARS -> "layout(location=0) in vec3 Position;\n";
            case SUNRISE_SUNSET -> "layout(location=0) in vec3 Position;\n"
                    + "layout(location=1) in vec4 Color;\n";
            case LIGHTNING -> "layout(location=0) in vec3 Position;\nlayout(location=1) in vec4 Color;\n";
            case SKY_TEXTURED, TEXTURED -> "layout(location=0) in vec3 Position;\n"
                    + "layout(location=1) in vec2 UV0;\n";
            case SKY_TEXTURED_COLOR, TEXTURED_COLOR -> "layout(location=0) in vec3 Position;\n"
                    + "layout(location=1) in vec2 UV0;\nlayout(location=2) in vec4 Color;\n";
            case WEATHER -> "layout(location=0) in vec3 Position;\nlayout(location=1) in vec2 UV0;\n"
                    + "layout(location=2) in vec4 Color;\nlayout(location=3) in ivec2 UV2;\n";
            case SIGN_TEXT -> "layout(location=0) in vec3 Position;\nlayout(location=1) in vec4 Color;\n"
                    + "layout(location=2) in vec2 UV0;\nlayout(location=3) in ivec2 UV2;\n";
            case SIGN_TEXT_FULLBRIGHT -> "layout(location=0) in vec3 Position;\nlayout(location=1) in vec4 Color;\n"
                    + "layout(location=2) in vec2 UV0;\n";
            case BEACON_BEAM -> "layout(location=0) in vec3 Position;\nlayout(location=1) in vec4 Color;\n"
                    + "layout(location=2) in vec2 UV0;\n" + BEACON_BLOCK_INPUTS;
            case GLINT -> "layout(location=0) in vec3 Position;\nlayout(location=1) in vec2 UV0;\n";
        };
        String outputs = switch (format) {
            case LEASH, LINE, SUNRISE_SUNSET -> "layout(location=0) out vec4 vertexColor;\n"
                    + "layout(location=1) out float sphericalVertexDistance;\n"
                    + "layout(location=2) out float cylindricalVertexDistance;\n";
            case SKY -> "out float sphericalVertexDistance;\nout float cylindricalVertexDistance;\n";
            case STARS -> "";
            case LIGHTNING -> "layout(location=0) out vec4 vertexColor;\n"
                    + "layout(location=1) out float sphericalVertexDistance;\n"
                    + "layout(location=2) out float cylindricalVertexDistance;\n";
            case SKY_TEXTURED, TEXTURED -> "out vec2 texCoord0;\n";
            case SKY_TEXTURED_COLOR, TEXTURED_COLOR -> "out vec2 texCoord0;\nout vec4 vertexColor;\n";
            case WEATHER -> "out float sphericalVertexDistance;\nout float cylindricalVertexDistance;\n"
                    + "out vec2 texCoord0;\nout vec4 vertexColor;\n";
            case SIGN_TEXT, SIGN_TEXT_FULLBRIGHT -> "out float sphericalVertexDistance;\nout float cylindricalVertexDistance;\n"
                    + "out vec2 texCoord0;\nout vec4 vertexColor;\n";
            case BEACON_BEAM -> "out vec4 vertexColor;\nout vec2 texCoord0;\n";
            case GLINT -> "out float sphericalVertexDistance;\nout float cylindricalVertexDistance;\nout vec2 texCoord0;\n";
        };
        String textureOutput = switch (format) {
            case SKY_TEXTURED, TEXTURED, SKY_TEXTURED_COLOR, TEXTURED_COLOR, WEATHER,
                    SIGN_TEXT, SIGN_TEXT_FULLBRIGHT, BEACON_BEAM, GLINT -> "texCoord0 = UV0;";
            default -> "";
        };
        String colorOutput = switch (format) {
            case LIGHTNING, SKY_TEXTURED_COLOR, TEXTURED_COLOR, BEACON_BEAM -> "vertexColor = Color;";
            default -> "";
        };
        String weatherSampler = format == Format.WEATHER ? "uniform sampler2D Sampler2;\n" : "";
        String weatherOutputs = format == Format.WEATHER
                ? "sphericalVertexDistance=length(Position);cylindricalVertexDistance=length(Position.xz);"
                        + "texCoord0=UV0;vertexColor=Color*texelFetch(Sampler2,UV2/16,0);"
                : "";
        String base = "#version 460\n" + inputs + outputs
                + "layout(set=0,binding=0,std140) uniform NativeTransforms { mat4 ModelViewMat; mat4 ProjMat; "
                + "mat4 TextureMat; vec4 ColorModulator; vec2 ScreenSize; vec3 ModelOffset; };\n" + weatherSampler
                + "void main(){gl_Position=ProjMat*ModelViewMat*vec4(Position,1.0);"
                + (format == Format.WEATHER ? weatherOutputs : textureOutput + colorOutput)
                + (format == Format.SKY ? "sphericalVertexDistance=1.0;cylindricalVertexDistance=1.0;" : "")
                + (format == Format.LIGHTNING ? "sphericalVertexDistance=0.0;cylindricalVertexDistance=0.0;" : "")
                + "}\n";
        return adaptStage(base, shaderPackSource, programName, format);
    }

    static Map<String, TerrainVertexShaderAdapter.PackVarying> describeVaryings(
            String programName, String shaderPackSource, Format format) throws IOException {
        return effectiveOutputs(prepare(shaderPackSource, programName, format, false).outputs(), format);
    }

    static Map<String, TerrainVertexShaderAdapter.PackVarying> nativeVaryings(Format format) {
        return effectiveOutputs(Map.of(), format);
    }

    private static PreparedStage prepare(String shaderPackSource, String programName, Format format,
                                         boolean fogValuesAlreadyDeclared) throws IOException {
        if (shaderPackSource == null || shaderPackSource.isBlank()) throw new IOException(programName + ".vsh is empty.");
        if (shaderPackSource.length() > 1024 * 1024) throw new IOException(programName + ".vsh exceeds the 1 MiB size limit.");

        String source = GlslPreprocessor.process(programName + ".vsh", shaderPackSource);
        source = UnreachableGlslFunctions.removeUnreachable(source, "main");
        source = UnusedUniformDeclarations.removeUnused(source);
        // Iris replaces the core-profile matrices; the native input bridge maps them to ProjMat and ModelViewMat.
        source = CORE_MATRIX_UNIFORM.matcher(source).replaceAll("");
        source = IrisRenderStages.bindUniform(source, IrisRenderStages.forBasicProgram(programName, format), programName);
        List<String> extensions = new ArrayList<>();
        Matcher extensionMatcher = EXTENSION.matcher(source);
        while (extensionMatcher.find()) extensions.add(extensionMatcher.group().strip());
        source = extensionMatcher.replaceAll("");
        source = VERSION.matcher(source).replaceAll("");
        source = PRECISION.matcher(source).replaceAll("");
        source = source.replaceAll("\\bgl_TextureMatrix\\s*\\[\\s*0\\s*]", "TextureMat")
                .replaceAll("\\bgl_TextureMatrix\\s*\\[\\s*1\\s*]", Matcher.quoteReplacement(LIGHTMAP_TEXTURE_MATRIX))
                .replaceAll("\\bgl_MultiTexCoord2\\b", "gl_MultiTexCoord1");
        source = expandCommaOutputs(source);
        String uncommented = ShaderSource.maskBlockAndLineComments(source);
        Matcher matrix = TEXTURE_MATRIX.matcher(uncommented);
        while (matrix.find()) {
            if (!matrix.group(1).equals("0") && !matrix.group(1).equals("1")) {
                throw new IOException(programName + ".vsh uses a texture matrix index other than 0 or 1.");
            }
        }
        Matcher legacy = UNSUPPORTED_LEGACY_INPUT.matcher(uncommented);
        if (legacy.find()) throw new IOException(programName + ".vsh input '" + legacy.group(1)
                + "' is not present in Minecraft's " + format.name().toLowerCase() + " vertex format.");
        if (isSkyFormat(format)) {
            Matcher unsupportedSkyInput = UNSUPPORTED_SKY_INPUT.matcher(uncommented);
            if (unsupportedSkyInput.find()) throw new IOException(programName + ".vsh input '"
                    + unsupportedSkyInput.group(1) + "' is not present in Minecraft's "
                    + format.name().toLowerCase() + " vertex format.");
        } else if (format == Format.WEATHER || format == Format.SIGN_TEXT
                || format == Format.SIGN_TEXT_FULLBRIGHT) {
            Matcher unsupportedWeatherInput = (format == Format.WEATHER
                    ? UNSUPPORTED_WEATHER_INPUT : UNSUPPORTED_SIGN_TEXT_INPUT).matcher(uncommented);
            if (unsupportedWeatherInput.find()) throw new IOException(programName + ".vsh input '"
                    + unsupportedWeatherInput.group(1) + "' is not present in Minecraft's "
                    + format.name().toLowerCase().replace('_', '-') + " vertex format.");
        }

        OutputBridge outputs = extractOutputs(source, programName, format);
        source = outputs.source();
        source = removeUnusedAttributes(source, programName, format);
        uncommented = ShaderSource.maskBlockAndLineComments(source);
        if (UNSUPPORTED_OUTPUT.matcher(OUTPUT.matcher(uncommented).replaceAll("")).find()) {
            throw new IOException(programName + ".vsh declares an unsupported vertex output.");
        }
        Matcher main = MAIN.matcher(uncommented);
        if (!main.find()) throw new IOException(programName + ".vsh has no main() entrypoint.");
        if (main.find()) throw new IOException(programName + ".vsh must contain exactly one active main() entrypoint.");

        source = UnusedSamplerDeclarations.removeUnused(source);
        SamplerBridge samplers = adaptSamplers(programName, source);
        source = samplers.source();
        IrisFogUniformAdapter.AdaptedShader fog = IrisFogUniformAdapter.extract(
                source, programName, fogValuesAlreadyDeclared);
        source = UnusedSamplerDeclarations.removeUnused(fog.source());
        ShaderPackUniformAdapter.AdaptedShader uniforms = ShaderPackUniformAdapter.extract(source, programName);
        source = uniforms.source();
        if (UNSUPPORTED_UNIFORM.matcher(ShaderSource.maskBlockAndLineComments(source)).find()) {
            throw new IOException(programName + ".vsh declares an unsupported uniform.");
        }
        boolean usesFogCoord = FOG_COORD.matcher(ShaderSource.maskBlockAndLineComments(source)).find();
        return new PreparedStage(source, List.copyOf(extensions), fog.bridge() + uniforms.declarations()
                + uniforms.macros() + samplers.bridge(), outputs.declarationsAndMacros(), outputs.varyings(),
                samplers.usesNoiseSampler(), usesFogCoord);
    }

    private static SamplerBridge adaptSamplers(String programName, String source) throws IOException {
        Pattern samplerPattern = Pattern.compile(
                "(?m)^[\\t ]*(?:layout\\s*\\([^)]*\\)\\s*)?uniform\\s+(sampler\\w+)\\s+"
                        + "([A-Za-z_][A-Za-z0-9_]*)\\s*;[\\t ]*(?://[^\\r\\n]*)?(?:\\r?\\n|$)");
        Matcher matcher = samplerPattern.matcher(ShaderSource.maskBlockAndLineComments(source));
        StringBuilder clean = new StringBuilder(source.length());
        int cursor = 0;
        int noiseCount = 0;
        while (matcher.find()) {
            String type = matcher.group(1), name = matcher.group(2);
            if (!name.equals("noisetex") || !type.equals("sampler2D") || ++noiseCount > 1) {
                throw new IOException(programName + ".vsh uses unsupported sampler '" + name + "'.");
            }
            clean.append(source, cursor, matcher.start());
            cursor = matcher.end();
        }
        clean.append(source, cursor, source.length());
        String adapted = clean.toString().replaceAll("\\btexture2DLod(?:EXT)?\\s*\\(", "textureLod(")
                .replaceAll("\\btexture2DGrad(?:ARB)?\\s*\\(", "textureGrad(")
                .replaceAll("\\btexture2DProj\\s*\\(", "textureProj(")
                .replaceAll("\\btexture2D\\s*\\(", "texture(");
        boolean usesNoise = TerrainShaderAdapter.usesNoiseSampler(adapted);
        String bridge = usesNoise
                ? "uniform sampler2D VeyraNoiseSampler;\n#define noisetex VeyraNoiseSampler\n" : "";
        return new SamplerBridge(adapted, bridge, usesNoise);
    }

    private static OutputBridge extractOutputs(String source, String programName, Format format) throws IOException {
        Matcher matcher = OUTPUT.matcher(ShaderSource.maskBlockAndLineComments(source));
        StringBuilder clean = new StringBuilder(source.length());
        StringBuilder declarations = new StringBuilder();
        Map<String, TerrainVertexShaderAdapter.PackVarying> varyings = new LinkedHashMap<>();
        Set<Integer> occupied = new HashSet<>(Set.of(0, 1, 2, 3, 4, 5));
        if (isTextureFormat(format)) occupied.add(NATIVE_TEXTURE_COORD_LOCATION);
        Set<String> emittedVariables = new HashSet<>();
        int nextLocation = isTextureFormat(format) ? NATIVE_TEXTURE_COORD_LOCATION + 1 : 6;
        int cursor = 0;
        GlslStructTypes structs = GlslStructTypes.parse(source);
        while (matcher.find()) {
            String interpolation = mergeInterpolation(matcher.group(2), matcher.group(3), programName, matcher.group(5));
            String type = matcher.group(4), name = matcher.group(5);
            if (name.startsWith("gl_")) throw new IOException(programName + ".vsh cannot redeclare reserved output '" + name + "'.");
            if (varyings.containsKey(name)) throw new IOException(programName + ".vsh declares output '" + name + "' more than once.");
            if (structs.contains(type) && matcher.group(1) == null) {
                // The pack defines the struct after Veyra's bridge, so the output keeps its declaration site and
                // only gains consecutive interface locations (Photon's OverworldFogParameters fog_params).
                if (structs.hasIntegerMembers(type) && !interpolation.equals("flat")) {
                    throw new IOException(programName + ".vsh struct output '" + name + "' has integer members and must use flat interpolation.");
                }
                int span = structs.locationSpan(type);
                int location = nextFree(occupied, nextLocation, span);
                if (location < 0 || location + span > 32) throw new IOException(programName + ".vsh has too many vertex outputs.");
                for (int i = location; i < location + span; i++) occupied.add(i);
                nextLocation = Math.max(nextLocation, location + span);
                varyings.put(name, new TerrainVertexShaderAdapter.PackVarying(type, interpolation, location, name, false));
                clean.append(source, cursor, matcher.start()).append(parserSafeOutput(
                        "VEYRA_BASIC_STRUCT_OUTPUT_" + location + "_" + sanitize(name), location, interpolation, type, name));
                cursor = matcher.end();
                continue;
            }
            if (!supportedType(type)) throw new IOException(programName + ".vsh output '" + name + "' uses unsupported type " + type + ".");
            if (integerType(type) && !interpolation.equals("flat")) {
                throw new IOException(programName + ".vsh integer output '" + name + "' must use flat interpolation.");
            }
            FixedOutput fixed = name.equals("normal") && (format == Format.TEXTURED || format == Format.WEATHER
                    || format == Format.SIGN_TEXT || format == Format.SIGN_TEXT_FULLBRIGHT)
                    && type.equals("vec4")
                    ? null : FIXED_OUTPUTS.get(name);
            if (fixed != null && !fixed.type().equals(type)) {
                throw new IOException(programName + ".vsh output '" + name + "' must use " + fixed.type() + ".");
            }
            int span = locationSpan(type);
            Integer explicit = matcher.group(1) == null ? null : Integer.parseInt(matcher.group(1));
            int location = fixed != null ? fixed.location() : explicit == null ? nextFree(occupied, nextLocation, span) : explicit;
            if (explicit != null && explicit != location) {
                throw new IOException(programName + ".vsh output '" + name + "' uses an unsupported location.");
            }
            if (location < 0 || location + span > 32) throw new IOException(programName + ".vsh has too many vertex outputs.");
            for (int i = location; i < location + span; i++) {
                if (!occupied.add(i) && fixed == null) throw new IOException(programName + ".vsh has duplicate output location " + i + ".");
            }
            if (fixed == null) nextLocation = Math.max(nextLocation, location + span);
            String variable = fixed == null ? "veyraPackVarying_" + name : fixed.variable();
            if (!emittedVariables.add(variable)) {
                throw new IOException(programName + ".vsh declares more than one output alias for '" + variable + "'.");
            }
            varyings.put(name, new TerrainVertexShaderAdapter.PackVarying(type, interpolation, location, variable, fixed != null));
            if (fixed == null || !Set.of("vertexColor", "sphericalVertexDistance", "cylindricalVertexDistance")
                    .contains(fixed.variable())) {
                declarations.append(parserSafeOutput("VEYRA_BASIC_OUTPUT_" + location + "_" + sanitize(name),
                        location, interpolation, type, variable));
            }
            if (!name.equals(variable)) declarations.append("#define ").append(name).append(' ').append(variable).append('\n');
            clean.append(source, cursor, matcher.start());
            cursor = matcher.end();
        }
        clean.append(source, cursor, source.length());
        return new OutputBridge(clean.toString(), declarations.toString(), Map.copyOf(varyings));
    }

    private static String patchBaseOutputs(String source,
            Map<String, TerrainVertexShaderAdapter.PackVarying> packOutputs, String programName, Format format)
            throws IOException {
        Map<String, TerrainVertexShaderAdapter.PackVarying> required = new LinkedHashMap<>();
        required.put("vertexColor", aliasedOutput(packOutputs, Set.of("color", "glColor", "glcolor", "vertexColor"),
                defaultOutput("vec4", format == Format.LEASH ? "flat" : "smooth", 0, "vertexColor")));
        required.put("sphericalVertexDistance", packOutputs.getOrDefault("sphericalVertexDistance",
                defaultOutput("float", "smooth", 1, "sphericalVertexDistance")));
        required.put("cylindricalVertexDistance", packOutputs.getOrDefault("cylindricalVertexDistance",
                defaultOutput("float", "smooth", 2, "cylindricalVertexDistance")));
        String masked = ShaderSource.maskBlockAndLineComments(source);
        Matcher matcher = BASE_OUTPUT.matcher(masked);
        StringBuilder rewritten = new StringBuilder(source.length());
        Set<String> found = new HashSet<>();
        int copiedThrough = 0;
        while (matcher.find()) {
            String name = matcher.group(4), type = matcher.group(3);
            TerrainVertexShaderAdapter.PackVarying output = required.get(name);
            if (output == null) {
                if (isTextureFormat(format) && name.equals("texCoord0")) {
                    rewritten.append(source, copiedThrough, matcher.start()).append(matcher.group(1))
                            .append(parserSafeOutput("VEYRA_BASIC_NATIVE_TEXCOORD", NATIVE_TEXTURE_COORD_LOCATION,
                                    "smooth", type, name));
                    copiedThrough = matcher.end();
                }
                continue;
            }
            if (!output.type().equals(type)) throw new IOException(programName + " native output '" + name + "' has type " + type + ".");
            if (!found.add(name)) throw new IOException("Minecraft's " + programName + " vertex shader declares output '" + name + "' twice.");
            String declaration = parserSafeOutput("VEYRA_BASIC_NATIVE_OUTPUT_" + output.location(), output.location(),
                    output.interpolation(), type, name);
            rewritten.append(source, copiedThrough, matcher.start()).append(matcher.group(1)).append(declaration);
            copiedThrough = matcher.end();
        }
        rewritten.append(source, copiedThrough, source.length());
        for (String requiredName : required.keySet()) {
            if (!found.contains(requiredName)) {
                if (!isSkyFormat(format) && !isTextureFormat(format)) throw new IOException("Minecraft's " + programName
                        + " vertex shader does not declare " + requiredName + ".");
                TerrainVertexShaderAdapter.PackVarying output = required.get(requiredName);
                rewritten.append("\n").append(parserSafeOutput("VEYRA_BASIC_NATIVE_OUTPUT_"
                        + output.location(), output.location(), output.interpolation(), output.type(), requiredName));
            }
        }
        rewritten.append("\n").append(parserSafeOutput("VEYRA_BASIC_FOG_COORD", 5, "smooth", "float", "veyraFogFragCoord"));
        return rewritten.toString();
    }

    private static String nativeInputBridge(Format format) {
        String lightmap = switch (format) {
            case LEASH -> "vec4(vec2(UV2), 0.0, 1.0)";
            case WEATHER, SIGN_TEXT, BEACON_BEAM -> "vec4(vec2(UV2), 0.0, 1.0)";
            case SIGN_TEXT_FULLBRIGHT -> "vec4(240.0, 240.0, 0.0, 1.0)";
            case LINE -> "vec4(240.0, 240.0, 0.0, 1.0)";
            default -> "vec4(0.0, 0.0, 0.0, 1.0)";
        };
        String color = switch (format) {
            case SKY, STARS -> "ColorModulator";
            case SUNRISE_SUNSET, LIGHTNING -> "Color";
            case LEASH, LINE -> "vec4((Color * ColorModulator).rgb, ColorModulator.a)";
            case SKY_TEXTURED -> "vec4(1.0)";
            case SKY_TEXTURED_COLOR -> "Color";
            case TEXTURED, GLINT -> "vec4(1.0)";
            case TEXTURED_COLOR -> "Color";
            case WEATHER, SIGN_TEXT, SIGN_TEXT_FULLBRIGHT, BEACON_BEAM -> "Color";
        };
        String vertex = format == Format.TEXTURED
                ? "vec4(Position + ModelOffset, 1.0)" : "vec4(Position + veyraVertexOffset, 1.0)";
        // Iris' GLYPH serializer computes +Z for each planar text quad; particles use the OpenGL default.
        String normal = hasNormalInput(format) ? "Normal" : "vec3(0.0, 0.0, 1.0)";
        String texture0 = hasTextureCoordinate(format)
                ? "vec4(UV0, 0.0, 1.0)"
                : format == Format.LIGHTNING ? "vec4(0.0, 0.0, 0.0, 1.0)"
                        : "vec4(0.5, 0.5, 0.0, 1.0)";
        String coreInputs = (hasTextureCoordinate(format) ? "#define vaUV0 UV0\n" : "")
                + (hasNormalInput(format) ? "#define vaNormal Normal\n" : "")
                + (hasColorInput(format) ? "#define vaColor Color\n" : "")
                + (hasLightmapInput(format) ? "#define vaUV2 UV2\n"
                : format == Format.LINE || format == Format.SIGN_TEXT_FULLBRIGHT
                ? "#define vaUV2 ivec2(240, 240)\n" : "");
        return """
                vec3 veyraVertexOffset = vec3(0.0);
                #define gl_Vertex %s
                #define gl_Color %s
                #define gl_Normal %s
                #define gl_MultiTexCoord0 %s
                #define gl_MultiTexCoord1 %s
                #define gl_ModelViewProjectionMatrix (ProjMat * ModelViewMat)
                #define gl_ModelViewMatrix ModelViewMat
                #define gl_ProjectionMatrix ProjMat
                #define gl_NormalMatrix transpose(inverse(mat3(ModelViewMat)))
                #define gl_VertexID gl_VertexIndex
                #define vaPosition Position
                #define projectionMatrix ProjMat
                #define modelViewMatrix ModelViewMat
                #define ftransform() ((ProjMat * ModelViewMat) * gl_Vertex)
                #define gl_FogFragCoord veyraFogFragCoord
                %s
                """.formatted(vertex, color, normal, texture0, lightmap, coreInputs);
    }

    private static String leashMain() {
        return "void main() { veyraMinecraftLeashMain(); veyraFogFragCoord = sphericalVertexDistance; veyraShaderPackMain(); }\n";
    }

    private static String lightningMain() {
        return "void main() { veyraMinecraftLightningMain(); veyraFogFragCoord = sphericalVertexDistance; veyraShaderPackMain(); }\n";
    }

    private static String weatherMain() {
        return "void main() { veyraMinecraftSkyMain(); veyraFogFragCoord = sphericalVertexDistance; veyraShaderPackMain(); }\n";
    }

    private static String lineMain(boolean widen) {
        if (!widen) {
            return "void main() { veyraMinecraftLineMain(); veyraFogFragCoord = sphericalVertexDistance; veyraShaderPackMain(); }\n";
        }
        return """
                void main() {
                    veyraMinecraftLineMain();
                    veyraFogFragCoord = sphericalVertexDistance;
                    veyraVertexOffset = Normal;
                    veyraShaderPackMain();
                    vec4 linePosEnd = gl_Position;
                    veyraVertexOffset = vec3(0.0);
                    veyraShaderPackMain();
                    vec4 linePosStart = gl_Position;
                    vec3 ndc1 = linePosStart.xyz / linePosStart.w;
                    vec3 ndc2 = linePosEnd.xyz / linePosEnd.w;
                    vec2 lineScreenDirection = normalize((ndc2.xy - ndc1.xy) * ScreenSize);
                    vec2 lineOffset = vec2(-lineScreenDirection.y, lineScreenDirection.x) * LineWidth / ScreenSize;
                    if (lineOffset.x < 0.0) lineOffset *= -1.0;
                    if (gl_VertexID % 2 == 0) {
                        gl_Position = vec4((ndc1 + vec3(lineOffset, 0.0)) * linePosStart.w, linePosStart.w);
                    } else {
                        gl_Position = vec4((ndc1 - vec3(lineOffset, 0.0)) * linePosStart.w, linePosStart.w);
                    }
                }
                """;
    }

    private static String skyMain(Format format, boolean legacySkyPosition) {
        String initializeColor = switch (format) {
            case SKY, STARS -> "vertexColor = ColorModulator; ";
            case SKY_TEXTURED -> "vertexColor = vec4(1.0); ";
            case TEXTURED, GLINT -> "vertexColor = vec4(1.0); ";
            default -> "";
        };
        // Weather and glint keep the fog distances their vanilla shaders compute.
        String initializeDistances = legacySkyPosition && format == Format.SKY
                ? "sphericalVertexDistance = length(Position); cylindricalVertexDistance = length(Position.xz); "
                : format == Format.STARS || format == Format.SUNRISE_SUNSET
                || isTextureFormat(format) && format != Format.WEATHER && format != Format.GLINT
                ? "sphericalVertexDistance = 0.0; cylindricalVertexDistance = 0.0; " : "";
        return "void main() { veyraMinecraftSkyMain(); " + initializeColor + initializeDistances
                + "veyraFogFragCoord = sphericalVertexDistance; veyraShaderPackMain(); }\n";
    }

    private static boolean isSkyFormat(Format format) {
        return format == Format.SKY || format == Format.STARS || format == Format.SUNRISE_SUNSET;
    }

    private static boolean isTextureFormat(Format format) {
        return format == Format.SKY_TEXTURED || format == Format.SKY_TEXTURED_COLOR
                || format == Format.TEXTURED || format == Format.TEXTURED_COLOR
                || format == Format.WEATHER || format == Format.SIGN_TEXT || format == Format.SIGN_TEXT_FULLBRIGHT
                || format == Format.BEACON_BEAM || format == Format.GLINT;
    }

    private static boolean hasTextureCoordinate(Format format) {
        return format == Format.SKY_TEXTURED || format == Format.SKY_TEXTURED_COLOR
                || format == Format.TEXTURED || format == Format.TEXTURED_COLOR
                || format == Format.WEATHER || format == Format.SIGN_TEXT || format == Format.SIGN_TEXT_FULLBRIGHT
                || format == Format.BEACON_BEAM || format == Format.GLINT;
    }

    private static boolean hasNormalInput(Format format) {
        return format == Format.LINE || format == Format.BEACON_BEAM;
    }

    private static boolean hasColorInput(Format format) {
        return switch (format) {
            case SKY, STARS, SKY_TEXTURED, TEXTURED, GLINT -> false;
            default -> true;
        };
    }

    private static boolean hasLightmapInput(Format format) {
        return format == Format.LEASH || format == Format.WEATHER || format == Format.SIGN_TEXT
                || format == Format.BEACON_BEAM;
    }

    /** Iris core-profile attributes the native input bridge supplies for this format, with their declared types. */
    private static String coreAttributeType(Format format, String name) {
        return switch (name) {
            case "vaPosition" -> "vec3";
            case "vaColor" -> hasColorInput(format) ? "vec4" : null;
            case "vaUV0" -> hasTextureCoordinate(format) ? "vec2" : null;
            case "vaNormal" -> hasNormalInput(format) ? "vec3" : null;
            // Lines and fullbright text carry no lightmap element; the bridge uses gl_MultiTexCoord1's 240.
            case "vaUV2" -> hasLightmapInput(format) || format == Format.LINE
                    || format == Format.SIGN_TEXT_FULLBRIGHT ? "ivec2" : null;
            default -> null;
        };
    }

    private static String parserSafeOutput(String macro, int location, String interpolation, String type, String name) {
        return "#define " + macro + " layout(location = " + location + ") "
                + (interpolation.equals("smooth") ? "" : interpolation + " ") + "out " + type + " " + name + ";\n"
                + macro + "\n";
    }

    private static String mergeInterpolation(String first, String second, String programName, String name) throws IOException {
        if (first != null && second != null && !first.equals(second)) {
            throw new IOException(programName + ".vsh output '" + name + "' has conflicting interpolation qualifiers.");
        }
        return first != null ? first : second != null ? second : "smooth";
    }

    private static TerrainVertexShaderAdapter.PackVarying defaultOutput(String type, String interpolation,
                                                                        int location, String name) {
        return new TerrainVertexShaderAdapter.PackVarying(type, interpolation, location, name, true);
    }

    private static TerrainVertexShaderAdapter.PackVarying aliasedOutput(
            Map<String, TerrainVertexShaderAdapter.PackVarying> outputs, Set<String> names,
            TerrainVertexShaderAdapter.PackVarying fallback) {
        return names.stream().map(outputs::get).filter(java.util.Objects::nonNull).findFirst().orElse(fallback);
    }

    private static Map<String, TerrainVertexShaderAdapter.PackVarying> effectiveOutputs(
            Map<String, TerrainVertexShaderAdapter.PackVarying> outputs, Format format) {
        Map<String, TerrainVertexShaderAdapter.PackVarying> effective = new LinkedHashMap<>(outputs);
        TerrainVertexShaderAdapter.PackVarying color = aliasedOutput(outputs,
                Set.of("color", "glColor", "glcolor", "vertexColor"),
                defaultOutput("vec4", format == Format.LEASH ? "flat" : "smooth", 0, "vertexColor"));
        TerrainVertexShaderAdapter.PackVarying spherical = outputs.getOrDefault("sphericalVertexDistance",
                defaultOutput("float", "smooth", 1, "sphericalVertexDistance"));
        TerrainVertexShaderAdapter.PackVarying cylindrical = outputs.getOrDefault("cylindricalVertexDistance",
                defaultOutput("float", "smooth", 2, "cylindricalVertexDistance"));
        effective.put("vertexColor", color);
        effective.put("color", color);
        effective.put("glColor", color);
        effective.put("glcolor", color);
        effective.put("gl_Color", color);
        effective.put("sphericalVertexDistance", spherical);
        effective.put("cylindricalVertexDistance", cylindrical);
        if (isTextureFormat(format)) {
            TerrainVertexShaderAdapter.PackVarying texCoord = aliasedOutput(outputs,
                    Set.of("texcoord", "texCoord", "texCoord0"),
                    defaultOutput("vec2", "smooth", NATIVE_TEXTURE_COORD_LOCATION, "texCoord0"));
            effective.put("texcoord", texCoord);
            effective.put("texCoord", texCoord);
            effective.put("texCoord0", texCoord);
        }
        if (outputs.containsKey("lmcoord") || outputs.containsKey("lmCoord") || outputs.containsKey("lightMapCoord")) {
            TerrainVertexShaderAdapter.PackVarying lightmap = aliasedOutput(outputs,
                    Set.of("lmCoord", "lmcoord", "lightMapCoord"), null);
            if (lightmap != null) {
                effective.put("lmCoord", lightmap);
                effective.put("lmcoord", lightmap);
                effective.put("lightMapCoord", lightmap);
            }
        }
        return Map.copyOf(effective);
    }

    private static int nextFree(Set<Integer> occupied, int start, int span) {
        for (int candidate = Math.max(5, start); candidate + span <= 32; candidate++) {
            boolean free = true;
            for (int i = candidate; i < candidate + span; i++) free &= !occupied.contains(i);
            if (free) return candidate;
        }
        return -1;
    }

    private static boolean supportedType(String type) {
        return Set.of("float", "vec2", "vec3", "vec4", "int", "ivec2", "ivec3", "ivec4",
                "uint", "uvec2", "uvec3", "uvec4", "mat2", "mat3", "mat4").contains(type);
    }
    private static boolean integerType(String type) { return type.equals("int") || type.startsWith("i") || type.equals("uint") || type.startsWith("uvec"); }
    private static int locationSpan(String type) { return type.equals("mat2") ? 2 : type.equals("mat3") ? 3 : type.equals("mat4") ? 4 : 1; }
    private static String sanitize(String name) { return name.replaceAll("[^A-Za-z0-9_]", "_"); }

    private static String renameMain(String source, String replacement, String programName) throws IOException {
        String masked = ShaderSource.maskBlockAndLineComments(source);
        Matcher matcher = MAIN.matcher(masked);
        if (!matcher.find()) throw new IOException(programName + ".vsh has no main() entrypoint.");
        int start = matcher.start(), end = matcher.end();
        if (matcher.find()) throw new IOException(programName + ".vsh must contain exactly one active main() entrypoint.");
        return source.substring(0, start) + "void " + replacement + "()" + source.substring(end);
    }

    private static String expandCommaOutputs(String source) {
        Matcher matcher = COMMA_OUTPUT.matcher(source);
        StringBuilder expanded = new StringBuilder(source.length());
        int copiedThrough = 0;
        while (matcher.find()) {
            expanded.append(source, copiedThrough, matcher.start());
            String prefix = matcher.group(1);
            String suffix = matcher.group(3);
            for (String name : matcher.group(2).split(",")) {
                expanded.append(prefix).append(name.trim()).append(suffix);
            }
            copiedThrough = matcher.end();
        }
        return expanded.append(source, copiedThrough, source.length()).toString();
    }

    private static String removeUnusedAttributes(String source, String programName, Format format) throws IOException {
        String masked = ShaderSource.maskBlockAndLineComments(source);
        Matcher matcher = ATTRIBUTE.matcher(masked);
        StringBuilder cleaned = new StringBuilder(source.length());
        int copiedThrough = 0;
        while (matcher.find()) {
            String type = matcher.group(1), name = matcher.group(2);
            String withoutDeclaration = masked.substring(0, matcher.start()) + " ".repeat(matcher.end() - matcher.start())
                    + masked.substring(matcher.end());
            boolean used = Pattern.compile("\\b" + Pattern.quote(name) + "\\b").matcher(withoutDeclaration).find();
            String coreType = coreAttributeType(format, name);
            if (coreType != null && !coreType.equals(type)) {
                throw new IOException(programName + ".vsh input '" + name + "' must be declared as " + coreType + ".");
            }
            if (coreType != null) {
                // The native input bridge defines this Iris core attribute from Minecraft's own vertex element.
                cleaned.append(source, copiedThrough, matcher.start());
                copiedThrough = matcher.end();
            } else if (used) {
                String defaultAttribute = nativeDefaultAttribute(format, type, name, programName);
                if (defaultAttribute == null) {
                    throw new IOException(programName + ".vsh vertex input '" + name
                            + "' is not present in Minecraft's " + format.name().toLowerCase() + " vertex format.");
                }
                cleaned.append(source, copiedThrough, matcher.start()).append(defaultAttribute);
                copiedThrough = matcher.end();
            } else {
                cleaned.append(source, copiedThrough, matcher.start());
                copiedThrough = matcher.end();
            }
        }
        return cleaned.append(source, copiedThrough, source.length()).toString();
    }

    private static String nativeDefaultAttribute(Format format, String type, String name, String programName)
            throws IOException {
        // Iris extends only the BLOCK, NEW_ENTITY and glyph formats with these elements; every format this adapter
        // serves otherwise lacks them, so a pack reads OpenGL's generic-attribute default (Photon shares one
        // all-translucent program across particles, lightning and weather).
        if (!(name.equals("mc_Entity") || name.equals("mc_midTexCoord") || name.equals("at_tangent")
                || (format == Format.SIGN_TEXT || format == Format.SIGN_TEXT_FULLBRIGHT)
                && (name.equals("Normal") || name.equals("vaNormal")))) {
            return null;
        }
        if ((format == Format.SIGN_TEXT || format == Format.SIGN_TEXT_FULLBRIGHT)
                && (name.equals("Normal") || name.equals("vaNormal"))) {
            if (!type.equals("vec3")) {
                throw new IOException(programName + ".vsh input '" + name + "' must use vec3.");
            }
            // Iris computes the same +Z normal from each planar glyph quad.
            return "#define " + name + " vec3(0.0, 0.0, 1.0)\n";
        }
        // Iris packs declare these at any width (Photon: vec2 mc_midTexCoord, vec3 mc_Entity).
        if (!Set.of("float", "vec2", "vec3", "vec4").contains(type)) {
            throw new IOException(programName + ".vsh input '" + name + "' must be declared as float or a float vector.");
        }
        if (name.equals("at_tangent") && format == Format.BEACON_BEAM) {
            // Iris extends BLOCK to its TERRAIN format and derives the tangent from each quad's UVs on the CPU.
            // Beam faces are axis-aligned, so build the same kind of unit tangent orthogonal to the face normal
            // that Iris' NormalHelper falls back to; it only orients normal maps, never the surface normal.
            return "#define at_tangent " + narrowVec4("vec4(normalize(abs(Normal.y) < 0.9 ? vec3(Normal.z, 0.0, "
                    + "-Normal.x) : vec3(0.0, -Normal.z, Normal.y)), 1.0)", type) + "\n";
        }
        if (name.equals("at_tangent") && (format == Format.SIGN_TEXT || format == Format.SIGN_TEXT_FULLBRIGHT)) {
            // Iris' GLYPH format derives a tangent per planar glyph quad: u runs along +X and v down +Y with
            // the +Z normal above, so NormalHelper's handedness test (tangent x normal = -Y) yields -1.
            return "#define at_tangent " + narrowVec4("vec4(1.0, 0.0, 0.0, -1.0)", type) + "\n";
        }
        // Iris maps WORLD_BORDER to TEXTURED and draws particles with the vanilla PARTICLE format;
        // neither carries these elements.
        // Match OpenGL's generic-attribute default for pack declarations absent from that format.
        // Beacon beams differ: Iris' TERRAIN format fills mc_midTexCoord per quad and Veyra cannot rebuild it in
        // the shader, so packs that bend beams by mid-texture position (none of the pinned packs) would see 0.
        return "#define " + name + " " + narrowVec4("vec4(0.0, 0.0, 0.0, 1.0)", type) + "\n";
    }

    private static String narrowVec4(String value, String type) {
        return switch (type) {
            case "float" -> "(" + value + ").x";
            case "vec2" -> "(" + value + ").xy";
            case "vec3" -> "(" + value + ").xyz";
            default -> value;
        };
    }

    private static MainFunction findMain(String source, String owner) throws IOException {
        String uncommented = ShaderSource.maskBlockAndLineComments(source);
        Matcher matcher = MAIN.matcher(uncommented);
        if (!matcher.find()) throw new IOException(owner + " has no main() entrypoint.");
        int open = uncommented.indexOf('{', matcher.end());
        if (open < 0) throw new IOException(owner + " main() has no body.");
        int depth = 0;
        for (int i = open; i < uncommented.length(); i++) {
            if (uncommented.charAt(i) == '{') depth++;
            else if (uncommented.charAt(i) == '}' && --depth == 0) return new MainFunction(matcher.start(), matcher.end(), i);
        }
        throw new IOException(owner + " main() has unmatched braces.");
    }

    /** {@code renderStage} is the Iris stage of the drawing pipeline, for the linked fragment's renderStage. */
    record AdaptedStage(String source, Map<String, TerrainVertexShaderAdapter.PackVarying> varyings,
                        boolean usesNoiseSampler, Integer renderStage) { }
    private record PreparedStage(String source, List<String> extensions, String uniformBridge,
                                 String outputDeclarations, Map<String, TerrainVertexShaderAdapter.PackVarying> outputs,
                                 boolean usesNoiseSampler, boolean usesFogCoord) { }
    private record OutputBridge(String source, String declarationsAndMacros,
                                Map<String, TerrainVertexShaderAdapter.PackVarying> varyings) { }
    private record SamplerBridge(String source, String bridge, boolean usesNoiseSampler) { }
    private record FixedOutput(String type, int location, String variable) { }
    private record MainFunction(int start, int end, int closeBrace) { }
}
