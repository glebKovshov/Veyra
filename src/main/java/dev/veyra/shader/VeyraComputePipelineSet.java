package dev.veyra.shader;

import dev.veyra.vulkan.VeyraComputeResources;
import dev.veyra.vulkan.VeyraDeviceFeatures;
import dev.veyra.vulkan.VeyraImageDescriptor;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.shader.descriptor.ImageDescriptor;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.shader.Pipeline;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.lwjgl.vulkan.VK10.*;

/** Owns active setup, begin, shadow, and post-processing compute stages and their shared images. */
public final class VeyraComputePipelineSet implements AutoCloseable {
    private final VeyraComputeResources resources;
    private final List<Dispatch> stages;
    private final int shadowMapResolution;
    private final Map<String, List<Dispatch>> dispatchesByProgram;
    private final Map<ShaderPassPhase, List<String>> postPrograms;
    private final List<String> beginPrograms, shadowPrograms, setupPrograms;
    private final List<Dispatch> shadowCompositeStages;
    private boolean closed;

    private VeyraComputePipelineSet(VeyraComputeResources resources, List<Dispatch> stages,
                                    int shadowMapResolution) {
        this.resources = resources;
        this.stages = List.copyOf(stages);
        this.shadowMapResolution = shadowMapResolution;
        Map<String, List<Dispatch>> grouped = new LinkedHashMap<>();
        Map<ShaderPassPhase, LinkedHashSet<String>> post = new EnumMap<>(ShaderPassPhase.class);
        Set<String> begin = new LinkedHashSet<>(), shadow = new LinkedHashSet<>(), setup = new LinkedHashSet<>();
        List<Dispatch> shadowComposite = new ArrayList<>();
        for (Dispatch stage : this.stages) {
            String name = stage.programName();
            String file = stage.stageProgram() + ".csh";
            grouped.computeIfAbsent(name, key -> new ArrayList<>()).add(stage);
            if (isBeginComputeFile(file)) begin.add(name);
            if (isPreShadowComputeFile(file)) shadow.add(name);
            else if (isShadowComputeFile(name + ".csh")) shadowComposite.add(stage);
            else if (isSetupComputeFile(file)) setup.add(name);
            else {
                ShaderPassPhase phase = ShaderPassPhase.forProgram(name);
                post.computeIfAbsent(phase, key -> new LinkedHashSet<>()).add(name);
            }
        }
        grouped.replaceAll((key, entries) -> List.copyOf(entries));
        dispatchesByProgram = Map.copyOf(grouped);
        Map<ShaderPassPhase, List<String>> names = new EnumMap<>(ShaderPassPhase.class);
        post.forEach((phase, entries) -> names.put(phase, List.copyOf(entries)));
        postPrograms = Map.copyOf(names);
        beginPrograms = List.copyOf(begin);
        shadowPrograms = List.copyOf(shadow);
        setupPrograms = List.copyOf(setup);
        shadowCompositeStages = List.copyOf(shadowComposite);
    }

    public static VeyraComputePipelineSet compile(ShaderPack pack) throws IOException {
        List<String> files = pack.activeComputeStageFiles();
        int shadowMapResolution = pack.readShadowSettings().resolution();
        if (files.stream().anyMatch(file -> isShadowComputeFile(file))
                && !VeyraDeviceFeatures.supportsShadowVoxelWrites()) {
            throw new IOException("The Vulkan device cannot enable vertexPipelineStoresAndAtomics and "
                    + "shaderStorageImageExtendedFormats required by shadow voxel lighting.");
        }

        ShaderPackImageProperties properties = pack.readImageProperties();
        ShaderPackStorageBufferProperties storageBufferProperties = pack.readStorageBufferProperties();
        VeyraStorageBufferResources storageBuffers = VeyraStorageBufferResources.active();
        List<ComputeShaderAdapter.AdaptedStage> adapted = new ArrayList<>(files.size());
        Map<Integer, ColorTargetSettings> colorSettings = files.isEmpty() ? Map.of()
                : pack.readColorTargetSettings(1, 1, 16384);
        for (String file : files) {
            String source = pack.readComputeStage(file)
                    .orElseThrow(() -> new IOException("The pack no longer contains " + file + "."));
            adapted.add(ComputeShaderAdapter.adapt(file, source, properties, colorSettings));
        }

        Set<String> graphicsImageNames = new LinkedHashSet<>();
        for (String file : pack.stageFiles().stream().sorted().toList()) {
            if (!file.endsWith(".vsh") && !file.endsWith(".fsh")) continue;
            String program = file.substring(0, file.lastIndexOf('.'));
            if (!pack.isProgramEnabled(program)) continue;
            var source = pack.readStage(file);
            if (source.isEmpty()) continue;
            var stage = ShaderPackImageBindings.prepare(file, source.get(), properties);
            stage.resources().stream().map(ComputeShaderAdapter.OpaqueResource::imageName)
                    .forEach(graphicsImageNames::add);
        }

        if (files.isEmpty() && graphicsImageNames.isEmpty()) return null;

        VeyraComputeResources resources = VeyraComputeResources.create(properties, adapted, graphicsImageNames);
        List<Dispatch> compiled = new ArrayList<>(adapted.size());
        try {
            for (int index = 0; index < adapted.size(); index++) {
                String file = files.get(index);
                ComputeShaderAdapter.AdaptedStage shader = adapted.get(index);
                String stageProgram = file.substring(0, file.length() - ".csh".length());
                String program = computeProgramName(file);
                ShaderPackStorageBufferProperties.IndirectDispatch indirect = null;
                VeyraStorageBufferResources.StorageBuffer indirectBuffer = null;
                if (storageBufferProperties.indirectDispatches().containsKey(stageProgram)) {
                    if (storageBuffers == null) {
                        throw new IOException("indirect." + stageProgram + " requires active shader-pack storage-buffer resources.");
                    }
                    indirect = storageBufferProperties.validateIndirectDispatch(
                            stageProgram, storageBuffers.viewWidth(), storageBuffers.viewHeight());
                    indirectBuffer = storageBuffers.storageBuffer(indirect.bufferBinding());
                }
                VeyraComputePipeline pipeline = VeyraComputePipeline.create(
                        stageProgram,
                        shader, resources.descriptors(index));
                compiled.add(new Dispatch(program, stageProgram, pipeline, shader.workGroupDispatch(),
                        shader.localSizeX(), shader.localSizeY(), indirectBuffer,
                        indirect == null ? 0 : indirect.offsetInBuffer()));
            }
            return new VeyraComputePipelineSet(resources, compiled, shadowMapResolution);
        } catch (IOException | RuntimeException exception) {
            compiled.forEach(dispatch -> dispatch.pipeline().scheduleCleanUp());
            resources.close();
            throw exception;
        }
    }

    public void clearForFrame(int frameCounter) {
        ensureOpen();
        resources.clearForFrame(frameCounter);
    }

    ShaderPackImageBindings.Plan bindGraphicsImages(Pipeline.Builder builder,
                                                   ShaderPackImageBindings.PreparedStage... stages) throws IOException {
        ensureOpen();
        int firstBinding = builder.getUBOs().size() + builder.getImageDescriptors().size();
        var plan = ShaderPackImageBindings.plan(firstBinding, stages);
        for (var descriptor : resources.graphicsDescriptors(List.copyOf(plan.resources().values()))) {
            builder.addImageDescriptor(descriptor);
        }
        return plan;
    }

    /** Binds native graphics descriptors to the same custom images used by shadowcomp. */
    void bindRenderPipelineImages(GraphicsPipeline pipeline,
                                  ShaderPackImageBindings.PreparedStage... stages) throws IOException {
        ensureOpen();
        var plan = ShaderPackImageBindings.plan(0, stages);
        List<ImageDescriptor> descriptors = pipeline.getImageDescriptors();
        for (var resource : plan.resources().values()) {
            ImageDescriptor nativeDescriptor = pipeline.getImageDescriptor(resource.name());
            if (nativeDescriptor == null) {
                throw new IOException("VulkanMod did not expose the custom image '" + resource.name() + "'.");
            }
            int descriptorIndex = descriptors.indexOf(nativeDescriptor);
            if (descriptorIndex < 0) {
                throw new IOException("VulkanMod's custom image '" + resource.name()
                        + "' is missing from the native image descriptor list.");
            }
            var nativeBinding = new ComputeShaderAdapter.OpaqueResource(resource.name(), resource.glslType(),
                    resource.qualifier(), resource.imageName(), resource.storageImage(), resource.format(),
                    nativeDescriptor.getBinding());
            VeyraImageDescriptor replacement = resources.graphicsDescriptors(List.of(nativeBinding)).get(0);
            if (resource.storageImage()) {
                if (!nativeDescriptor.isStorageImage()) {
                    throw new IOException("VulkanMod compiled graphics storage image '" + resource.name()
                            + "' as a sampled image.");
                }
                if (nativeDescriptor.getImage() != replacement.getImage()) {
                    throw new IOException("VulkanMod's graphics storage image '" + resource.name()
                            + "' is not bound to the shader-pack's shared image.");
                }
                if (nativeDescriptor.getLayout() != VK_IMAGE_LAYOUT_GENERAL) {
                    throw new IOException("Graphics storage image '" + resource.name()
                            + "' is not bound in GENERAL layout.");
                }
                continue;
            }
            // Shared images stay in GENERAL across shadow writes, compute dispatch and graphics sampling.
            // The descriptor layout must match the image's actual Vulkan layout.
            try {
                descriptors.set(descriptorIndex, replacement);
            } catch (UnsupportedOperationException exception) {
                throw new IOException("VulkanMod's native image descriptor list is immutable; cannot bind custom sampler '"
                        + resource.name() + "'.", exception);
            }
        }
    }

    VeyraImageDescriptor graphicsImageDescriptor(ComputeShaderAdapter.OpaqueResource binding) throws IOException {
        ensureOpen();
        return resources.graphicsDescriptors(List.of(binding)).getFirst();
    }

    /** Makes shadow image writes visible even when no compute stage follows the shadow pass. */
    public void dispatchAfterShadowPass(int renderWidth, int renderHeight) {
        ensureOpen();
        if (resources.estimatedBytes() > 0) {
            VkCommandBuffer commandBuffer = Renderer.getCommandBuffer();
            if (!Renderer.isRecording() || commandBuffer == null
                    || Renderer.getInstance().getBoundRenderPass() != null) {
                throw new IllegalStateException("Shadow image barriers require an active Vulkan frame outside a render pass.");
            }
            VeyraComputePipeline.memoryBarrier(commandBuffer,
                    VK_PIPELINE_STAGE_ALL_GRAPHICS_BIT,
                    VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_ALL_GRAPHICS_BIT,
                    VK_ACCESS_SHADER_WRITE_BIT,
                    VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT);
        }
        dispatch(shadowCompositeStages,
                renderWidth, renderHeight);
    }

    /** Returns the active post-compute program names in Iris pass order. */
    public List<String> programNames(ShaderPassPhase phase) {
        ensureOpen();
        return postPrograms.getOrDefault(phase, List.of());
    }

    /** Returns begin compute programs in pass/component order for dispatch before the shadow map. */
    public List<String> beginProgramNames() {
        ensureOpen();
        return beginPrograms;
    }

    /** Returns Iris' pre-shadow compute family in its original component order. */
    public List<String> shadowProgramNames() {
        ensureOpen();
        return shadowPrograms;
    }

    /** Dispatches shadow compute once per frame using Iris' square shadow-map dimensions. */
    public void dispatchBeforeShadowPass() {
        ensureOpen();
        for (String programName : shadowProgramNames()) {
            dispatchProgram(programName, shadowMapResolution, shadowMapResolution);
        }
    }

    /** Dispatches begin compute programs before the world shadow pass. */
    public void dispatchBeginPrograms(int renderWidth, int renderHeight) {
        ensureOpen();
        for (String programName : beginProgramNames()) {
            dispatchProgram(programName, renderWidth, renderHeight);
        }
    }

    /** Returns setup compute programs in pass/component order for one-time pipeline initialization. */
    public List<String> setupProgramNames() {
        ensureOpen();
        return setupPrograms;
    }

    /** Dispatches setup programs once after the compute pipeline is installed or resized. */
    public void dispatchSetupPrograms() {
        ensureOpen();
        for (String programName : setupProgramNames()) {
            // Iris resolves setup workGroupsRender against 1x1, including after a viewport resize.
            dispatchProgram(programName, 1, 1);
        }
    }

    public boolean hasShadowComputeStages() {
        ensureOpen();
        return !shadowPrograms.isEmpty() || !shadowCompositeStages.isEmpty();
    }

    /** Dispatches the component sequence attached to a single Iris post-processing program. */
    public void dispatchProgram(String programName, int renderWidth, int renderHeight) {
        ensureOpen();
        dispatch(dispatchesByProgram.getOrDefault(programName, List.of()),
                renderWidth, renderHeight);
    }

    private void dispatch(List<Dispatch> selectedStages, int renderWidth, int renderHeight) {
        if (selectedStages.isEmpty()) return;
        List<ResolvedDispatch> resolvedStages = new ArrayList<>(selectedStages.size());
        for (Dispatch dispatch : selectedStages) {
            if (dispatch.indirectBuffer() != null) {
                resolvedStages.add(new ResolvedDispatch(dispatch.pipeline(), 0, 0, 0,
                        dispatch.indirectBuffer(), dispatch.indirectOffset()));
                continue;
            }
            int[] groups = dispatch.workGroups().resolve(renderWidth, renderHeight,
                    dispatch.localSizeX(), dispatch.localSizeY());
            if (groups[0] == 0 || groups[1] == 0 || groups[2] == 0) continue;
            resolvedStages.add(new ResolvedDispatch(dispatch.pipeline(), groups[0], groups[1], groups[2], null, 0));
        }
        if (resolvedStages.isEmpty()) return;
        VkCommandBuffer commandBuffer = Renderer.getCommandBuffer();
        if (!Renderer.isRecording() || commandBuffer == null) {
            throw new IllegalStateException("Shader-pack compute stages can only dispatch while VulkanMod records a frame.");
        }
        if (Renderer.getInstance().getBoundRenderPass() != null) {
            throw new IllegalStateException("Shader-pack compute stages cannot dispatch inside a render pass.");
        }
        VeyraComputePipeline.memoryBarrier(commandBuffer,
                VK_PIPELINE_STAGE_ALL_GRAPHICS_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT
                        | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_ALL_GRAPHICS_BIT
                        | VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT,
                VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,
                VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_INDIRECT_COMMAND_READ_BIT
                        | VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
        for (int index = 0; index < resolvedStages.size(); index++) {
            ResolvedDispatch dispatch = resolvedStages.get(index);
            if (dispatch.indirectBuffer() == null) {
                dispatch.pipeline().dispatchWorkGroups(dispatch.x(), dispatch.y(), dispatch.z());
            } else {
                dispatch.pipeline().dispatchIndirect(dispatch.indirectBuffer().buffer().getId(), dispatch.indirectOffset());
            }
            dispatch.pipeline().finishColorTargetAccess();
            if (index + 1 < resolvedStages.size()) {
                VeyraComputePipeline.memoryBarrier(commandBuffer,
                        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT,
                        VK_ACCESS_SHADER_WRITE_BIT,
                        VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_INDIRECT_COMMAND_READ_BIT);
            }
        }
        VeyraComputePipeline.memoryBarrier(commandBuffer,
                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_ALL_GRAPHICS_BIT
                        | VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT,
                VK_ACCESS_SHADER_WRITE_BIT,
                VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_INDIRECT_COMMAND_READ_BIT
                        | VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
    }

    public Set<Integer> colorTargetIndices() {
        Set<Integer> indices = new LinkedHashSet<>();
        for (int stage = 0; stage < stages.size(); stage++) {
            for (var descriptor : resources.descriptors(stage)) {
                if (descriptor.isColorTarget()) indices.add(descriptor.colorTargetIndex());
            }
        }
        return Set.copyOf(indices);
    }

    public Set<Integer> storageColorTargetIndices() {
        Set<Integer> indices = new LinkedHashSet<>();
        for (int stage = 0; stage < stages.size(); stage++) {
            for (var descriptor : resources.descriptors(stage)) {
                if (descriptor.isColorTarget() && descriptor.isStorageImage()) indices.add(descriptor.colorTargetIndex());
            }
        }
        return Set.copyOf(indices);
    }

    public int stageCount() {
        return stages.size();
    }

    public long estimatedImageBytes() {
        return resources.estimatedBytes();
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        stages.forEach(dispatch -> dispatch.pipeline().scheduleCleanUp());
        resources.close();
    }

    private void ensureOpen() {
        if (closed) throw new IllegalStateException("Compute pipeline set has already been released.");
    }

    private record Dispatch(String programName, String stageProgram,
                            VeyraComputePipeline pipeline,
                            ComputeWorkGroupDispatch workGroups,
                            int localSizeX, int localSizeY,
                            VeyraStorageBufferResources.StorageBuffer indirectBuffer, int indirectOffset) {
    }

    private record ResolvedDispatch(VeyraComputePipeline pipeline, int x, int y, int z,
                                    VeyraStorageBufferResources.StorageBuffer indirectBuffer, int indirectOffset) {
    }

    private static String computeProgramName(String file) {
        String program = file.substring(0, file.length() - ".csh".length());
        return program.replaceFirst("_[a-z]$", "");
    }

    private static boolean isShadowComputeFile(String file) {
        return file.matches("shadowcomp(?:[1-9][0-9]?)?(?:_[a-z])?\\.csh");
    }

    private static boolean isPreShadowComputeFile(String file) {
        return file.matches("shadow(?:_[a-z])?\\.csh");
    }

    private static boolean isBeginComputeFile(String file) {
        return file.matches("begin(?:[1-9][0-9]?)?(?:_[a-z])?\\.csh");
    }

    private static boolean isSetupComputeFile(String file) {
        return file.matches("setup(?:[1-9][0-9]?)?(?:_[a-z])?\\.csh");
    }
}
