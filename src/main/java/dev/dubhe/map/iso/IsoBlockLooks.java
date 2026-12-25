package dev.dubhe.map.iso;

import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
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
    private final byte[] tint;
    private final byte[] emission;
    private final int[] top;
    private final int[] topTinted;
    private final float[] topTintWeight;
    private final int[] side;
    private final int[] sideTinted;
    private final float[] sideTintWeight;
    private final int[] constantTint;
    private final float[] topHeight;
    private final boolean[] fullCube;
    public final int airId;

    private IsoBlockLooks(@Nullable IsoVanillaTable table) {
        this.table = table;
        int size = Math.max(1, Block.BLOCK_STATE_REGISTRY.size());
        this.lookOf = table != null ? table.lookByStateId() : emptyLookMap(size);
        this.kind = new byte[size];
        Arrays.fill(this.kind, NOT_YET);
        this.tint = new byte[size];
        this.emission = new byte[size];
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

    public byte emission(int id) {
        return this.emission[id];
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

    public boolean fullCube(int id) {
        return this.fullCube[id];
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
        FluidState fluid = state.getFluidState();
        byte baseKind;
        if (state.getRenderShape() == RenderShape.INVISIBLE) {
            if (fluid.is(FluidTags.WATER)) {
                baseKind = WATER;
            } else if (fluid.is(FluidTags.LAVA)) {
                baseKind = LAVA;
            } else {
                return AIR;
            }
        } else if (fluid.is(FluidTags.WATER) && !state.canOcclude()) {
            baseKind = WATER;
        } else if (fluid.is(FluidTags.LAVA) && !state.canOcclude()) {
            baseKind = LAVA;
        } else if (state.getBlock() instanceof LeavesBlock || state.is(BlockTags.LEAVES)) {
            baseKind = SOLID;
        } else if (state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty()
                && !(state.getBlock() instanceof SnowLayerBlock)) {
            baseKind = PLANT;
        } else if (!state.canOcclude() && !state.isSolidRender()) {
            VoxelShape shape = state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
            baseKind = shape.isEmpty() ? PLANT : SOLID;
        } else {
            baseKind = SOLID;
        }

        float height = 1.0F;
        boolean cube = baseKind == SOLID && state.isSolidRender();
        if (baseKind == SOLID) {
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
            if (look.kind() == AIR || (baseKind == SOLID && look.kind() == GLASS)) {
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
