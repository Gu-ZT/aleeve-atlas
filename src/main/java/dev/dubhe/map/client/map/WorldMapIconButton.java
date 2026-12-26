package dev.dubhe.map.client.map;

import dev.dubhe.map.AleeveAtlas;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jspecify.annotations.Nullable;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/// 世界地图右下角竖排工具按钮，使用解析 SDF 圆角背景与双通道 SDF 图标着色器绘制。
public final class WorldMapIconButton extends Button {
    public static final int SIZE = 20;
    public static final int GAP = 4;
    public static final int SCREEN_MARGIN = 6;
    /// 为右下角竖排按钮预留的右侧避让宽度（按钮宽 + 边距 + 间隔），供世界地图方向标左移避让。
    public static final int TOOLBAR_RIGHT_INSET = SIZE + SCREEN_MARGIN + 6;

    private static final ResourceLocation WHITE_TEXTURE = AleeveAtlas.id("textures/gui/white.png");
    private static final ResourceLocation ICON_SDF_ATLAS = AleeveAtlas.id("textures/gui/world_map_icons_sdf.png");
    private static final int TILE_SIZE = 128;
    private static final int ICON_COUNT = 8;
    private static final int ATLAS_WIDTH = TILE_SIZE * ICON_COUNT;
    private static final int ICON_PADDING = 2;

    public enum Icon {
        STRUCTURES(0),
        DIMENSION(1),
        CONFIG(2),
        WAYPOINTS(3),
        SHARE_TEAM(4),
        TOGGLE_25D(5),
        CLAIM_MODE(6),
        CLAIM_MODE_EXIT(7);

        final int index;

        Icon(int index) {
            this.index = index;
        }
    }

    private final Supplier<Icon> iconSupplier;
    private final BooleanSupplier highlighted;

    public WorldMapIconButton(int x, int y, Icon icon, Component message,
            @Nullable Tooltip tooltip, OnPress onPress, BooleanSupplier highlighted) {
        this(x, y, () -> icon, message, tooltip, onPress, highlighted);
    }

    public WorldMapIconButton(int x, int y, Supplier<Icon> iconSupplier, Component message,
            @Nullable Tooltip tooltip, OnPress onPress, BooleanSupplier highlighted) {
        super(x, y, SIZE, SIZE, message, onPress, DEFAULT_NARRATION);
        this.iconSupplier = iconSupplier;
        this.highlighted = highlighted;
        if (tooltip != null) {
            this.setTooltip(tooltip);
        }
    }

    @Override
    protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        boolean hovered = this.isHovered() || this.isFocused();
        boolean activeState = this.highlighted.getAsBoolean();
        int bgColor;
        int iconColor;
        if (!this.active) {
            bgColor = 0xA016181E;
            iconColor = 0x809098A4;
        } else if (activeState && hovered) {
            bgColor = 0xE8325482;
            iconColor = 0xFFFFFFFF;
        } else if (activeState) {
            bgColor = 0xDC243F66;
            iconColor = 0xFFE8F4FF;
        } else if (hovered) {
            bgColor = 0xE42D3440;
            iconColor = 0xFFFFFFFF;
        } else {
            bgColor = 0xCC181C24;
            iconColor = 0xFFE4E8F0;
        }

        AtlasGui.blit(graphics, AtlasRenderPipelines.WORLD_MAP_BUTTON_BG, WHITE_TEXTURE,
                this.getX(), this.getY(),
                0.0F, 0.0F,
                this.getWidth(), this.getHeight(),
                2, 2, 2, 2, bgColor);

        int iconSize = Math.max(1, this.getWidth() - ICON_PADDING * 2);
        Icon currentIcon = this.iconSupplier.get();
        AtlasGui.blit(graphics, AtlasRenderPipelines.WORLD_MAP_ICON_SDF, ICON_SDF_ATLAS,
                this.getX() + ICON_PADDING, this.getY() + ICON_PADDING,
                currentIcon.index * (float) TILE_SIZE, 0.0F,
                iconSize, iconSize,
                TILE_SIZE, TILE_SIZE,
                ATLAS_WIDTH, TILE_SIZE, iconColor);
    }
}
