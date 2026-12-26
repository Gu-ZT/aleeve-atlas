package dev.dubhe.map.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArgs;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;

/// 修正 Minecraft 26.3 OpenGL 后端 `copyTextureToTexture` 将宽高误传为 blit 终点坐标的缺陷。
@Mixin(targets = "com.mojang.renderpearl.backend.opengl.GlCommandEncoder")
public abstract class GlCommandEncoderMixin {
    @ModifyArgs(
            method = "copyTextureToTexture",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/renderpearl/backend/opengl/DirectStateAccess;blitFrameBuffers(IIIIIIIIIIII)V"
            )
    )
    private void aleeveAtlas$fixBlitEndCoords(Args args) {
        int srcX = args.get(2);
        int srcY = args.get(3);
        int w = args.get(4);
        int h = args.get(5);
        int dstX = args.get(6);
        int dstY = args.get(7);
        args.set(4, srcX + w);
        args.set(5, srcY + h);
        args.set(8, dstX + w);
        args.set(9, dstY + h);
    }
}
