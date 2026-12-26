package dev.dubhe.map.client.inventory;

import dev.dubhe.map.AleeveAtlas;
import dev.dubhe.map.client.map.AtlasGui;
import dev.dubhe.map.client.map.AtlasRenderPipelines;
import dev.dubhe.map.client.map.AtlasWorldMap;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

/// 玩家背包界面左上角的袖里舆图快捷按钮。
///
/// 复用世界地图工具按钮的圆角 SDF 底板配色与描边风格，并搭配单图双通道 SDF 舆图图标。
public final class InventoryAtlasButton extends Button {
    private static final ResourceLocation WHITE_TEXTURE = AleeveAtlas.id("textures/gui/white.png");
    private static final ResourceLocation ICON_SDF_TEXTURE = AleeveAtlas.id("textures/gui/inventory_map_icon_sdf.png");
    private static final int ICON_TEXTURE_SIZE = 128;

    private static final int BG_NORMAL = 0xCC181C24;
    private static final int ICON_NORMAL = 0xFFE4E8F0;
    private static final int BG_HOVERED = 0xE42D3440;
    private static final int ICON_HOVERED = 0xFFFFFFFF;
    private static final int BG_DISABLED = 0xA016181E;
    private static final int ICON_DISABLED = 0x809098A4;

    private static final Component LABEL =
            Component.translatable("aleeve_atlas.screen.inventory.open_world_map");

    public InventoryAtlasButton(int x, int y, AbstractContainerScreen<?> containerScreen) {
        super(x, y, InventoryButtonLayout.SIZE, InventoryButtonLayout.SIZE,
                LABEL,
                button -> openWorldMap(containerScreen),
                DEFAULT_NARRATION);
        this.setTooltip(Tooltip.create(LABEL));
    }

    private static void openWorldMap(AbstractContainerScreen<?> containerScreen) {
        // 先经由容器界面正常关闭（向服务端发送关闭包以归还 2x2 合成格物品），再打开世界地图。
        containerScreen.onClose();
        AtlasWorldMap.open();
    }

    @Override
    protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        boolean hovered = this.isHovered() || this.isFocused();
        int bgColor;
        int iconColor;
        if (!this.active) {
            bgColor = BG_DISABLED;
            iconColor = ICON_DISABLED;
        } else if (hovered) {
            bgColor = BG_HOVERED;
            iconColor = ICON_HOVERED;
        } else {
            bgColor = BG_NORMAL;
            iconColor = ICON_NORMAL;
        }

        AtlasGui.blit(graphics, AtlasRenderPipelines.INVENTORY_BUTTON_BG, WHITE_TEXTURE,
                this.getX(), this.getY(),
                0.0F, 0.0F,
                this.getWidth(), this.getHeight(),
                2, 2, 2, 2, bgColor);

        int iconSize = Math.max(1, this.getWidth() - InventoryButtonLayout.ICON_PADDING * 2);
        AtlasGui.blit(graphics, AtlasRenderPipelines.INVENTORY_ICON_SDF, ICON_SDF_TEXTURE,
                this.getX() + InventoryButtonLayout.ICON_PADDING,
                this.getY() + InventoryButtonLayout.ICON_PADDING,
                0.0F, 0.0F,
                iconSize, iconSize,
                ICON_TEXTURE_SIZE, ICON_TEXTURE_SIZE,
                ICON_TEXTURE_SIZE, ICON_TEXTURE_SIZE, iconColor);
    }
}
