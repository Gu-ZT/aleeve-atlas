package dev.dubhe.map.client.inventory;

import dev.dubhe.map.client.inventory.InventoryButtonLayout.Position;
import dev.dubhe.map.client.inventory.InventoryButtonLayout.WidgetBounds;
import dev.dubhe.map.config.AtlasClientConfig;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// 背包快捷按钮布局算法与开关配置单元测试。
class InventoryButtonLayoutTest {
    @Test
    void soloPlacementUsesTopLeftOrigin() {
        Position pos = InventoryButtonLayout.resolve(427, 240, List.of());
        assertEquals(new Position(4, 4), pos);
    }

    @Test
    void shiftsRightWhenOriginSlotIsOccupied() {
        List<WidgetBounds> existing = List.of(
                new WidgetBounds(4, 4, 20, 20)
        );
        Position pos = InventoryButtonLayout.resolve(427, 240, existing);
        assertEquals(new Position(28, 4), pos);
    }

    @Test
    void shiftsPastMultipleAndWideSidebarButtons() {
        List<WidgetBounds> existing = List.of(
                new WidgetBounds(2, 2, 40, 20),
                new WidgetBounds(52, 4, 20, 20)
        );
        Position pos = InventoryButtonLayout.resolve(427, 240, existing);
        assertEquals(new Position(76, 4), pos);
    }

    @Test
    void wrapsToNextRowWhenRowIsFull() {
        // screenWidth = 52 -> 最大允许右边界为 48，可容纳 x=4（4..24）和 x=28（28..48）两格。
        List<WidgetBounds> existing = List.of(
                new WidgetBounds(4, 4, 20, 20),
                new WidgetBounds(28, 4, 20, 20)
        );
        Position pos = InventoryButtonLayout.resolve(52, 240, existing);
        assertEquals(new Position(4, 28), pos);
    }

    @Test
    void ignoresFullscreenInvisibleAndZeroSizedWidgets() {
        List<WidgetBounds> existing = List.of(
                // 不可见控件即使占据原点也不应阻挡。
                new WidgetBounds(4, 4, 20, 20, false),
                // 全屏或半屏以上覆层控件应忽略。
                new WidgetBounds(0, 0, 427, 240, true),
                new WidgetBounds(0, 0, 213, 120, true),
                // 零尺寸与负尺寸控件应忽略。
                new WidgetBounds(4, 4, 0, 20, true),
                new WidgetBounds(4, 4, 20, 0, true),
                new WidgetBounds(4, 4, -5, 20, true)
        );
        Position pos = InventoryButtonLayout.resolve(427, 240, existing);
        assertEquals(new Position(4, 4), pos);
    }

    @Test
    void handlesNonPositiveScreenDimensionsAndFullyBlockedScreen() {
        assertEquals(new Position(4, 4), InventoryButtonLayout.resolve(0, 0, List.of(
                new WidgetBounds(4, 4, 20, 20))));
        assertEquals(new Position(4, 4), InventoryButtonLayout.resolve(-10, 240, List.of()));

        // 极窄极矮屏幕上全部可行位置都被占满时，应稳定回退原点且不死循环。
        List<WidgetBounds> blocked = List.of(
                new WidgetBounds(4, 4, 20, 20),
                new WidgetBounds(4, 28, 20, 20)
        );
        Position fallback = InventoryButtonLayout.resolve(48, 50, blocked);
        assertEquals(new Position(4, 4), fallback);
    }

    @Test
    void configFlagDefaultsToEnabledAndCanDisableButton() {
        AtlasClientConfig config = new AtlasClientConfig();
        assertTrue(InventoryAtlasButtonHandler.isEnabled(config));

        config.worldMap.showInventoryButton = false;
        assertFalse(InventoryAtlasButtonHandler.isEnabled(config));
    }
}
