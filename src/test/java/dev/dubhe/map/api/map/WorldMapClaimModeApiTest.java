package dev.dubhe.map.api.map;

import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/// 世界地图区块声明模式注册中心测试。
class WorldMapClaimModeApiTest {
    @AfterEach
    void tearDown() {
        WorldMapClaimModeApi.clear();
    }

    @Test
    void activeProviderReturnsFirstAvailableInRegistrationOrder() {
        AtomicBoolean firstAvailable = new AtomicBoolean(false);
        WorldMapChunkClaimProvider first = new StubProvider("first", firstAvailable);
        WorldMapChunkClaimProvider second = new StubProvider("second", new AtomicBoolean(true));
        WorldMapChunkClaimProvider third = new StubProvider("third", new AtomicBoolean(true));

        WorldMapClaimModeApi.register(first);
        WorldMapClaimModeApi.register(second);
        WorldMapClaimModeApi.register(third);

        Assertions.assertSame(second, WorldMapClaimModeApi.activeProvider());
        Assertions.assertEquals(List.of("first", "second", "third"),
                WorldMapClaimModeApi.providers().stream().map(WorldMapChunkClaimProvider::id).toList());

        firstAvailable.set(true);
        Assertions.assertSame(first, WorldMapClaimModeApi.activeProvider());
    }

    @Test
    void reRegisterReplacesInPlaceAndUnregisterRemoves() {
        WorldMapChunkClaimProvider first = new StubProvider("a", new AtomicBoolean(true));
        WorldMapChunkClaimProvider second = new StubProvider("b", new AtomicBoolean(true));
        WorldMapChunkClaimProvider replacement = new StubProvider("a", new AtomicBoolean(false));

        WorldMapClaimModeApi.register(first);
        WorldMapClaimModeApi.register(second);
        WorldMapClaimModeApi.register(replacement);

        Assertions.assertEquals(List.of("a", "b"),
                WorldMapClaimModeApi.providers().stream().map(WorldMapChunkClaimProvider::id).toList());
        Assertions.assertSame(replacement, WorldMapClaimModeApi.providers().get(0));
        Assertions.assertSame(second, WorldMapClaimModeApi.activeProvider());

        WorldMapClaimModeApi.unregister("b");
        Assertions.assertNull(WorldMapClaimModeApi.activeProvider());
        Assertions.assertEquals(1, WorldMapClaimModeApi.providers().size());

        WorldMapClaimModeApi.clear();
        Assertions.assertTrue(WorldMapClaimModeApi.providers().isEmpty());
    }

    @Test
    void providersSnapshotIsImmutableAndDefaultsWork() {
        StubProvider provider = new StubProvider("stub", new AtomicBoolean(true));
        WorldMapClaimModeApi.register(provider);

        Assertions.assertThrows(UnsupportedOperationException.class,
                () -> WorldMapClaimModeApi.providers().clear());
        Assertions.assertNull(provider.lastFeedback());
        Assertions.assertEquals(Component.translatable("aleeve_atlas.screen.world_map.claim_help"),
                provider.helpText());
    }

    private record StubProvider(String id, AtomicBoolean availableFlag)
            implements WorldMapChunkClaimProvider {
        @Override
        public boolean available() {
            return this.availableFlag.get();
        }

        @Override
        public Component buttonLabel() {
            return Component.literal(this.id);
        }

        @Override
        public List<Component> statusLines(ResourceKey<Level> dimension) {
            return List.of(Component.literal(this.id));
        }

        @Override
        public int previewColorArgb(ResourceKey<Level> dimension, ChunkPos chunk, ClaimGesture gesture) {
            return 0x6033AAFF;
        }

        @Override
        public void submit(ResourceKey<Level> dimension, Set<ChunkPos> chunks, ClaimGesture gesture) {
        }
    }
}
