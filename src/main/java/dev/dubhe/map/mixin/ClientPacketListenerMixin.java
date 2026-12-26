package dev.dubhe.map.mixin;

import dev.dubhe.map.client.map.ClientMapManager;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
public abstract class ClientPacketListenerMixin {
    @Shadow private ClientLevel level;

    // 在排队的光照真正应用后触发，包含跨区块传播与熄灯产生的空区段，跳过单独的天空光更新。
    @Inject(method = "applyLightData", at = @At("TAIL"))
    private void aleeve_atlas$onLight(int x, int z, ClientboundLightUpdatePacketData data,
            boolean incremental, CallbackInfo ci) {
        if (!incremental || !data.getBlockYMask().isEmpty() || !data.getEmptyBlockYMask().isEmpty()) {
            ClientMapManager.markLightingChanged(this.level, x, z);
        }
    }
}
