package dev.dubhe.map.client.inventory;

import dev.dubhe.map.AleeveAtlas;
import dev.dubhe.map.config.AtlasClientConfig;
import dev.dubhe.map.config.AtlasClientConfigs;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ScreenEvent;

import java.util.ArrayList;
import java.util.List;

/// 向玩家背包与创造模式物品栏左上角注入世界地图快捷按钮，并拦截该按钮上的点击事件。
///
/// `ScreenEvent.Init.Post` 使用 `EventPriority.LOW`，排在 FTB Library（默认 `NORMAL`）之后、
/// `bonded_peaks`（`LOWEST`）之前，通过实时碰撞检测实现无硬依赖的并排避让。
@EventBusSubscriber(modid = AleeveAtlas.MOD_ID, value = Dist.CLIENT)
public final class InventoryAtlasButtonHandler {
    private InventoryAtlasButtonHandler() {
    }

    static boolean isEnabled(AtlasClientConfig config) {
        return config.worldMap.showInventoryButton;
    }

    private static boolean isTargetScreen(Screen screen) {
        return screen instanceof InventoryScreen || screen instanceof CreativeModeInventoryScreen;
    }

    @SubscribeEvent(priority = EventPriority.LOW)
    public static void onScreenInit(ScreenEvent.Init.Post event) {
        if (!isEnabled(AtlasClientConfigs.CONFIG)) {
            return;
        }
        Screen screen = event.getScreen();
        if (!isTargetScreen(screen)) {
            return;
        }

        List<InventoryButtonLayout.WidgetBounds> existing = new ArrayList<>();
        for (GuiEventListener listener : event.getListenersList()) {
            if (listener instanceof InventoryAtlasButton) {
                return;
            }
            if (listener instanceof AbstractWidget widget) {
                existing.add(new InventoryButtonLayout.WidgetBounds(
                        widget.getX(), widget.getY(),
                        widget.getWidth(), widget.getHeight(),
                        widget.visible));
            }
        }

        InventoryButtonLayout.Position position =
                InventoryButtonLayout.resolve(screen.width, screen.height, existing);
        event.addListener(new InventoryAtlasButton(
                position.x(), position.y(), (AbstractContainerScreen<?>) screen));
    }

    /// 抢在 `AbstractContainerScreen.mouseClicked` 之前消费按钮点击。
    ///
    /// 容器界面的 `mouseClicked` 在子控件处理完点击后仍会继续判定 `hasClickedOutside`，
    /// 若不提前取消事件，手持物品点击槽区外按钮会被当作丢弃物品（`slotId = -999`）。
    @SubscribeEvent
    public static void onMouseButtonPressed(ScreenEvent.MouseButtonPressed.Pre event) {
        Screen screen = event.getScreen();
        if (!isTargetScreen(screen)) {
            return;
        }
        for (GuiEventListener listener : screen.children()) {
            if (listener instanceof InventoryAtlasButton button) {
                if (button.mouseClicked(event.getMouseX(), event.getMouseY(), event.getButton())) {
                    event.setCanceled(true);
                }
                return;
            }
        }
    }
}
