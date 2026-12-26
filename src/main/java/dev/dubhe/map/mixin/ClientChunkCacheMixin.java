package dev.dubhe.map.mixin;

import dev.dubhe.map.client.map.ClientMapManager;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/// 客户端自行传播的方块光也会跨越区块边界，邻块可能完全没有方块或光照包。
@Mixin(ClientChunkCache.class)
public abstract class ClientChunkCacheMixin {
    @Shadow @Final private ClientLevel level;

    @Inject(method = "onLightUpdate", at = @At("TAIL"))
    private void aleeve_atlas$onPropagation(LightLayer layer, SectionPos pos, CallbackInfo ci) {
        if (layer == LightLayer.BLOCK) ClientMapManager.markLightingChanged(this.level, pos.x(), pos.z());
    }

    @Inject(method = "drop", at = @At("TAIL"))
    private void aleeve_atlas$dropLight(ChunkPos pos, CallbackInfo ci) {
        ClientMapManager.forgetLighting(this.level, pos);
    }
}
