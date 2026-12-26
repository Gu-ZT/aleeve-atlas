package dev.dubhe.map.client.iso;

import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.textures.GpuTexture;
import dev.dubhe.map.AleeveAtlas;
import dev.dubhe.map.iso.IsoLightScene;
import dev.dubhe.map.iso.IsoTileImage;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL42;
import org.lwjgl.opengl.GL43;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/// 2.5D 地形光照与金字塔降采样计算着色器调度器（直接经由 OpenGL 4.3 Compute Shader 执行，不支持时自动回退 CPU）。
public final class IsoCompute implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger("aleeve_atlas/isotiles");
    private static final ResourceLocation LIGHTING_SHADER = AleeveAtlas.id("shaders/compute/iso_lighting.csh");
    private static final ResourceLocation REDUCE_SHADER = AleeveAtlas.id("shaders/compute/iso_reduce.csh");
    private static final String LIGHTING_CLASSPATH = "/assets/" + AleeveAtlas.MOD_ID + "/shaders/compute/iso_lighting.csh";
    private static final String REDUCE_CLASSPATH = "/assets/" + AleeveAtlas.MOD_ID + "/shaders/compute/iso_reduce.csh";

    private int lightingProgram;
    private int reduceProgram;
    private int ssbo;
    private int ssboCapacity;
    private ByteBuffer staging;
    private boolean initialized;
    private boolean failed;

    boolean available() {
        if (this.failed || Boolean.getBoolean("aleeve_atlas.cpuLighting")) {
            return false;
        }
        if (!this.initialized) {
            this.initialized = true;
            this.initPrograms();
        }
        return !this.failed && this.lightingProgram != 0 && this.reduceProgram != 0;
    }

    private void initPrograms() {
        try {
            var caps = GL.getCapabilities();
            if (!caps.OpenGL43 && !(caps.GL_ARB_compute_shader
                    && caps.GL_ARB_shader_storage_buffer_object
                    && caps.GL_ARB_shader_image_load_store)) {
                this.failed = true;
                LOGGER.info("OpenGL 4.3 compute shaders unavailable; using CPU terrain lighting");
                return;
            }
            this.lightingProgram = compileComputeProgram(readShaderSource(LIGHTING_SHADER, LIGHTING_CLASSPATH), "iso_lighting");
            this.reduceProgram = compileComputeProgram(readShaderSource(REDUCE_SHADER, REDUCE_CLASSPATH), "iso_reduce");
            LOGGER.info("2.5D GPU compute shaders initialized (lighting={}, reduce={})",
                    this.lightingProgram, this.reduceProgram);
        } catch (Throwable ex) {
            this.failed = true;
            this.deletePrograms();
            LOGGER.warn("Failed to initialize 2.5D GPU compute shaders; falling back to CPU", ex);
        }
    }

    private static String readShaderSource(ResourceLocation resourceId, String classpathFallback) throws IOException {
        var resource = Minecraft.getInstance().getResourceManager().getResource(resourceId);
        if (resource.isPresent()) {
            try (InputStream in = resource.get().open()) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        }
        try (InputStream in = IsoCompute.class.getResourceAsStream(classpathFallback)) {
            if (in == null) {
                throw new IOException("Missing compute shader resource: " + resourceId);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static int compileComputeProgram(String source, String name) {
        int shader = GL20.glCreateShader(GL43.GL_COMPUTE_SHADER);
        int program = 0;
        try {
            GL20.glShaderSource(shader, source);
            GL20.glCompileShader(shader);
            if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
                String log = GL20.glGetShaderInfoLog(shader);
                throw new IllegalStateException("Compute shader compile failed (" + name + "): " + log);
            }
            program = GL20.glCreateProgram();
            GL20.glAttachShader(program, shader);
            GL20.glLinkProgram(program);
            if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
                String log = GL20.glGetProgramInfoLog(program);
                throw new IllegalStateException("Compute program link failed (" + name + "): " + log);
            }
            int linked = program;
            program = 0;
            return linked;
        } finally {
            GL20.glDeleteShader(shader);
            if (program != 0) {
                GL20.glDeleteProgram(program);
            }
        }
    }

    boolean reduce(GpuTexture source, GpuTexture target) {
        if (!this.available() || !(source instanceof GlTexture glSource) || !(target instanceof GlTexture glTarget)) {
            return false;
        }
        int prevProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        try {
            GL20.glUseProgram(this.reduceProgram);
            GL42.glBindImageTexture(0, glSource.glId(), 0, false, 0, GL15.GL_READ_ONLY, GL11.GL_RGBA8);
            GL42.glBindImageTexture(1, glTarget.glId(), 0, false, 0, GL15.GL_WRITE_ONLY, GL11.GL_RGBA8);
            GL43.glDispatchCompute(4, 4, 1);
            GL42.glMemoryBarrier(GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT
                    | GL42.GL_TEXTURE_FETCH_BARRIER_BIT
                    | GL42.GL_TEXTURE_UPDATE_BARRIER_BIT);
            return true;
        } catch (RuntimeException | LinkageError ex) {
            this.failed = true;
            LOGGER.warn("Using CPU terrain downsampling", ex);
            return false;
        } finally {
            GL42.glBindImageTexture(0, 0, 0, false, 0, GL15.GL_READ_ONLY, GL11.GL_RGBA8);
            GL42.glBindImageTexture(1, 0, 0, false, 0, GL15.GL_WRITE_ONLY, GL11.GL_RGBA8);
            GL20.glUseProgram(prevProgram);
        }
    }

    boolean dispatch(IsoLightScene scene, GpuTexture target) {
        if (!this.available() || !(target instanceof GlTexture glTarget)) {
            return false;
        }
        int prevProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        try {
            int bytes = scene.bytes();
            if (this.ssbo == 0 || this.ssboCapacity < bytes) {
                this.freeBuffer();
                int size = Math.ceilDiv(bytes, 262144) * 262144;
                this.ssbo = GL15.glGenBuffers();
                this.ssboCapacity = size;
                this.staging = MemoryUtil.memAlloc(size);
                GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, this.ssbo);
                GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, size, GL15.GL_DYNAMIC_DRAW);
            } else {
                GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, this.ssbo);
            }
            this.staging.clear().limit(bytes);
            scene.writeTo(this.staging);
            GL15.glBufferSubData(GL43.GL_SHADER_STORAGE_BUFFER, 0, this.staging);
            GL30.glBindBufferRange(GL43.GL_SHADER_STORAGE_BUFFER, 0, this.ssbo, 0, bytes);
            GL42.glBindImageTexture(1, glTarget.glId(), 0, false, 0, GL15.GL_READ_WRITE, GL11.GL_RGBA8);
            GL20.glUseProgram(this.lightingProgram);
            GL43.glDispatchCompute(IsoTileImage.WIDTH / 8, IsoTileImage.HEIGHT / 8, 1);
            GL42.glMemoryBarrier(GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT
                    | GL42.GL_TEXTURE_FETCH_BARRIER_BIT
                    | GL42.GL_TEXTURE_UPDATE_BARRIER_BIT
                    | GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
            return true;
        } catch (RuntimeException | LinkageError ex) {
            this.failed = true;
            LOGGER.warn("Using CPU terrain lighting after compute failure", ex);
            return false;
        } finally {
            GL42.glBindImageTexture(1, 0, 0, false, 0, GL15.GL_READ_WRITE, GL11.GL_RGBA8);
            GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 0, 0);
            GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
            GL20.glUseProgram(prevProgram);
        }
    }

    private void freeBuffer() {
        if (this.ssbo != 0) {
            GL15.glDeleteBuffers(this.ssbo);
            this.ssbo = 0;
        }
        this.ssboCapacity = 0;
        if (this.staging != null) {
            MemoryUtil.memFree(this.staging);
            this.staging = null;
        }
    }

    private void deletePrograms() {
        if (this.lightingProgram != 0) {
            GL20.glDeleteProgram(this.lightingProgram);
            this.lightingProgram = 0;
        }
        if (this.reduceProgram != 0) {
            GL20.glDeleteProgram(this.reduceProgram);
            this.reduceProgram = 0;
        }
    }

    @Override
    public void close() {
        this.freeBuffer();
        this.deletePrograms();
        this.initialized = false;
    }
}
