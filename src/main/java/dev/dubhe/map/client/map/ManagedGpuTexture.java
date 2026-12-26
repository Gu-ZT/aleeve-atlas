package dev.dubhe.map.client.map;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.textures.TextureFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.function.Supplier;

/// GPU 纹理资源及其非持有式 `TextureManager` 注册句柄。
public final class ManagedGpuTexture implements AutoCloseable {
    private final GpuTexture texture;
    private final GpuTextureView textureView;
    private boolean closed;

    public ManagedGpuTexture(GpuTexture texture, GpuTextureView textureView) {
        this.texture = texture;
        this.textureView = textureView;
    }

    public static ManagedGpuTexture from2dImage(Supplier<String> label, NativeImage image,
            FilterMode minFilter, FilterMode magFilter) {
        var device = RenderSystem.getDevice();
        var texture = device.createTexture(label,
                GpuTexture.USAGE_COPY_SRC | GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                TextureFormat.RGBA8, image.getWidth(), image.getHeight(), 1, 1);
        texture.setAddressMode(AddressMode.CLAMP_TO_EDGE);
        texture.setTextureFilter(minFilter, magFilter, false);
        device.createCommandEncoder().writeToTexture(texture, image);
        return new ManagedGpuTexture(texture, device.createTextureView(texture));
    }

    public static ManagedGpuTexture from2dImage(Supplier<String> label, NativeImage image, FilterMode filter) {
        return from2dImage(label, image, filter, filter);
    }

    public static ByteBuffer pixelBytes(NativeImage image) {
        return MemoryUtil.memByteBuffer(image.getPointer(), image.getWidth() * image.getHeight() * 4);
    }

    public GpuTexture texture() {
        return this.texture;
    }

    public GpuTextureView textureView() {
        return this.textureView;
    }

    public void register(ResourceLocation id) {
        Minecraft.getInstance().getTextureManager().register(id, new NonOwningHandle(
                this.texture, this.textureView));
    }

    public void upload(NativeImage image) {
        if (!this.closed) {
            RenderSystem.getDevice().createCommandEncoder().writeToTexture(this.texture, image);
        }
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }
        this.closed = true;
        this.textureView.close();
        this.texture.close();
    }

    private static final class NonOwningHandle extends AbstractTexture {
        NonOwningHandle(GpuTexture texture, GpuTextureView textureView) {
            this.texture = texture;
            this.textureView = textureView;
        }

        @Override
        public void close() {
            this.texture = null;
            this.textureView = null;
        }
    }
}
