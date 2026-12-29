package cn.nukkit.level;

/**
 * 向替换表添加一条映射的结果。除 {@link #ADDED} 外，映射都不会生效。
 */
public enum BlockRemapResult {
    /**
     * 已添加
     */
    ADDED,
    /**
     * 源方块已有映射，先添加的映射优先
     */
    DUPLICATE_SOURCE,
    /**
     * 源方块未注册
     */
    UNKNOWN_SOURCE,
    /**
     * 空气不能作为替换源
     */
    SOURCE_AIR,
    /**
     * 源方块带方块实体。方块实体数据不经过替换表，替换后客户端会收到与方块不匹配的方块实体数据
     */
    SOURCE_HAS_BLOCK_ENTITY,
    /**
     * 目标方块未注册，或数据值不合法
     */
    UNKNOWN_TARGET,
    /**
     * 目标方块带方块实体
     */
    TARGET_HAS_BLOCK_ENTITY,
    /**
     * 目标方块在某个可用协议版本的方块调色板中不存在
     */
    TARGET_UNSUPPORTED;

    public boolean isAdded() {
        return this == ADDED;
    }
}
