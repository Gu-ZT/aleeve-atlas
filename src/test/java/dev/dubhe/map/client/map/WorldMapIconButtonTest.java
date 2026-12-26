package dev.dubhe.map.client.map;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldMapIconButtonTest {
    private static final String ATLAS_RESOURCE = "/assets/aleeve_atlas/textures/gui/world_map_icons_sdf.png";
    private static final String SHADER_RESOURCE = "/assets/aleeve_atlas/shaders/core/world_map_icon_sdf.fsh";

    @Test
    void iconEnumDefinesClaimModeStatesAtExpectedIndices() {
        assertEquals(8, WorldMapIconButton.Icon.values().length);
        assertEquals(6, WorldMapIconButton.Icon.CLAIM_MODE.index);
        assertEquals(7, WorldMapIconButton.Icon.CLAIM_MODE_EXIT.index);
    }

    @Test
    void sdfAtlasContainsEightTilesWithClaimIconsPopulated() throws IOException {
        try (InputStream in = WorldMapIconButtonTest.class.getResourceAsStream(ATLAS_RESOURCE)) {
            assertNotNull(in, "Missing " + ATLAS_RESOURCE);
            BufferedImage image = ImageIO.read(in);
            assertNotNull(image);
            assertEquals(1024, image.getWidth());
            assertEquals(128, image.getHeight());
            assertTileHasShapeAndStroke(image, WorldMapIconButton.Icon.CLAIM_MODE.index);
            assertTileHasShapeAndStroke(image, WorldMapIconButton.Icon.CLAIM_MODE_EXIT.index);
        }
    }

    @Test
    void sdfShaderTileCountMatchesAtlas() throws IOException {
        try (InputStream in = WorldMapIconButtonTest.class.getResourceAsStream(SHADER_RESOURCE)) {
            assertNotNull(in, "Missing " + SHADER_RESOURCE);
            String shader = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(shader.contains("texCoord0.x * 8.0"), "Expected tile count 8.0 in shader");
            assertTrue(shader.contains("tileIndex / 8.0"), "Expected tileMinU / 8.0 in shader");
            assertTrue(shader.contains("(tileIndex + 1.0) / 8.0"), "Expected tileMaxU / 8.0 in shader");
            assertTrue(shader.contains("0.025 / 8.0"), "Expected shadow offset / 8.0 in shader");
            assertFalse(shader.contains("6.0"), "Stale 6.0 tile count found in shader");
        }
    }

    @Test
    void toolbarStacksClaimButtonAboveStructureButtonWithoutOverlap() {
        int step = WorldMapIconButton.SIZE + WorldMapIconButton.GAP;
        for (int height : new int[] { 176, 240, 480 }) {
            int[] ys = WorldMapScreen.toolbarStartYs(height, true);
            assertEquals(ys[1] - step, ys[0], "height=" + height);
            assertTrue(ys[0] >= WorldMapIconButton.SCREEN_MARGIN, "height=" + height);
            assertEquals(height - WorldMapIconButton.SCREEN_MARGIN - (6 * WorldMapIconButton.SIZE + 5 * WorldMapIconButton.GAP),
                    ys[1], "height=" + height);
        }

        int[] compactWithClaim = WorldMapScreen.toolbarStartYs(140, true);
        assertEquals(WorldMapIconButton.SCREEN_MARGIN, compactWithClaim[0]);
        assertEquals(WorldMapIconButton.SCREEN_MARGIN + step, compactWithClaim[1]);

        int[] compactWithoutClaim = WorldMapScreen.toolbarStartYs(140, false);
        assertEquals(WorldMapIconButton.SCREEN_MARGIN, compactWithoutClaim[1]);
    }

    private static void assertTileHasShapeAndStroke(BufferedImage atlas, int tileIndex) {
        int startX = tileIndex * 128;
        int shapeInside = 0;
        int strokeInside = 0;
        for (int y = 0; y < 128; y++) {
            for (int x = startX; x < startX + 128; x++) {
                int argb = atlas.getRGB(x, y);
                int r = (argb >> 16) & 0xFF;
                int g = (argb >> 8) & 0xFF;
                if (r >= 128) {
                    shapeInside++;
                }
                if (g >= 128) {
                    strokeInside++;
                }
            }
        }
        assertTrue(shapeInside > 500, "Tile " + tileIndex + " shape SDF too sparse: " + shapeInside);
        assertTrue(strokeInside > 100, "Tile " + tileIndex + " stroke SDF too sparse: " + strokeInside);
    }
}
