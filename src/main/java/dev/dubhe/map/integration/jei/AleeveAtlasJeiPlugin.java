package dev.dubhe.map.integration.jei;

import dev.dubhe.map.AleeveAtlas;
import dev.dubhe.map.client.inventory.InventoryAtlasButton;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.gui.handlers.IGuiContainerHandler;
import mezz.jei.api.registration.IGuiHandlerRegistration;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.resources.ResourceLocation;

import java.util.List;

/// JEI 集成插件：向 JEI 声明背包左上角世界地图按钮的占用区域，避免书签栏与按钮重叠。
///
/// 仅由 JEI 通过 `@JeiPlugin` 注解在客户端静态扫描加载；本模组其余代码不得引用此类，
/// 以保证未安装 JEI 或在专用服务端运行时不会触发 JEI API 类加载。
@JeiPlugin
public final class AleeveAtlasJeiPlugin implements IModPlugin {
    private static final ResourceLocation PLUGIN_UID = AleeveAtlas.id("jei_plugin");

    public AleeveAtlasJeiPlugin() {
    }

    @Override
    public ResourceLocation getPluginUid() {
        return PLUGIN_UID;
    }

    @Override
    public void registerGuiHandlers(IGuiHandlerRegistration registration) {
        registration.addGuiContainerHandler(InventoryScreen.class, new InventoryButtonExclusionHandler<>());
        registration.addGuiContainerHandler(CreativeModeInventoryScreen.class, new InventoryButtonExclusionHandler<>());
    }

    private static final class InventoryButtonExclusionHandler<T extends AbstractContainerScreen<?>>
            implements IGuiContainerHandler<T> {
        @Override
        public List<Rect2i> getGuiExtraAreas(T containerScreen) {
            for (GuiEventListener listener : containerScreen.children()) {
                if (listener instanceof InventoryAtlasButton button && button.visible) {
                    return List.of(new Rect2i(
                            button.getX(), button.getY(),
                            button.getWidth(), button.getHeight()));
                }
            }
            return List.of();
        }
    }
}
