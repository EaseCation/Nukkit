package cn.nukkit.event.player;

import cn.nukkit.Player;
import cn.nukkit.event.HandlerList;
import cn.nukkit.math.Vector3;

/**
 * 服务端判定退回玩家移动时触发，只供观测，不能改变结果。
 * 触发时纠正包未必已经发出，玩家当前坐标也可能仍是被拒位置，应以 {@link #getFrom()} 和 {@link #getTo()} 为准。
 */
public class PlayerMovementRejectedEvent extends PlayerEvent {

    private static final HandlerList handlers = new HandlerList();

    private final Vector3 from;
    private final Vector3 to;
    private final Reason reason;

    public static HandlerList getHandlers() {
        return handlers;
    }

    public PlayerMovementRejectedEvent(Player player, Vector3 from, Vector3 to, Reason reason) {
        this.player = player;
        this.from = new Vector3(from.x, from.y, from.z);
        this.to = new Vector3(to.x, to.y, to.z);
        this.reason = reason;
    }

    /** 玩家被退回的位置。 */
    public Vector3 getFrom() {
        return this.from;
    }

    /** 客户端请求但被拒绝的位置。 */
    public Vector3 getTo() {
        return this.to;
    }

    public Reason getReason() {
        return this.reason;
    }

    public enum Reason {
        /** 单次提交超过每 tick 位移上限，输入积压后一次到达也会命中。 */
        TOO_FAR,
        /** 客户端 tick 早于已提交的输入。 */
        STALE_CLIENT_TICK,
        /** 目标区块不存在或尚未生成。 */
        CHUNK_NOT_READY,
        /** 碰撞后的实际位置与客户端位置偏差过大。 */
        INVALID_MOVE,
        /** 插件取消了移动事件。 */
        MOVE_CANCELLED,
        /** 插件改写了目的地，但传送未成功。 */
        TELEPORT_FAILED,
    }
}
