package dev.dubhe.map.client.iso;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.textures.GpuTexture;
import dev.anvilcraft.lib.v2.rendering.event.RegisterComputePipelinesEvent;
import dev.anvilcraft.lib.v2.rendering.extension.blaze3d.ALRCommandEncoderExtension;
import dev.anvilcraft.lib.v2.rendering.extension.blaze3d.MemoryBarrierFlag;
import dev.anvilcraft.lib.v2.rendering.extension.blaze3d.compute.ALRComputeCapabilities;
import dev.anvilcraft.lib.v2.rendering.extension.blaze3d.compute.pipeline.ALRComputePipeline;
import dev.anvilcraft.lib.v2.rendering.extension.blaze3d.compute.shader.ALRComputeProgramInstance;
import dev.anvilcraft.lib.v2.rendering.extension.blaze3d.compute.shader.ALRComputeShaderManager;
import dev.anvilcraft.lib.v2.rendering.foundation.buffers.GpuBufferConstants;
import dev.dubhe.map.AleeveAtlas;
import dev.dubhe.map.iso.IsoLightScene;
import dev.dubhe.map.iso.IsoTileImage;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;

/// 只在渲染线程提交。缓冲区按需扩容，由同一命令队列顺序上传和消费，不同步回读。
@EventBusSubscriber(modid = AleeveAtlas.MOD_ID, value = Dist.CLIENT)
public final class IsoCompute implements AutoCloseable {
    private static final ALRComputePipeline LIGHTING = ALRComputePipeline.builder()
            .withName(AleeveAtlas.id("iso_lighting"))
            .withShader(AleeveAtlas.id("compute/iso_lighting.csh"))
            .withShaderStorage("Scene")
            .withReadWriteImage("Tile")
            .build();
    private static final ALRComputePipeline REDUCE = ALRComputePipeline.builder()
            .withName(AleeveAtlas.id("iso_reduce"))
            .withShader(AleeveAtlas.id("compute/iso_reduce.csh"))
            .withReadOnlyImage("Source")
            .withWriteOnlyImage("Pyramid")
            .build();
    private GpuBuffer input;
    private ByteBuffer staging;
    private boolean failed;

    @SubscribeEvent
    public static void register(RegisterComputePipelinesEvent event) {
        if (!Boolean.getBoolean("aleeve_atlas.cpuLighting")) {
            event.registerPipeline(LIGHTING);
            event.registerPipeline(REDUCE);
        }
    }

    boolean available() {
        if (this.failed || !ALRComputeCapabilities.isComputeSupported()) return false;
        var program = ALRComputeShaderManager.INSTANCE.getShader(LIGHTING);
        return program != null && program != ALRComputeProgramInstance.INVALID;
    }

    boolean reduce(GpuTexture source, GpuTexture target) {
        if (!this.available()) return false;
        try {
            var commands = RenderSystem.getDevice().createCommandEncoder();
            try (var pass = ((ALRCommandEncoderExtension) commands).alrCreateComputePass()) {
                pass.setPipeline(REDUCE);
                pass.bindImage(0, source, true, false);
                pass.bindImage(1, target, false, true);
                pass.dispatchWorkgroups(4, 4, 1);
                pass.memoryBarrier(MemoryBarrierFlag.SHADER_IMAGE_ACCESS_BARRIER,
                        MemoryBarrierFlag.TEXTURE_FETCH_BARRIER, MemoryBarrierFlag.TEXTURE_UPDATE_BARRIER);
            }
            return true;
        } catch (RuntimeException | LinkageError ex) {
            this.failed = true;
            LoggerFactory.getLogger("aleeve_atlas/isotiles").warn("Using CPU terrain downsampling", ex);
            return false;
        }
    }

    boolean dispatch(IsoLightScene scene, GpuTexture target) {
        if (!this.available()) return false;
        try {
            int bytes = scene.bytes();
            if (this.input == null || this.input.size() < bytes) {
                this.close();
                int size = Math.ceilDiv(bytes, 262144) * 262144;
                this.input = RenderSystem.getDevice().createBuffer(() -> "aleeve_atlas lighting",
                        GpuBuffer.USAGE_COPY_DST | GpuBufferConstants.USAGE_SHADER_STORAGE, size);
                this.staging = MemoryUtil.memAlloc(size);
            }
            this.staging.clear().limit(bytes);
            scene.writeTo(this.staging);
            var commands = RenderSystem.getDevice().createCommandEncoder();
            var slice = this.input.slice(0, bytes);
            commands.writeToBuffer(slice, this.staging);
            try (var pass = ((ALRCommandEncoderExtension) commands).alrCreateComputePass()) {
                pass.setPipeline(LIGHTING);
                pass.bindShaderStorage(0, slice);
                pass.bindImage(1, target, true, true);
                pass.dispatchWorkgroups(IsoTileImage.WIDTH / 8, IsoTileImage.HEIGHT / 8, 1);
                pass.memoryBarrier(MemoryBarrierFlag.SHADER_IMAGE_ACCESS_BARRIER,
                        MemoryBarrierFlag.TEXTURE_FETCH_BARRIER, MemoryBarrierFlag.TEXTURE_UPDATE_BARRIER,
                        MemoryBarrierFlag.BUFFER_UPDATE_BARRIER);
            }
            return true;
        } catch (RuntimeException | LinkageError ex) {
            this.failed = true;
            LoggerFactory.getLogger("aleeve_atlas/isotiles").warn("Using CPU terrain lighting after compute failure", ex);
            return false;
        }
    }

    @Override
    public void close() {
        if (this.input != null) this.input.close();
        if (this.staging != null) MemoryUtil.memFree(this.staging);
        this.input = null;
        this.staging = null;
    }
}
