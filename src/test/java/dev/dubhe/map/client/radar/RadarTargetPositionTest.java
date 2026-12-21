package dev.dubhe.map.client.radar;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/// 雷达目标来源标记与位置插值选择的回归测试。
class RadarTargetPositionTest {
    private record StubEntity(UUID id, String label) {
    }

    @Test
    void collectTargetsMarksLoadedAndRemoteAndPrefersLoadedOnDuplicate() {
        UUID sharedId = UUID.randomUUID();
        UUID loadedOnlyId = UUID.randomUUID();
        UUID remoteOnlyId = UUID.randomUUID();

        StubEntity loadedOnly = new StubEntity(loadedOnlyId, "loaded-only");
        StubEntity loadedShared = new StubEntity(sharedId, "loaded-shared");
        StubEntity remoteShared = new StubEntity(sharedId, "remote-shared");
        StubEntity remoteOnly = new StubEntity(remoteOnlyId, "remote-only");

        List<RadarRenderer.RadarTarget<StubEntity>> targets = RadarRenderer.collectTargets(
                List.of(loadedOnly, loadedShared),
                List.of(remoteShared, remoteOnly),
                StubEntity::id);

        Assertions.assertEquals(3, targets.size());
        Assertions.assertEquals(new RadarRenderer.RadarTarget<>(loadedOnly, true), targets.get(0));
        Assertions.assertEquals(new RadarRenderer.RadarTarget<>(loadedShared, true), targets.get(1));
        Assertions.assertEquals(new RadarRenderer.RadarTarget<>(remoteOnly, false), targets.get(2));
    }

    @Test
    void selectPositionEvaluatesOnlyMatchingBranch() {
        Vec3 interpolated = new Vec3(1.0, 2.0, 3.0);
        Vec3 current = new Vec3(4.0, 5.0, 6.0);

        AtomicBoolean interpolatedCalled = new AtomicBoolean();
        AtomicBoolean currentCalled = new AtomicBoolean();
        Vec3 loadedPos = RadarRenderer.selectPosition(
                true,
                () -> {
                    interpolatedCalled.set(true);
                    return interpolated;
                },
                () -> {
                    currentCalled.set(true);
                    return current;
                });
        Assertions.assertEquals(interpolated, loadedPos);
        Assertions.assertTrue(interpolatedCalled.get());
        Assertions.assertFalse(currentCalled.get());

        interpolatedCalled.set(false);
        currentCalled.set(false);
        Vec3 remotePos = RadarRenderer.selectPosition(
                false,
                () -> {
                    interpolatedCalled.set(true);
                    return interpolated;
                },
                () -> {
                    currentCalled.set(true);
                    return current;
                });
        Assertions.assertEquals(current, remotePos);
        Assertions.assertFalse(interpolatedCalled.get());
        Assertions.assertTrue(currentCalled.get());
    }
}
