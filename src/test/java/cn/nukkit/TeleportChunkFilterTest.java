package cn.nukkit;

import cn.nukkit.level.Level;
import cn.nukkit.math.Vector3;
import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongList;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.util.function.BiPredicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.CALLS_REAL_METHODS;

class TeleportChunkFilterTest {

    private static ProbePlayer createPlayer(Level level, BiPredicate<Integer, Integer> filter) {
        ProbePlayer player = mock(ProbePlayer.class, CALLS_REAL_METHODS);
        player.configure(level, filter);
        doNothing().when(player).spawnToAll();
        return player;
    }

    @Test
    void teleportAtFilterBoundaryCompletesWhenAllowedChunksAreDelivered() {
        Level level = mock(Level.class);
        // 复现偷蛋独立 Boss 竞技场受管区块范围（cx=11..18, cz=-3..2），落点位于边界区块 (11, 0)。
        BiPredicate<Integer, Integer> arenaFilter = (cx, cz) -> cx >= 11 && cx <= 18 && cz >= -3 && cz <= 2;
        ProbePlayer player = createPlayer(level, arenaFilter);
        player.setTeleportTarget(11 * 16 + 8.0, 65.0, 8.0, 4);

        assertTrue(player.orderChunks());
        assertFalse(player.loadQueue.containsKey(Level.chunkHash(10, 0)),
                "Filtered chunk outside arena boundary must not be queued");
        assertTrue(player.loadQueue.containsKey(Level.chunkHash(11, 0)),
                "Center chunk must be queued");

        // 模拟全部获准发送的区块投递完成。
        player.deliverAllQueuedChunks();

        assertTrue(player.checkTeleportPosition(),
                "Teleport must complete once all allowed chunks around boundary are delivered");
        assertNull(player.teleportPosition);
        assertEquals(11 * 16 + 8.0, player.forceMovement.x);
    }

    @Test
    void teleportStillWaitsForRequiredAllowedNeighborChunk() {
        Level level = mock(Level.class);
        BiPredicate<Integer, Integer> arenaFilter = (cx, cz) -> cx >= 11 && cx <= 18 && cz >= -3 && cz <= 2;
        ProbePlayer player = createPlayer(level, arenaFilter);
        Vector3 target = player.setTeleportTarget(11 * 16 + 8.0, 65.0, 8.0, 4);

        assertTrue(player.orderChunks());
        long missingAllowedNeighbor = Level.chunkHash(12, 0);
        assertTrue(player.loadQueue.containsKey(missingAllowedNeighbor));

        // 刻意漏掉 1 个获准发送的相邻区块，确认传送不会提前放行。
        player.deliverAllQueuedChunksExcept(missingAllowedNeighbor);

        assertFalse(player.checkTeleportPosition(),
                "Teleport must remain pending while an allowed neighbor chunk is not yet delivered");
        assertSame(target, player.teleportPosition);

        // 补齐该必需相邻区块后，传送应立即完成。
        player.usedChunks.put(missingAllowedNeighbor, true);
        assertTrue(player.checkTeleportPosition());
        assertNull(player.teleportPosition);
    }

    @Test
    void teleportAtNegativeCoordinateNearZeroAlignsCenterChunkWithOrderChunks() {
        Level level = mock(Level.class);
        // 落点 (-0.5, 65, -0.5) 实际属于区块 (-1, -1)；过滤掉区块 (0, *) 验证负坐标不再向零截断错位。
        BiPredicate<Integer, Integer> negativeSideOnly = (cx, cz) -> cx <= -1 && cz <= -1;
        ProbePlayer player = createPlayer(level, negativeSideOnly);
        player.setTeleportTarget(-0.5, 65.0, -0.5, 4);

        assertTrue(player.orderChunks());
        assertTrue(player.loadQueue.containsKey(Level.chunkHash(-1, -1)));
        assertFalse(player.loadQueue.containsKey(Level.chunkHash(0, 0)));

        player.deliverAllQueuedChunks();

        assertTrue(player.checkTeleportPosition(),
                "Negative coordinate near zero must resolve center chunk via floor rather than truncation");
        assertNull(player.teleportPosition);
    }

    private static class ProbePlayer extends Player {
        private BiPredicate<Integer, Integer> chunkFilter;

        private ProbePlayer() {
            super(null, 0L, InetSocketAddress.createUnresolved("localhost", 0));
        }

        private void configure(Level level, BiPredicate<Integer, Integer> chunkFilter) {
            this.level = level;
            this.chunkFilter = chunkFilter;
            this.connected = true;
            this.spawned = true;
            this.teleportChunkLoaded = true;
            this.usedChunks = new Long2BooleanOpenHashMap();
            this.loadQueue = new Long2IntOpenHashMap();
        }

        private Vector3 setTeleportTarget(double x, double y, double z, int radius) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.chunkRadius = radius;
            this.teleportPosition = new Vector3(x, y, z);
            this.forceMovement = this.teleportPosition;
            return this.teleportPosition;
        }

        private void deliverAllQueuedChunks() {
            deliverAllQueuedChunksExcept(Long.MIN_VALUE);
        }

        private void deliverAllQueuedChunksExcept(long skipIndex) {
            LongList indexes = new LongArrayList(this.loadQueue.keySet());
            for (long index : indexes) {
                if (index == skipIndex) {
                    continue;
                }
                this.usedChunks.put(index, true);
                this.loadQueue.remove(index);
            }
        }

        @Override
        protected boolean shouldSendChunk(int chunkX, int chunkZ) {
            return chunkFilter == null || chunkFilter.test(chunkX, chunkZ);
        }
    }
}
