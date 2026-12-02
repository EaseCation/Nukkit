package cn.nukkit.level.util;

import cn.nukkit.Player;
import cn.nukkit.level.Level;
import cn.nukkit.math.Vector3;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongComparator;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AroundPlayerChunkComparatorTest {

    private static Player mockPlayer(int chunkX, int chunkZ, double yaw, Vector3 speed) {
        Player player = mock(Player.class);
        when(player.getChunkX()).thenReturn(chunkX);
        when(player.getChunkZ()).thenReturn(chunkZ);
        player.yaw = yaw;
        player.speed = speed;
        return player;
    }

    @Test
    void stationaryPlayerUsesYawFacingToPrioritizeForwardCorridor() {
        // yaw = 270 -> facing East (+X)
        Player player = mockPlayer(0, 0, 270.0, new Vector3(0.0, 0.0, 0.0));
        LongComparator cmp = new AroundPlayerChunkComparator(player).snapshot();

        long forwardEast = Level.chunkHash(5, 0);
        long behindWest = Level.chunkHash(-2, 0);
        assertTrue(cmp.compare(forwardEast, behindWest) < 0,
                "Stationary player facing East must load forward East chunks before behind West chunks");
    }

    @Test
    void turnaroundUsesYawFacingInsteadOfOpposingResidualSpeed() {
        // Residual speed = (+0.8, 0, 0) means previous movement was -X (West, since speed = from - to),
        // while yaw = 270 means player just spun 180° to face +X (East).
        Player player = mockPlayer(0, 0, 270.0, new Vector3(0.8, 0.0, 0.0));
        LongComparator cmp = new AroundPlayerChunkComparator(player).snapshot();

        long forwardMid = Level.chunkHash(4, 0);
        long forwardFar = Level.chunkHash(12, 0);
        long behindNear = Level.chunkHash(-2, 0);

        assertTrue(cmp.compare(forwardMid, behindNear) < 0);
        assertTrue(cmp.compare(forwardFar, behindNear) < 0,
                "Far forward corridor chunk must still load ahead of behind-player chunk on 180-degree turnaround");
    }

    @Test
    void forwardHemisphereLoadsAheadOfBehindHemisphereWhilePreservingImmediateCore() {
        // Running West (-X): speed = from - to = (+0.6, 0, 0), yaw = 90 (facing West -X)
        Player player = mockPlayer(10, -4, 90.0, new Vector3(0.6, 0.0, 0.0));
        LongComparator cmp = new AroundPlayerChunkComparator(player).snapshot();

        LongArrayList chunks = new LongArrayList();
        int radius = 12;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (dx * dx + dz * dz <= radius * radius) {
                    chunks.add(Level.chunkHash(10 + dx, -4 + dz));
                }
            }
        }
        chunks.unstableSort(cmp);

        // Center chunk must always be first.
        assertEquals(Level.chunkHash(10, -4), chunks.getLong(0));

        // Among chunks outside the immediate 3x3 core (distSq > 2),
        // every forward-hemisphere chunk (dx <= 0 when facing -X) must precede every behind-hemisphere chunk (dx > 0).
        int lastForwardIdx = -1;
        int firstBehindIdx = Integer.MAX_VALUE;
        int lastCoreIdx = -1;
        int firstFarIdx = Integer.MAX_VALUE;
        for (int i = 0; i < chunks.size(); i++) {
            long h = chunks.getLong(i);
            int dx = Level.getHashX(h) - 10;
            int dz = Level.getHashZ(h) - (-4);
            int distSq = dx * dx + dz * dz;
            if (distSq <= 2) {
                lastCoreIdx = Math.max(lastCoreIdx, i);
            } else {
                firstFarIdx = Math.min(firstFarIdx, i);
                if (dx <= 0) {
                    lastForwardIdx = Math.max(lastForwardIdx, i);
                } else {
                    firstBehindIdx = Math.min(firstBehindIdx, i);
                }
            }
        }

        assertTrue(lastCoreIdx < firstFarIdx, "Immediate 3x3 core must load before outer chunks");
        assertTrue(lastForwardIdx < firstBehindIdx,
                "All forward-hemisphere chunks must sort ahead of all behind-hemisphere chunks");
    }
}
