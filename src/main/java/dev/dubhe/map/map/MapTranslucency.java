package dev.dubhe.map.map;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HoneyBlock;
import net.minecraft.world.level.block.IceBlock;
import net.minecraft.world.level.block.SlimeBlock;
import net.minecraft.world.level.block.StainedGlassBlock;
import net.minecraft.world.level.block.StainedGlassPaneBlock;
import net.minecraft.world.level.block.TintedGlassBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.common.Tags;
import org.jspecify.annotations.Nullable;

/// 地图上的透光材质。每格的吸收系数与方块颜色分开，叠层时按穿过的实际厚度累积。
public enum MapTranslucency {
    CLEAR(0.14),
    CLEAR_PANE(0.08),
    STAINED(0.52),
    STAINED_PANE(0.30),
    TINTED(0.76),
    ICE(0.37),
    GEL(0.48);

    /// 厚层在 4 至 8 格间逐渐散射至不透明，限制密集玻璃的追踪距离。
    public static final int MAX_DISTANCE = 8;
    private static final int SAMPLES = 128;
    private final float[] opacity = new float[MAX_DISTANCE * SAMPLES + 1];

    MapTranslucency(double density) {
        for (int i = 0; i < this.opacity.length; i++) {
            double distance = (double) i / SAMPLES;
            double fade = Math.max(0.0, 2.0 * distance / MAX_DISTANCE - 1.0);
            double scatter = fade * fade * (3.0 - 2.0 * fade);
            this.opacity[i] = (float) (1.0 - Math.exp(-density * distance) * (1.0 - scatter));
        }
    }

    public float opacity(double distance) {
        return this.opacity[Math.clamp(Math.round(distance * SAMPLES), 0, this.opacity.length - 1)];
    }

    /// 仅识别有透光材质的方块。楼梯、树叶等也可能不遮挡整面，仍需按原来的形状绘制。
    public static @Nullable MapTranslucency of(BlockState state) {
        if (state.canOcclude()) return null;
        Block block = state.getBlock();
        if (block == Blocks.GLASS) return CLEAR;
        if (block == Blocks.GLASS_PANE) return CLEAR_PANE;
        if (block instanceof StainedGlassBlock) return STAINED;
        if (block instanceof StainedGlassPaneBlock) return STAINED_PANE;
        if (block instanceof TintedGlassBlock) return TINTED;
        if (block instanceof IceBlock) return ICE;
        if (block instanceof SlimeBlock || block instanceof HoneyBlock) return GEL;
        if (state.is(Tags.BlockItems.GLASS_BLOCKS_TINTED.block())) return TINTED;
        if (state.is(Tags.BlockItems.GLASS_BLOCKS_COLORLESS.block())) return CLEAR;
        if (state.is(Tags.BlockItems.GLASS_PANES_COLORLESS.block())) return CLEAR_PANE;
        if (state.is(Tags.BlockItems.GLASS_BLOCKS.block())) return STAINED;
        if (state.is(Tags.BlockItems.GLASS_PANES.block())) return STAINED_PANE;
        return null;
    }
}
