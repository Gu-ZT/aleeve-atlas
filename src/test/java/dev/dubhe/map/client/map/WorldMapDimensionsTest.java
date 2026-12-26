package dev.dubhe.map.client.map;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;

class WorldMapDimensionsTest {
    private static final ResourceKey<Level> ALPHA = ResourceKey.create(
            Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath("example", "alpha"));
    private static final ResourceKey<Level> ZETA = ResourceKey.create(
            Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath("example", "zeta"));

    @Test
    void collectDeduplicatesAndOrdersVanillaThenCustomDimensions() {
        List<ResourceKey<Level>> result = WorldMapDimensions.collect(
                Level.END,
                List.of(ZETA, Level.OVERWORLD, Level.END),
                List.of(Level.NETHER, ALPHA, Level.OVERWORLD),
                List.of(ZETA, Level.NETHER),
                List.of(ALPHA, Level.OVERWORLD));

        Assertions.assertEquals(List.of(Level.OVERWORLD, Level.NETHER, Level.END, ALPHA, ZETA), result);
    }

    @Test
    void scaledCenterConvertsBetweenOverworldAndNetherOnly() {
        Assertions.assertArrayEquals(new double[] { 100.0, -25.0 },
                WorldMapDimensions.scaledCenter(Level.OVERWORLD, Level.NETHER, 800.0, -200.0));
        Assertions.assertArrayEquals(new double[] { 800.0, -200.0 },
                WorldMapDimensions.scaledCenter(Level.NETHER, Level.OVERWORLD, 100.0, -25.0));
        Assertions.assertArrayEquals(new double[] { 42.5, 19.25 },
                WorldMapDimensions.scaledCenter(Level.END, Level.END, 42.5, 19.25));
        Assertions.assertNull(WorldMapDimensions.scaledCenter(Level.OVERWORLD, Level.END, 100.0, 100.0));
        Assertions.assertNull(WorldMapDimensions.scaledCenter(Level.END, Level.OVERWORLD, 100.0, 100.0));
        Assertions.assertNull(WorldMapDimensions.scaledCenter(Level.OVERWORLD, ALPHA, 100.0, 100.0));
    }
}
