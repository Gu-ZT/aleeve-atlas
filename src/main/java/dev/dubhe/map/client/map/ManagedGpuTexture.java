package dev.dubhe.map.client.map;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

/// OpenGL 2D 纹理资源及其非持有式 `TextureManager` 注册句柄（1.21.4 兼容层）。
public final class ManagedGpuTexture implements AutoCloseable {
    private static int readFbo;
    private static int drawFbo;

    private final int glId;
    private final int width;
    private final int height;
    private boolean closed;

    private ManagedGpuTexture(int glId, int width, int height) {
        this.glId = glId;
        this.width = width;
        this.height = height;
    }

    public static ManagedGpuTexture createEmpty(int width, int height, boolean linearMin, boolean linearMag) {
        RenderSystem.assertOnRenderThreadOrInit();
        int tex = GL11.glGenTextures();
        int prev = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER,
                linearMin ? GL11.GL_LINEAR : GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER,
                linearMag ? GL11.GL_LINEAR : GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_BASE_LEVEL, 0);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, 0);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, width, height, 0,
                GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, prev);
        return new ManagedGpuTexture(tex, width, height);
    }

    public static ManagedGpuTexture from2dImage(NativeImage image, boolean linearMin, boolean linearMag) {
        ManagedGpuTexture texture = createEmpty(image.getWidth(), image.getHeight(), linearMin, linearMag);
        texture.upload(image);
        return texture;
    }

    public static ManagedGpuTexture from2dImage(NativeImage image, boolean linear) {
        return from2dImage(image, linear, linear);
    }

    private static final java.lang.reflect.Field NATIVE_IMAGE_PIXELS = resolvePixelsField();

    private static java.lang.reflect.Field resolvePixelsField() {
        try {
            var field = NativeImage.class.getDeclaredField("pixels");
            field.setAccessible(true);
            return field;
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    public static ByteBuffer pixelBytes(NativeImage image) {
        try {
            long pointer = NATIVE_IMAGE_PIXELS.getLong(image);
            if (pointer == 0L) {
                throw new IllegalStateException("NativeImage is already closed");
            }
            return MemoryUtil.memByteBuffer(pointer, image.getWidth() * image.getHeight() * 4);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    public int glId() {
        return this.glId;
    }

    public int width() {
        return this.width;
    }

    public int height() {
        return this.height;
    }

    public void register(ResourceLocation id) {
        Minecraft.getInstance().getTextureManager().register(id, new NonOwningHandle(this.glId));
    }

    public void upload(NativeImage image) {
        if (this.closed) {
            return;
        }
        this.uploadSubImage(pixelBytes(image), 0, 0, image.getWidth(), image.getHeight());
    }

    public void uploadSubImage(ByteBuffer rgbaBytes, int x, int y, int w, int h) {
        if (this.closed || w <= 0 || h <= 0) {
            return;
        }
        RenderSystem.assertOnRenderThreadOrInit();
        int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int prevRowLength = GL11.glGetInteger(GL11.GL_UNPACK_ROW_LENGTH);
        int prevSkipRows = GL11.glGetInteger(GL11.GL_UNPACK_SKIP_ROWS);
        int prevSkipPixels = GL11.glGetInteger(GL11.GL_UNPACK_SKIP_PIXELS);
        int prevAlignment = GL11.glGetInteger(GL11.GL_UNPACK_ALIGNMENT);
        try {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, this.glId);
            GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
            GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, x, y, w, h,
                    GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, rgbaBytes);
        } finally {
            GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, prevRowLength);
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, prevSkipRows);
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, prevSkipPixels);
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, prevAlignment);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex);
        }
    }

    public void clear() {
        if (this.closed) {
            return;
        }
        RenderSystem.assertOnRenderThreadOrInit();
        ensureFbos();
        int prevDraw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        try {
            if (scissor) {
                GL11.glDisable(GL11.GL_SCISSOR_TEST);
            }
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawFbo);
            GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                    GL11.GL_TEXTURE_2D, this.glId, 0);
            GL11.glClearColor(0.0F, 0.0F, 0.0F, 0.0F);
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
            GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                    GL11.GL_TEXTURE_2D, 0, 0);
        } finally {
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, prevDraw);
            if (scissor) {
                GL11.glEnable(GL11.GL_SCISSOR_TEST);
            }
        }
    }

    public static void copyRect(ManagedGpuTexture source, ManagedGpuTexture destination,
            int destX, int destY, int sourceX, int sourceY, int width, int height) {
        if (source.closed || destination.closed || width <= 0 || height <= 0) {
            return;
        }
        RenderSystem.assertOnRenderThreadOrInit();
        ensureFbos();
        int prevRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int prevDraw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        try {
            if (scissor) {
                GL11.glDisable(GL11.GL_SCISSOR_TEST);
            }
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFbo);
            GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                    GL11.GL_TEXTURE_2D, source.glId, 0);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawFbo);
            GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                    GL11.GL_TEXTURE_2D, destination.glId, 0);
            GL30.glBlitFramebuffer(sourceX, sourceY, sourceX + width, sourceY + height,
                    destX, destY, destX + width, destY + height,
                    GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
            GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                    GL11.GL_TEXTURE_2D, 0, 0);
            GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                    GL11.GL_TEXTURE_2D, 0, 0);
        } finally {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prevRead);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, prevDraw);
            if (scissor) {
                GL11.glEnable(GL11.GL_SCISSOR_TEST);
            }
        }
    }

    private static void ensureFbos() {
        if (readFbo == 0) {
            readFbo = GL30.glGenFramebuffers();
        }
        if (drawFbo == 0) {
            drawFbo = GL30.glGenFramebuffers();
        }
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }
        this.closed = true;
        GL11.glDeleteTextures(this.glId);
    }

    private static final class NonOwningHandle extends AbstractTexture {
        private final int handleId;

        NonOwningHandle(int glId) {
            this.handleId = glId;
            this.id = glId;
        }

        @Override
        public int getId() {
            return this.handleId;
        }

        @Override
        public void load(net.minecraft.server.packs.resources.ResourceManager manager) {
            // 非持有句柄：无需从资源包重新加载。
        }

        @Override
        public void setFilter(boolean blur, boolean mipmap) {
            // 保持 ManagedGpuTexture 创建时指定的采样过滤参数不被外部覆盖。
        }

        @Override
        public void releaseId() {
            // 非持有句柄：纹理生命周期由 ManagedGpuTexture 统一管理。
        }

        @Override
        public void close() {
            // 非持有句柄：不释放底层 GL 纹理。
        }
    }
}
