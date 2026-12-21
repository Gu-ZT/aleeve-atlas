package dev.dubhe.map.sync;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/// 远端占位玩家实体 ID 分配测试。
class ClientPlayerPositionsProxyIdTest {
    @Test
    void nextProxyEntityIdAllocatesNegativeNonZeroValuesAndWrapsCleanly() {
        Assertions.assertEquals(-1, ClientPlayerPositions.nextProxyEntityId(0));
        Assertions.assertEquals(-2, ClientPlayerPositions.nextProxyEntityId(-1));
        Assertions.assertEquals(-3, ClientPlayerPositions.nextProxyEntityId(-2));
        Assertions.assertEquals(-1, ClientPlayerPositions.nextProxyEntityId(Integer.MIN_VALUE));

        int id = 0;
        for (int i = 0; i < 1024; i++) {
            id = ClientPlayerPositions.nextProxyEntityId(id);
            Assertions.assertTrue(id < 0, "proxy entity id must stay strictly negative: " + id);
        }
    }
}
