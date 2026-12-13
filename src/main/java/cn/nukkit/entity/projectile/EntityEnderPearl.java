package cn.nukkit.entity.projectile;

import cn.nukkit.Player;
import cn.nukkit.block.Block;
import cn.nukkit.block.ClipFlag;
import cn.nukkit.entity.Entity;
import cn.nukkit.entity.EntityID;
import cn.nukkit.event.entity.EntityDamageByEntityEvent;
import cn.nukkit.event.entity.EntityDamageEvent;
import cn.nukkit.event.player.PlayerTeleportEvent.TeleportCause;
import cn.nukkit.level.MovingObjectPosition;
import cn.nukkit.level.format.FullChunk;
import cn.nukkit.math.AxisAlignedBB;
import cn.nukkit.math.BlockFace;
import cn.nukkit.math.Mth;
import cn.nukkit.math.SimpleAxisAlignedBB;
import cn.nukkit.math.Vector3;
import cn.nukkit.nbt.tag.CompoundTag;
import cn.nukkit.network.protocol.LevelEventPacket;

import javax.annotation.Nullable;

public class EntityEnderPearl extends EntityProjectile {
    public static final int NETWORK_ID = EntityID.ENDER_PEARL;

    private static final double PUSH_EPSILON = 0.01;
    private static final double MAX_HORIZONTAL_ADJUST_SQUARED = 1.25 * 1.25;
    private static final double MAX_STEP_UP = 0.55;
    private static final double EXTRA_DROP_ALLOWANCE = 0.35;
    private static final double ANCHOR_BACK_OFFSET = 0.15;
    private static final double[] BACKTRACK_STEPS = {0.25, 0.5, 0.75, 1.0};

    @Nullable
    private MovingObjectPosition lastBlockHit;
    @Nullable
    private Vector3 preCollisionPos;

    @Override
    public int getNetworkId() {
        return NETWORK_ID;
    }

    @Override
    public float getWidth() {
        return 0.25f;
    }

    @Override
    public float getHeight() {
        return 0.25f;
    }

    @Override
    protected float getGravity() {
        return 0.03f;
    }

    @Override
    protected float getDrag() {
        return 0.01f;
    }

    public EntityEnderPearl(FullChunk chunk, CompoundTag nbt) {
        this(chunk, nbt, null);
    }

    public EntityEnderPearl(FullChunk chunk, CompoundTag nbt, Entity shootingEntity) {
        super(chunk, nbt, shootingEntity);
    }

    @Override
    public boolean canPassThroughBarrier() {
        return false;
    }

    @Override
    protected void onHitBlock(MovingObjectPosition blockHitResult) {
        this.lastBlockHit = blockHitResult;
        super.onHitBlock(blockHitResult);
    }

    @Override
    public boolean onUpdate(int currentTick) {
        if (this.closed) {
            return false;
        }

        if (!this.isCollided) {
            this.preCollisionPos = copyVec();
        }

        boolean hasUpdate = super.onUpdate(currentTick);

        if (this.isCollided && this.shootingEntity instanceof Player) {
            boolean portal = false;
            for (Block collided : this.getCollisionBlocks()) {
                if (collided.getId() == Block.PORTAL) {
                    portal = true;
                }
            }
            if (!portal) {
                teleport();
            }
        }

        if (this.age > 1200 || this.isCollided) {
            this.close();
            hasUpdate = false;
        }

        return hasUpdate;
    }

    @Override
    public boolean onCollideWithEntity(Entity entity) {
        if (this.shootingEntity instanceof Player) {
            teleport();
        }
        return super.onCollideWithEntity(entity);
    }

    private void teleport() {
        if (this.level != this.shootingEntity.getLevel()) {
            return;
        }

        Player player = (Player) this.shootingEntity;
        Vector3 destination = this.resolveSafeTeleportPosition(player);

        this.level.addLevelEvent(this.shootingEntity.add(0.5, 0.5, 0.5), LevelEventPacket.EVENT_SOUND_PORTAL);
        this.shootingEntity.teleport(destination, TeleportCause.ENDER_PEARL);
        if ((player.getGamemode() & 0x01) == 0) {
            this.shootingEntity.attack(new EntityDamageByEntityEvent(this, shootingEntity, EntityDamageEvent.DamageCause.FALL, 5f, 0f, 0f));
        }
        this.level.addLevelEvent(this, LevelEventPacket.EVENT_PARTICLE_ENDERMAN_TELEPORT);
        this.level.addLevelEvent(this.shootingEntity.add(0.5, 0.5, 0.5), LevelEventPacket.EVENT_SOUND_PORTAL);
    }

    /**
     * 计算不与实心方块碰撞箱重叠的末影珍珠安全落点，避免撞击墙面/墙角/天花板时将玩家卡入方块内部。
     * 同时通过来向射线校验防止将玩家推穿薄墙。
     */
    private Vector3 resolveSafeTeleportPosition(Player player) {
        Vector3 origin = copyVec();
        double halfWidth = player.getWidth() > 0 ? player.getWidth() * 0.5 : 0.3;
        double height = player.getHeight() > 0 ? player.getHeight() : 1.8;

        if (this.isPositionFree(player, origin.x, origin.y, origin.z, halfWidth, height)) {
            return origin;
        }

        Vector3 anchor = this.resolveRayAnchor(origin);
        double candX = origin.x;
        double candY = origin.y;
        double candZ = origin.z;

        // 1. 优先沿撞击面法线将玩家碰撞箱推离撞击方块；若撞击悬空岛屿侧面上沿，优先抬升到方块顶面边缘避免把玩家推出虚空
        if (this.lastBlockHit != null && this.lastBlockHit.block != null) {
            BlockFace face = BlockFace.fromIndex(this.lastBlockHit.sideHit);
            AxisAlignedBB hitBox = this.lastBlockHit.block.getBoundingBox();
            if (face != null && hitBox != null) {
                switch (face) {
                    case EAST -> candX = Math.max(candX, hitBox.getMaxX() + halfWidth + PUSH_EPSILON);
                    case WEST -> candX = Math.min(candX, hitBox.getMinX() - halfWidth - PUSH_EPSILON);
                    case SOUTH -> candZ = Math.max(candZ, hitBox.getMaxZ() + halfWidth + PUSH_EPSILON);
                    case NORTH -> candZ = Math.min(candZ, hitBox.getMinZ() - halfWidth - PUSH_EPSILON);
                    case UP -> candY = Math.max(candY, hitBox.getMaxY() + PUSH_EPSILON);
                    case DOWN -> candY = Math.min(candY, hitBox.getMinY() - height - PUSH_EPSILON);
                }
                if (face.getHorizontalIndex() >= 0
                        && hitBox.getMaxY() - origin.y >= -PUSH_EPSILON
                        && hitBox.getMaxY() - origin.y <= MAX_STEP_UP
                        && !this.hasSupportBelow(player, candX, candY, candZ, halfWidth, 2.0)) {
                    double ledgeY = hitBox.getMaxY() + PUSH_EPSILON;
                    if (this.isValidCandidate(player, origin, anchor, origin.x, ledgeY, origin.z, halfWidth, height)
                            && this.hasSupportBelow(player, origin.x, ledgeY, origin.z, halfWidth, 0.25)) {
                        return new Vector3(origin.x, ledgeY, origin.z);
                    }
                }
            }
        }

        if (this.isValidCandidate(player, origin, anchor, candX, candY, candZ, halfWidth, height)) {
            return new Vector3(candX, candY, candZ);
        }

        // 2. 处理墙角/台阶/门框夹缝：沿最小穿透轴迭代推离相邻碰撞箱
        double iterX = candX;
        double iterY = candY;
        double iterZ = candZ;
        for (int round = 0; round < 4; round++) {
            AxisAlignedBB playerBox = this.buildPlayerBox(iterX, iterY, iterZ, halfWidth, height);
            AxisAlignedBB[] cubes = this.level.getCollisionCubes(player, playerBox, false);
            if (cubes.length == 0) {
                if (this.isWithinAdjustLimits(origin, iterX, iterY, iterZ, height)
                        && this.isReachableWithoutTunneling(anchor, iterX, iterY, iterZ, height)) {
                    return new Vector3(iterX, iterY, iterZ);
                }
                break;
            }
            Vector3 push = this.computeMinimalPush(playerBox, cubes, origin.y);
            if (push == null) {
                break;
            }
            iterX += push.x;
            iterY += push.y;
            iterZ += push.z;
            if (this.isValidCandidate(player, origin, anchor, iterX, iterY, iterZ, halfWidth, height)) {
                return new Vector3(iterX, iterY, iterZ);
            }
        }

        // 3. 沿珍珠飞行来向回退采样，在撞击点空气侧寻找安全落点
        Vector3 backDir = this.resolveBacktrackDirection(origin);
        if (backDir != null) {
            double[] yOffsets = {0.0, -(height - 0.25), 0.25, -0.5};
            for (double step : BACKTRACK_STEPS) {
                double bx = origin.x + backDir.x * step;
                double by = origin.y + backDir.y * step;
                double bz = origin.z + backDir.z * step;
                for (double yOffset : yOffsets) {
                    double ty = by + yOffset;
                    if (this.isValidCandidate(player, origin, anchor, bx, ty, bz, halfWidth, height)) {
                        return new Vector3(bx, ty, bz);
                    }
                }
            }
        }

        // 4. 若仍被狭小空间完全包围，在允许距离内优先落回撞击前空气侧，避免嵌死在墙体里
        if (this.preCollisionPos != null
                && this.isPositionFree(player, this.preCollisionPos.x, this.preCollisionPos.y, this.preCollisionPos.z, halfWidth, height)
                && this.isWithinAdjustLimits(origin, this.preCollisionPos.x, this.preCollisionPos.y, this.preCollisionPos.z, height)) {
            return this.preCollisionPos;
        }
        return origin;
    }

    @Nullable
    private Vector3 resolveBacktrackDirection(Vector3 origin) {
        if (this.preCollisionPos != null) {
            double dx = this.preCollisionPos.x - origin.x;
            double dy = this.preCollisionPos.y - origin.y;
            double dz = this.preCollisionPos.z - origin.z;
            double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (len > 1.0E-4) {
                return new Vector3(dx / len, dy / len, dz / len);
            }
        }
        if (this.lastBlockHit != null) {
            BlockFace face = BlockFace.fromIndex(this.lastBlockHit.sideHit);
            if (face != null) {
                return new Vector3(face.getXOffset(), face.getYOffset(), face.getZOffset());
            }
        }
        return null;
    }

    @Nullable
    private Vector3 computeMinimalPush(AxisAlignedBB playerBox, AxisAlignedBB[] cubes, double originY) {
        double bestDist = Double.POSITIVE_INFINITY;
        double pushX = 0;
        double pushY = 0;
        double pushZ = 0;
        for (AxisAlignedBB cube : cubes) {
            double negX = cube.getMinX() - playerBox.getMaxX() - PUSH_EPSILON;
            double posX = cube.getMaxX() - playerBox.getMinX() + PUSH_EPSILON;
            double negZ = cube.getMinZ() - playerBox.getMaxZ() - PUSH_EPSILON;
            double posZ = cube.getMaxZ() - playerBox.getMinZ() + PUSH_EPSILON;
            double negY = cube.getMinY() - playerBox.getMaxY() - PUSH_EPSILON;
            double posY = cube.getMaxY() - playerBox.getMinY() + PUSH_EPSILON;

            if (Math.abs(negX) < bestDist) {
                bestDist = Math.abs(negX);
                pushX = negX;
                pushY = 0;
                pushZ = 0;
            }
            if (Math.abs(posX) < bestDist) {
                bestDist = Math.abs(posX);
                pushX = posX;
                pushY = 0;
                pushZ = 0;
            }
            if (Math.abs(negZ) < bestDist) {
                bestDist = Math.abs(negZ);
                pushX = 0;
                pushY = 0;
                pushZ = negZ;
            }
            if (Math.abs(posZ) < bestDist) {
                bestDist = Math.abs(posZ);
                pushX = 0;
                pushY = 0;
                pushZ = posZ;
            }
            if (Math.abs(negY) < bestDist) {
                bestDist = Math.abs(negY);
                pushX = 0;
                pushY = negY;
                pushZ = 0;
            }
            // 仅允许小幅抬脚脱离地面/台阶上缘，避免撞击墙侧时被抬上高台
            if (posY > 0 && (playerBox.getMinY() + posY - originY) <= MAX_STEP_UP && posY < bestDist) {
                bestDist = posY;
                pushX = 0;
                pushY = posY;
                pushZ = 0;
            }
        }
        return Double.isFinite(bestDist) ? new Vector3(pushX, pushY, pushZ) : null;
    }

    private Vector3 resolveRayAnchor(Vector3 origin) {
        Vector3 backDir = this.resolveBacktrackDirection(origin);
        if (backDir == null) {
            return origin;
        }
        double offset = ANCHOR_BACK_OFFSET;
        if (this.preCollisionPos != null) {
            offset = Math.min(ANCHOR_BACK_OFFSET, origin.distance(this.preCollisionPos));
        }
        return new Vector3(
                origin.x + backDir.x * offset,
                origin.y + backDir.y * offset,
                origin.z + backDir.z * offset
        );
    }

    private boolean isValidCandidate(Player player, Vector3 origin, Vector3 anchor,
                                     double x, double y, double z, double halfWidth, double height) {
        return this.isWithinAdjustLimits(origin, x, y, z, height)
                && this.isPositionFree(player, x, y, z, halfWidth, height)
                && this.isReachableWithoutTunneling(anchor, x, y, z, height);
    }

    private boolean isWithinAdjustLimits(Vector3 origin, double x, double y, double z, double height) {
        double dy = y - origin.y;
        if (dy > MAX_STEP_UP || dy < -(height + EXTRA_DROP_ALLOWANCE)) {
            return false;
        }
        double dx = x - origin.x;
        double dz = z - origin.z;
        return dx * dx + dz * dz <= MAX_HORIZONTAL_ADJUST_SQUARED;
    }

    private boolean hasSupportBelow(Player player, double x, double y, double z, double halfWidth, double depth) {
        AxisAlignedBB supportProbe = new SimpleAxisAlignedBB(
                x - halfWidth, y - depth, z - halfWidth,
                x + halfWidth, y + PUSH_EPSILON, z + halfWidth
        );
        return this.level.getCollisionCubes(player, supportProbe, false).length > 0;
    }

    private boolean isPositionFree(Player player, double x, double y, double z, double halfWidth, double height) {
        AxisAlignedBB bb = this.buildPlayerBox(x, y, z, halfWidth, height);
        return this.level.getCollisionCubes(player, bb, false).length == 0;
    }

    private boolean isReachableWithoutTunneling(Vector3 anchor, double x, double y, double z, double height) {
        Vector3 targetCenter = new Vector3(x, y + Math.min(0.9, height * 0.5), z);
        double dist = anchor.distance(targetCenter);
        if (dist <= 1.0E-3) {
            return true;
        }
        int clipFlags = ClipFlag.CLAMP;
        if (this.canPassThroughBarrier()) {
            clipFlags |= ClipFlag.IGNORE_BARRIER;
        }
        int maxDistance = Math.max(4, Mth.ceil(dist) + 1);
        return this.level.clip(anchor, targetCenter, maxDistance, clipFlags) == null;
    }

    private AxisAlignedBB buildPlayerBox(double x, double y, double z, double halfWidth, double height) {
        return new SimpleAxisAlignedBB(
                x - halfWidth, y, z - halfWidth,
                x + halfWidth, y + height, z + halfWidth
        );
    }

    @Override
    public void spawnTo(Player player) {
        if (this.hasSpawned.containsKey(player.getLoaderId())) {
            return;
        }

        player.dataPacket(createAddEntityPacket());

        super.spawnTo(player);
    }
}
