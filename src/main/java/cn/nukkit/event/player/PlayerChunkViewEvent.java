package cn.nukkit.event.player;

import cn.nukkit.Player;
import cn.nukkit.event.HandlerList;
import cn.nukkit.level.ChunkView;
import cn.nukkit.level.Level;
import lombok.Getter;
import lombok.Setter;

import javax.annotation.Nullable;

/**
 * 主线程在区块首次发送或视图失效时选择展示内容，早于缓存查询。
 * 监听器只选择预构建的不可变视图，同一场景应复用实例。空值代表原始世界。
 * 子区块和增量更新复用这一决定。切换场景后调用玩家的视图失效接口。
 */
@Getter
public final class PlayerChunkViewEvent extends PlayerEvent {
    private static final HandlerList handlers = new HandlerList();

    private final Level level;
    private final int chunkX;
    private final int chunkZ;
    @Nullable
    @Setter
    private ChunkView view;

    public PlayerChunkViewEvent(Player player, Level level, int chunkX, int chunkZ) {
        this.player = player;
        this.level = level;
        this.chunkX = chunkX;
        this.chunkZ = chunkZ;
    }

    public static HandlerList getHandlers() {
        return handlers;
    }
}
