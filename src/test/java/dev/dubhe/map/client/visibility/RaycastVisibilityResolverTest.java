package dev.dubhe.map.client.visibility;

import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/// 射线可见性 ClipContext 构造的回归测试。
class RaycastVisibilityResolverTest {
    @Test
    void createClipContextWithNullObserverUsesEmptyCollisionContext() {
        Vec3 from = new Vec3(0.0, 64.0, 0.0);
        Vec3 to = new Vec3(10.0, 64.0, 10.0);

        ClipContext context = Assertions.assertDoesNotThrow(
                () -> RaycastVisibilityResolver.createClipContext(null, from, to));
        Assertions.assertEquals(from, context.getFrom());
        Assertions.assertEquals(to, context.getTo());
    }
}
