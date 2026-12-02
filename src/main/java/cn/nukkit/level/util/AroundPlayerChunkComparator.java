package cn.nukkit.level.util;

import cn.nukkit.Player;
import cn.nukkit.level.Level;
import cn.nukkit.math.Vector3;
import it.unimi.dsi.fastutil.longs.LongComparator;

public class AroundPlayerChunkComparator implements LongComparator {
    private static final double MIN_MOVE_SPEED_SQ = 1e-4;
    private static final double FORWARD_SHIFT_CHUNKS = 4.0;
    private static final int NEAR_TIER_SCALE = 1024;
    private static final int FAR_TIER_BASE = 3 * NEAR_TIER_SCALE;
    private static final int BEHIND_HEMISPHERE_PENALTY = 1 << 22;
    private static final double SCORE_SCALE = 64.0;

    private final Player player;

    public AroundPlayerChunkComparator(Player player) {
        this.player = player;
    }

    /**
     * 捕获本次排序快照，确保单次排序内所有比较共享同一基准与严格弱序。
     */
    public LongComparator snapshot() {
        int spawnX = this.player.getChunkX();
        int spawnZ = this.player.getChunkZ();
        double yaw = this.player.yaw;
        boolean hasFacing = Double.isFinite(yaw);
        double facingX = 0.0;
        double facingZ = 0.0;
        if (hasFacing) {
            double yawRad = Math.toRadians(yaw);
            facingX = -Math.sin(yawRad);
            facingZ = Math.cos(yawRad);
        }

        double dirX = facingX;
        double dirZ = facingZ;
        Vector3 speed = this.player.speed;
        if (speed != null) {
            // Player.speed 保存的是负向位移 (from - to)，取反得到实际水平前进方向。
            double moveX = -speed.x;
            double moveZ = -speed.z;
            if (Double.isFinite(moveX) && Double.isFinite(moveZ)) {
                double lenSq = moveX * moveX + moveZ * moveZ;
                if (lenSq >= MIN_MOVE_SPEED_SQ) {
                    if (!hasFacing || (moveX * facingX + moveZ * facingZ) >= 0.0) {
                        double invLen = 1.0 / Math.sqrt(lenSq);
                        dirX = moveX * invLen;
                        dirZ = moveZ * invLen;
                    }
                }
            }
        }
        final double finalDirX = dirX;
        final double finalDirZ = dirZ;
        return (o1, o2) -> Integer.compare(
                score(spawnX, spawnZ, finalDirX, finalDirZ, Level.getHashX(o1), Level.getHashZ(o1)),
                score(spawnX, spawnZ, finalDirX, finalDirZ, Level.getHashX(o2), Level.getHashZ(o2))
        );
    }

    @Override
    public int compare(long o1, long o2) {
        return this.snapshot().compare(o1, o2);
    }

    static int score(int spawnX, int spawnZ, double dirX, double dirZ, int x, int z) {
        int dx = x - spawnX;
        int dz = z - spawnZ;
        int distSq = dx * dx + dz * dz;
        double dot = dx * dirX + dz * dirZ;
        if (distSq <= 2) {
            return distSq * NEAR_TIER_SCALE - (int) Math.round(dot * SCORE_SCALE);
        }
        double sdx = dx - FORWARD_SHIFT_CHUNKS * dirX;
        double sdz = dz - FORWARD_SHIFT_CHUNKS * dirZ;
        double shiftedDistSq = sdx * sdx + sdz * sdz;
        int hemispherePenalty = dot < 0.0 ? BEHIND_HEMISPHERE_PENALTY : 0;
        return FAR_TIER_BASE + hemispherePenalty + (int) Math.round(shiftedDistSq * SCORE_SCALE);
    }
}
