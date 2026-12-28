package cn.nukkit.level;

import javax.annotation.Nullable;

/**
 * 不可变的区块展示方案。按实例身份共享任务与缓存，不持有玩家、世界或可变区块。
 * 事件已经按区块坐标选择方案，子区块按世界区段 Y 选择调色板。返回空值沿用原始数据。
 * 未来局部覆盖和快照可以扩展区段编码，保持事件、队列及缓存的身份语义不变。
 */
public interface ChunkView {
    @Nullable
    BlockView paletteForSection(int sectionY);

    /**
     * 增量更新传入世界坐标与数据层。结果必须与同位置的区块编码一致。
     */
    default int remapUpdate(int x, int y, int z, int layer, int fullId) {
        BlockView palette = paletteForSection(y >> 4);
        return palette == null ? fullId : palette.remap(fullId);
    }
}
