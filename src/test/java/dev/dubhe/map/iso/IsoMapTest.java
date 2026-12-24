package dev.dubhe.map.iso;

import dev.dubhe.map.client.map.MinimapLayout;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IsoMapTest {
    @Test
    void projectionRoundTripAndTilePacking() {
        double y = 72.5;
        double z = -143.25;
        double v = IsoProjection.v(y, z);
        assertEquals(z, IsoProjection.zAt(v, y), 1.0E-9);
        // 高度越高，屏幕 v 值越小（越靠上）。
        assertTrue(IsoProjection.v(y + 10.0, z) < v);

        long key = IsoProjection.packTile(-17, 42);
        assertEquals(-17, IsoProjection.unpackTileU(key));
        assertEquals(42, IsoProjection.unpackTileV(key));
    }

    @Test
    void vanillaTableResourceLoads() {
        IsoVanillaTable table = IsoVanillaTable.shipped();
        assertNotNull(table, "Bundled vanilla_looks.dat must load");
        assertTrue(table.lookCount() > 100, "Expected vanilla look entries");
        assertTrue(table.blockCount() > 500, "Expected vanilla block entries");
        int grass = table.sampleColorMap(IsoVanillaTable.GRASS, 0.8F, 0.4F);
        assertTrue(grass > 0);
    }

    @Test
    void minimapLayout25DShiftsHigherElevationUpward() {
        MinimapLayout flat = new MinimapLayout(0, 0, 128, 0.0, 64.0, 0.0, 1.5, 3.5, false);
        MinimapLayout iso = new MinimapLayout(0, 0, 128, 0.0, 64.0, 0.0, 1.5, 3.5, true);
        assertEquals(flat.worldToScreenY(64.0, 10.0), flat.worldToScreenY(90.0, 10.0), 1.0E-9);
        assertTrue(iso.worldToScreenY(90.0, 10.0) < iso.worldToScreenY(64.0, 10.0));
    }

    @Test
    void isoSyncDeltaSplitsLargePayloadsWithinUploadBudget() {
        byte[] payload = new byte[IsoSyncPayloads.MAX_PART_BYTES * 2 + 512];
        new Random(42L).nextBytes(payload);
        UUID target = UUID.randomUUID();
        List<IsoSyncPayloads.IsoDeltaPayload> parts = IsoSyncPayloads.IsoDeltaPayload.split(
                "minecraft:overworld", -3, 7, 12345L, payload, target);
        assertEquals(3, parts.size());
        byte[] rebuilt = new byte[payload.length];
        int offset = 0;
        for (int i = 0; i < parts.size(); i++) {
            IsoSyncPayloads.IsoDeltaPayload part = parts.get(i);
            assertEquals(i, part.partIndex());
            assertEquals(3, part.partCount());
            assertTrue(part.data().length <= IsoSyncPayloads.MAX_PART_BYTES);
            System.arraycopy(part.data(), 0, rebuilt, offset, part.data().length);
            offset += part.data().length;
        }
        assertArrayEquals(payload, rebuilt);
    }

    @Test
    void isoDimensionCacheCreatesIsoSubdirectory(@TempDir Path tempDir) {
        IsoDimensionCache cache = new IsoDimensionCache(tempDir);
        assertEquals(tempDir.resolve("iso_chunks"), cache.isoDir());
        assertTrue(cache.get(0, 0).isEmpty());
    }
}
