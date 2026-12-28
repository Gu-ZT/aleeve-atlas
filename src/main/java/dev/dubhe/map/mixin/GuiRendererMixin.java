package dev.dubhe.map.mixin;

import dev.dubhe.map.client.radar.RadarModelIcons;
import net.minecraft.client.gui.render.GuiRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/// HUD 和屏幕事件都在提取阶段触发。等原版切换到 GUI 光照后再提交离屏实体渲染。
@Mixin(GuiRenderer.class)
public class GuiRendererMixin {
    @Inject(method = "render", at = @At("HEAD"))
    private void aleeve_atlas$prepareRadarIcon(CallbackInfo ci) {
        RadarModelIcons.prepareFrame();
    }
}
