package dev.dubhe.map.client.radar;

import dev.dubhe.map.AleeveAtlas;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/// 从类型的默认实例烘焙图标。缓存不依赖世界中实体的遍历顺序、装备或姿势。
@EventBusSubscriber(modid = AleeveAtlas.MOD_ID, value = Dist.CLIENT)
public final class RadarModelIcons {
    private static final Logger LOGGER = LoggerFactory.getLogger("aleeve_atlas/radar");
    private static final RadarIconCache<EntityType<?>> CACHE = new RadarIconCache<>(RadarIconAtlas.CAPACITY);
    private static @Nullable RadarIconAtlas atlas;
    private static @Nullable Bake pending;

    private RadarModelIcons() {
    }

    static boolean draw(GuiGraphics graphics, EntityType<?> type, double x, double y, int size) {
        RadarIconCache.Slot slot = CACHE.get(type);
        if (slot != null) {
            if (!slot.ready || atlas == null) return false;
            atlas.draw(graphics, slot.index, x, y, size);
            return true;
        }
        slot = CACHE.reserve(type);
        if (slot == null) return false;
        try {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.level == null) return false;
            Entity preview = createPreview(type, minecraft.level);
            if (preview == null) return false;
            var renderer = minecraft.getEntityRenderDispatcher().getRenderer(preview);
            if (renderer == null) return false;
            pending = new Bake(slot, type, preview);
        } catch (RuntimeException exception) {
            LOGGER.warn("Could not extract radar icon for {}", type, exception);
        }
        return false;
    }

    /// 仅构造客户端样本，不加入世界、不 tick，也不调用会随机分配装备的 finalizeSpawn。
    private static @Nullable Entity createPreview(EntityType<?> type, ClientLevel level) {
        Entity preview = type.create(level);
        if (preview == null || preview.isAddedToLevel()) return null;
        // 部分渲染器会按 ID 或 UUID 选择外观；未加入世界的实体也需要非零 ID。
        UUID id = UUID.nameUUIDFromBytes(("aleeve_atlas/radar/" + EntityType.getKey(type))
                .getBytes(StandardCharsets.UTF_8));
        preview.setId(id.hashCode() | Integer.MIN_VALUE);
        preview.setUUID(id);
        preview.getRandom().setSeed(id.getLeastSignificantBits());
        preview.setYRot(0.0F);
        preview.setXRot(0.0F);
        preview.setOldPosAndRot();
        preview.setInvisible(false);
        preview.setSharedFlagOnFire(false);
        preview.setCustomNameVisible(false);
        preview.setCustomName(null);
        if (preview instanceof LivingEntity living) {
            living.yBodyRot = 180.0F;
            living.yBodyRotO = 180.0F;
            living.yHeadRot = 180.0F;
            living.yHeadRotO = 180.0F;
            living.setYRot(180.0F);
            living.yRotO = 180.0F;
            living.setXRot(0.0F);
            living.xRotO = 0.0F;
            living.hurtTime = 0;
            living.deathTime = 0;
        }
        return preview;
    }

    @SubscribeEvent
    public static void onRenderFrame(RenderFrameEvent.Pre event) {
        CACHE.nextFrame();
    }

    @SubscribeEvent
    public static void onRenderGuiPre(RenderGuiEvent.Pre event) {
        prepareFrame();
    }

    @SubscribeEvent
    public static void onRenderScreenPre(ScreenEvent.Render.Pre event) {
        prepareFrame();
    }

    /// 在 GUI 光照生效、世界渲染结束后烘焙。下一帧起只需提交图集四边形。
    public static void prepareFrame() {
        Bake bake = pending;
        if (bake == null) return;
        pending = null;
        try {
            if (atlas == null) atlas = new RadarIconAtlas();
            bake.slot.ready = atlas.bake(bake.preview, bake.slot.index);
        } catch (RuntimeException exception) {
            LOGGER.warn("Could not bake radar icon for {}", bake.type, exception);
        }
    }

    @SubscribeEvent
    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        clear();
    }

    @EventBusSubscriber(modid = AleeveAtlas.MOD_ID, value = Dist.CLIENT)
    public static final class Reload {
        private Reload() {
        }

        @SubscribeEvent
        public static void onRegisterClientReloadListeners(RegisterClientReloadListenersEvent event) {
            event.registerReloadListener((ResourceManagerReloadListener) manager -> clear());
        }
    }

    private static void clear() {
        pending = null;
        CACHE.clear();
        if (atlas != null) {
            atlas.close();
            atlas = null;
        }
    }

    private record Bake(RadarIconCache.Slot slot, EntityType<?> type, Entity preview) {
    }
}
