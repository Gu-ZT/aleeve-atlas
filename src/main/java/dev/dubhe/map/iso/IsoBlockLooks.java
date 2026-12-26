package dev.dubhe.map.iso;

import dev.dubhe.map.map.MapTranslucency;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Arrays;
import java.util.List;

/// 2.5D 方块外观表（参考 Diorama 的 Looks / TableLooks，MIT License）。
///
/// 原版方块统一使用内置原版纹理均色表 {@link IsoVanillaTable}，模组方块回退到方块默认地图色，
/// 完全不依赖玩家资源包；每个状态按需惰性计算，烘焙线程可无锁读取。
public final class IsoBlockLooks {
    public static final byte AIR = 0;
    public static final byte SOLID = 1;
    public static final byte WATER = 2;
    public static final byte LAVA = 3;
    public static final byte GLASS = 4;
    public static final byte PLANT = 5;
    public static final byte TRANSLUCENT = 6;
    public static final byte CROP = 7;
    public static final byte FLUID = 8;

    public static final byte TINT_NONE = 0;
    public static final byte TINT_GRASS = 1;
    public static final byte TINT_FOLIAGE = 2;
    public static final byte TINT_DRY_FOLIAGE = 3;
    public static final byte TINT_WATER = 4;

    private static final byte NOT_YET = -1;
    private static final VarHandle KINDS = MethodHandles.arrayElementVarHandle(byte[].class);

    private static volatile @Nullable IsoBlockLooks instance;

    private final @Nullable IsoVanillaTable table;
    private final int[] lookOf;
    private final byte[] kind;
    private final MapTranslucency[] materials;
    private final byte[] tint;
    private final byte[] emission;
    private final byte[] lightTint;
    private final int[] top;
    private final int[] topTinted;
    private final float[] topTintWeight;
    private final int[] side;
    private final int[] sideTinted;
    private final float[] sideTintWeight;
    private final int[] constantTint;
    private final float[] topHeight;
    private final boolean[] fullCube;
    private final boolean[] foliage;
    public final int airId;

    private IsoBlockLooks(@Nullable IsoVanillaTable table) {
        this.table = table;
        int size = Math.max(1, Block.BLOCK_STATE_REGISTRY.size());
        this.lookOf = table != null ? table.lookByStateId() : emptyLookMap(size);
        this.kind = new byte[size];
        this.materials = new MapTranslucency[size];
        Arrays.fill(this.kind, NOT_YET);
        this.tint = new byte[size];
        this.emission = new byte[size];
        this.lightTint = new byte[size];
        this.top = new int[size];
        this.topTinted = new int[size];
        this.topTintWeight = new float[size];
        this.side = new int[size];
        this.sideTinted = new int[size];
        this.sideTintWeight = new float[size];
        this.constantTint = new int[size];
        Arrays.fill(this.constantTint, -1);
        this.topHeight = new float[size];
        this.fullCube = new boolean[size];
        this.foliage = new boolean[size];
        this.airId = Block.BLOCK_STATE_REGISTRY.getId(Blocks.AIR.defaultBlockState());
        this.ensure(this.airId);
    }

    private static int[] emptyLookMap(int size) {
        int[] out = new int[size];
        Arrays.fill(out, -1);
        return out;
    }

    public static IsoBlockLooks get() {
        IsoBlockLooks current = instance;
        if (current == null) {
            synchronized (IsoBlockLooks.class) {
                current = instance;
                if (current == null) {
                    current = new IsoBlockLooks(IsoVanillaTable.shipped());
                    instance = current;
                }
            }
        }
        return current;
    }

    public @Nullable IsoVanillaTable table() {
        return this.table;
    }

    public byte kind(int id) {
        if (id < 0 || id >= this.kind.length) {
            return AIR;
        }
        byte k = (byte) KINDS.getAcquire(this.kind, id);
        if (k == NOT_YET) {
            this.ensure(id);
            k = (byte) KINDS.getAcquire(this.kind, id);
        }
        return k;
    }

    public byte tint(int id) {
        return this.tint[id];
    }

    public float opacity(int id, double distance) {
        return this.materials[id].opacity(distance);
    }

    public byte emission(int id) {
        return this.emission[id];
    }

    public int lightTint(int id) {
        return this.lightTint[id];
    }

    // 与 iso_light.glsl 共用 3 位色相。普通暖色光、近白光不偏色。
    static int tintOf(int rgb) {
        int r = (rgb >> 16) & 255;
        int g = (rgb >> 8) & 255;
        int b = rgb & 255;
        int max = Math.max(r, Math.max(g, b));
        if (max - Math.min(r, Math.min(g, b)) < 34) return 0;
        if (r == max) return b > g + 20 ? 6 : g * 2 < r ? 1 : g * 4 > r * 3 && b * 2 < g ? 2 : 0;
        if (g == max) return b > r && b * 4 > g * 3 ? 4 : r * 4 > g * 3 ? 2 : 3;
        return r > g && r * 2 > b ? 6 : g * 4 > b * 3 ? 4 : 5;
    }

    public int top(int id) {
        return this.top[id];
    }

    public int topTinted(int id) {
        return this.topTinted[id];
    }

    public float topTintWeight(int id) {
        return this.topTintWeight[id];
    }

    public int side(int id) {
        return this.side[id];
    }

    public int sideTinted(int id) {
        return this.sideTinted[id];
    }

    public float sideTintWeight(int id) {
        return this.sideTintWeight[id];
    }

    public int constantTint(int id) {
        return this.constantTint[id];
    }

    public float topHeight(int id) {
        return this.topHeight[id];
    }

    static boolean isFluid(byte kind) {
        return kind == WATER || kind == LAVA || kind == FLUID;
    }

    public boolean fullCube(int id) {
        return this.fullCube[id];
    }

    /// 仅影响电影级的光线透射。白桦等固定色树叶也适用，主视线和拾取仍命中树冠。
    public boolean foliage(int id) {
        return this.foliage[id];
    }

    public void ensure(int id) {
        if (id < 0 || id >= this.kind.length) {
            return;
        }
        if ((byte) KINDS.getAcquire(this.kind, id) != NOT_YET) {
            return;
        }
        synchronized (this) {
            if (this.kind[id] != NOT_YET) {
                return;
            }
            BlockState state = Block.BLOCK_STATE_REGISTRY.byId(id);
            byte resolved = state == null ? AIR : this.compute(id, state);
            KINDS.setRelease(this.kind, id, resolved);
        }
    }

    private byte compute(int id, BlockState state) {
        if (state.isAir() || dev.dubhe.map.map.ChunkMapSampler.isIgnoredReplaceablePlant(state)) {
            return AIR;
        }
        this.emission[id] = (byte) Math.clamp(state.getLightEmission(), 0, 15);
        // 相邻农作物组成低矮的连续冠层，沿用地形的顶面、侧面和投影，不按生长阶段拆色。
        if (state.getBlock() instanceof CropBlock && state.getFluidState().isEmpty()) {
            boolean wheat = state.is(Blocks.WHEAT);
            this.topHeight[id] = 0.375F;
            this.top[id] = wheat ? 0x96964B : 0x659039;
            this.side[id] = wheat ? 0x797338 : 0x51772D;
            return CROP;
        }
        FluidState fluid = state.getFluidState();
        this.materials[id] = fluid.isEmpty() ? MapTranslucency.of(state) : null;
        if (this.materials[id] == MapTranslucency.STAINED || this.materials[id] == MapTranslucency.STAINED_PANE) {
            this.lightTint[id] = (byte) tintOf(state.getBlock().defaultMapColor().col);
        } else if (this.emission[id] > 0) {
            Block block = state.getBlock();
            if (block == Blocks.SOUL_TORCH || block == Blocks.SOUL_WALL_TORCH || block == Blocks.SOUL_CAMPFIRE
                    || block == Blocks.SOUL_LANTERN || block == Blocks.SOUL_FIRE) {
                this.lightTint[id] = 4;
            } else if (block == Blocks.REDSTONE_TORCH || block == Blocks.REDSTONE_WALL_TORCH) {
                this.lightTint[id] = 1;
            } else if (block == Blocks.SEA_LANTERN || block == Blocks.END_ROD) {
                this.lightTint[id] = 7;
            } else if (block == Blocks.NETHER_PORTAL) {
                this.lightTint[id] = 6;
            } else if (id >= this.lookOf.length || this.lookOf[id] < 0) {
                this.lightTint[id] = (byte) tintOf(block.defaultMapColor().col);
            }
        }
        byte baseKind;
        boolean invisible = state.getRenderShape() == RenderShape.INVISIBLE;
        boolean showFluid = invisible || !state.canOcclude();
        if (showFluid && (fluid.getType() == Fluids.WATER || fluid.is(FluidTags.WATER))) {
            baseKind = WATER;
        } else if (showFluid && (fluid.getType() == Fluids.LAVA || fluid.is(FluidTags.LAVA))) {
            baseKind = LAVA;
        } else if (!fluid.isEmpty() && (invisible || state.getBlock() instanceof LiquidBlock)) {
            // 其他流体保留自身地图色和发光等级，不套用水体的吸收与反射。
            baseKind = FLUID;
        } else if (invisible) {
            return AIR;
        } else if (state.getBlock() instanceof LeavesBlock || state.is(BlockTags.LEAVES)) {
            this.foliage[id] = true;
            baseKind = SOLID;
        } else if (this.materials[id] != null) {
            // 色表的 GLASS 还包含铁栏杆、蜡烛等镂空模型，而染色玻璃会被标成 SOLID。
            baseKind = TRANSLUCENT;
        } else if (state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty()
                && !(state.getBlock() instanceof SnowLayerBlock)) {
            baseKind = PLANT;
        } else if (!state.canOcclude() && !state.isSolidRender(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)) {
            VoxelShape shape = state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
            baseKind = shape.isEmpty() ? PLANT : SOLID;
        } else {
            baseKind = SOLID;
        }

        float height = 1.0F;
        boolean cube = baseKind == SOLID && state.isSolidRender(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
        if (isFluid(baseKind)) {
            // 只缓存裸露液面的高度，连续液柱内部由瓦片烘焙器按上方方块判定。
            height = Math.clamp(fluid.getOwnHeight(), 0.0625F, 8.0F / 9.0F);
        } else if (baseKind == SOLID) {
            VoxelShape shape = state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
            if (!shape.isEmpty()) {
                List<AABB> boxes = shape.toAabbs();
                double maxY = 0.0;
                for (AABB box : boxes) {
                    maxY = Math.max(maxY, box.maxY);
                }
                height = (float) Math.clamp(maxY, 0.0625, 1.0);
                if (height < 0.99F) {
                    cube = false;
                }
            }
        }
        this.topHeight[id] = height;
        this.fullCube[id] = cube;

        int index = id < this.lookOf.length ? this.lookOf[id] : -1;
        if (index >= 0 && this.table != null) {
            IsoVanillaTable.Look look = this.table.look(index);
            this.top[id] = look.top();
            this.topTinted[id] = look.topTinted();
            this.topTintWeight[id] = look.topTintWeight();
            this.side[id] = look.side();
            this.sideTinted[id] = look.sideTinted();
            this.sideTintWeight[id] = look.sideTintWeight();
            this.tint[id] = look.tint();
            this.constantTint[id] = look.constantTint();
            if ((look.kind() == AIR && this.emission[id] == 0) || (baseKind == SOLID && look.kind() == GLASS)) {
                this.fullCube[id] = false;
                return look.kind();
            }
            return baseKind;
        }

        // 模组方块回退：使用默认地图色（不受玩家资源包影响）。
        MapColor mapColor = state.getBlock().defaultMapColor();
        int rgb = mapColor == MapColor.NONE ? 0x808080 : mapColor.col;
        this.top[id] = rgb;
        this.side[id] = rgb;
        if (baseKind == WATER) {
            this.tint[id] = TINT_WATER;
            this.topTinted[id] = 0xFFFFFF;
            this.topTintWeight[id] = 1.0F;
            this.sideTinted[id] = 0xFFFFFF;
            this.sideTintWeight[id] = 1.0F;
        } else if (state.is(BlockTags.LEAVES)) {
            this.tint[id] = TINT_FOLIAGE;
            this.topTinted[id] = 0xFFFFFF;
            this.topTintWeight[id] = 0.85F;
            this.sideTinted[id] = 0xFFFFFF;
            this.sideTintWeight[id] = 0.85F;
        }
        return baseKind;
    }
}
