package cn.nukkit.level.format;

import cn.nukkit.block.Block;
import cn.nukkit.level.BlockView;
import cn.nukkit.level.GlobalBlockPaletteInterface.StaticVersion;
import cn.nukkit.utils.BinaryStream;

import javax.annotation.Nullable;
import java.util.function.IntFunction;

/**
 * Sub chunk.
 * @author MagicDroidX @ Nukkit Project
 */
public interface ChunkSection {
    int getY();

    int getBlockId(int layer, int x, int y, int z);

    void setBlockId(int layer, int x, int y, int z, int id);

    void setBlockData(int layer, int x, int y, int z, int data);

    int getFullBlock(int layer, int x, int y, int z);

    Block getAndSetBlock(int layer, int x, int y, int z, Block block);

    boolean setFullBlockId(int layer, int x, int y, int z, int fullId);

    default boolean setBlock(int layer, int x, int y, int z, int blockId) {
        return this.setBlock(layer, x, y, z, blockId, 0);
    }

    boolean setBlock(int layer, int x, int y, int z, int blockId, int meta);

    int getBlockSkyLight(int x, int y, int z);

    void setBlockSkyLight(int x, int y, int z, int level);

    int getBlockLight(int x, int y, int z);

    void setBlockLight(int x, int y, int z, int level);

    byte[] getIdArray();

    byte[] getDataArray();

    byte[] getSkyLightArray();

    byte[] getLightArray();

    boolean isEmpty();

    default boolean isEmpty(boolean fast) {
        return isEmpty();
    }

    boolean hasLayer(int layer);

    @Deprecated
    void writeToLegacy(BinaryStream stream);

    /**
     * Paletted sub chunk storage (static runtime).
     * @since 1.16.100
     */
    void writeTo(BinaryStream stream, StaticVersion version);

    /**
     * 写出前按方块视图替换方块，视图为空时与 {@link #writeTo(BinaryStream, StaticVersion)} 相同。
     * 能存储方块的实现必须重写。
     */
    default void writeTo(BinaryStream stream, StaticVersion version, @Nullable BlockView view) {
        writeTo(stream, version);
    }

    /**
     * Paletted sub chunk storage (runtime).
     * @since 1.2.13
     */
    void writeTo(BinaryStream stream);

    /**
     * Paletted sub chunk storage (client blob cache).
     * @return all air
     * @since 1.12.0
     */
    boolean writeToCache(BinaryStream stream);

    /**
     * Paletted sub chunk storage (client blob cache).
     * @return all air
     * @since 1.12.0
     */
    default boolean writeToCache(BinaryStream stream, IntFunction<String> blockIdToName) {
        return writeToCache(stream);
    }

    /**
     * 写出客户端缓存格式前按方块视图替换方块，视图为空时与 {@link #writeToCache(BinaryStream)} 相同。
     * 能存储方块的实现必须重写。
     * @return all air（按替换后的方块判断）
     */
    default boolean writeToCache(BinaryStream stream, @Nullable BlockView view) {
        return writeToCache(stream);
    }

    /**
     * 主层方块的标准完整方块 ID，存储编码不同的实现必须重写。
     */
    default int getViewFullId(int x, int y, int z) {
        return getFullBlock(0, x, y, z);
    }

    /**
     * 只有确定视图不会改变本区段的任何方块时才返回 true。
     */
    default boolean isUnchangedBy(BlockView view) {
        return isEmpty();
    }

    /**
     * 只有确定视图不会影响高度图时才返回 false。
     */
    default boolean changesLightBlocking(BlockView view) {
        return !isEmpty();
    }

    /**
     * 为尚未找到遮光方块的列填入本区段内最高遮光方块的 Y 坐标。
     *
     * @param highestY 按 (z << 4) | x 索引，未找到时为 {@link Integer#MIN_VALUE}
     * @param remaining 尚未找到的列数
     * @param view 不为空时按替换后的方块判断
     * @return 仍未找到的列数
     */
    default int fillHighestLightBlockingY(int[] highestY, int remaining, int baseY, @Nullable BlockView view) {
        if (isEmpty()) {
            return remaining;
        }
        for (int x = 0; x < 16 && remaining > 0; x++) {
            for (int z = 0; z < 16 && remaining > 0; z++) {
                int index = (z << 4) | x;
                if (highestY[index] != Integer.MIN_VALUE) {
                    continue;
                }
                for (int y = 15; y >= 0; y--) {
                    int id = getBlockId(0, x, y, z);
                    if (view != null) {
                        id = Block.getIdFromFullId(view.remap(getViewFullId(x, y, z)));
                    }
                    if (id != Block.AIR && Block.lightBlocking[id]) {
                        highestY[index] = baseY + y;
                        remaining--;
                        break;
                    }
                }
            }
        }
        return remaining;
    }

    /**
     * Paletted sub chunk storage.
     * @since 1.2.13
     */
    void writeToDisk(BinaryStream stream);

    default boolean compress() {
        return false;
    }

    boolean isDirty();

    void setDirty();

    ChunkSection copy();
}
