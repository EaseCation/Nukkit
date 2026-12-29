package cn.nukkit.level.format.anvil.util;

import cn.nukkit.block.Block;
import cn.nukkit.block.Blocks;
import cn.nukkit.level.BlockView;
import cn.nukkit.level.GlobalBlockPalette;
import cn.nukkit.level.GlobalBlockPaletteInterface;
import cn.nukkit.level.GlobalBlockPaletteInterface.StaticVersion;
import cn.nukkit.level.util.PalettedSubChunkStorage;
import cn.nukkit.utils.BinaryStream;
import com.google.common.base.Preconditions;
import lombok.extern.log4j.Log4j2;

import javax.annotation.Nullable;
import java.util.Arrays;
import java.util.NoSuchElementException;
import java.util.function.IntFunction;

@Log4j2
public class BlockStorage {
    private static final int SECTION_SIZE = 4096;
    private final byte[] blockIds;
    private final NibbleArray blockData;

    public BlockStorage() {
        blockIds = new byte[SECTION_SIZE];
        blockData = new NibbleArray(SECTION_SIZE);
    }

    private BlockStorage(byte[] blockIds, NibbleArray blockData) {
        this.blockIds = blockIds;
        this.blockData = blockData;
    }

    private static int getIndex(int x, int y, int z) {
        int index = (x << 8) + (z << 4) + y; // XZY = Bedrock format
        Preconditions.checkArgument(index >= 0 && index < SECTION_SIZE, "Invalid index");
        return index;
    }

    public int getBlockData(int x, int y, int z) {
        return blockData.get(getIndex(x, y, z)) & 0xf;
    }

    public int getBlockId(int x, int y, int z) {
        return blockIds[getIndex(x, y, z)] & 0xFF;
    }

    public void setBlockId(int x, int y, int z, int id) {
        blockIds[getIndex(x, y, z)] = (byte) (id & 0xff);
    }

    public void setBlockData(int x, int y, int z, int data) {
        blockData.set(getIndex(x, y, z), (byte) data);
    }

    public int getFullBlock(int x, int y, int z) {
        return getFullBlock(getIndex(x, y, z));
    }

    public void setFullBlock(int x, int y, int z, int value) {
        this.setFullBlock(getIndex(x, y, z), (short) value);
    }

    public int getAndSetFullBlock(int x, int y, int z, int value) {
        return getAndSetFullBlock(getIndex(x, y, z), (short) value);
    }

    private int getAndSetFullBlock(int index, short value) {
        Preconditions.checkArgument(value < 0xfff, "Invalid full block");
        byte oldBlock = blockIds[index];
        byte oldData = blockData.get(index);
        byte newBlock = (byte) ((value & 0xff0) >> 4);
        byte newData = (byte) (value & 0xf);
        if (oldBlock != newBlock) {
            blockIds[index] = newBlock;
        }
        if (oldData != newData) {
            blockData.set(index, newData);
        }
        return ((oldBlock & 0xff) << 4) | oldData;
    }

    private int getFullBlock(int index) {
        byte block = blockIds[index];
        byte data = blockData.get(index);
        return ((block & 0xff) << 4) | data;
    }

    private void setFullBlock(int index, short value) {
        Preconditions.checkArgument(value < 0xfff, "Invalid full block");
        byte block = (byte) ((value & 0xff0) >> 4);
        byte data = (byte) (value & 0xf);

        blockIds[index] = block;
        blockData.set(index, data);
    }

    public byte[] getBlockIds() {
        return Arrays.copyOf(blockIds, blockIds.length);
    }

    public byte[] getBlockData() {
        return blockData.getData();
    }

    public void writeTo(BinaryStream stream, StaticVersion version) {
        writeTo(stream, version, null);
    }

    /**
     * 写出前按方块视图替换方块；视图为空时不替换。
     */
    public void writeTo(BinaryStream stream, StaticVersion version, @Nullable BlockView view) {
        GlobalBlockPaletteInterface palette = GlobalBlockPalette.getStaticBlockPalette(version);
        int airBlockRuntimeId = palette.getOrCreateRuntimeId0(Block.AIR, 0);
        PalettedSubChunkStorage storage = PalettedSubChunkStorage.ofBlock(airBlockRuntimeId);
        for (int i = 0; i < SECTION_SIZE; i++) {
            int id = blockIds[i] & 0xff;
            int meta = blockData.get(i);

            if (view != null) {
                int fullId = Block.getFullId(id, meta);
                int mapped = view.remap(fullId);
                if (mapped != fullId) {
                    try {
                        storage.set(i, palette.getOrCreateRuntimeId0(Block.getIdFromFullId(mapped), Block.getDamageFromFullId(mapped)));
                        continue;
                    } catch (NoSuchElementException e) {
                        // 视图目标在该协议版本中不存在，退回原方块
                    }
                }
            }

            int runtimeId;
            try {
                runtimeId = palette.getOrCreateRuntimeId0(id, meta);
            } catch (Exception e) {
                log.trace("Unmapped block {}:{} ({})", id, meta, version, e);
                runtimeId = airBlockRuntimeId;
            }
            storage.set(i, runtimeId);
        }
        storage.writeTo(stream);
    }

    public void writeTo(BinaryStream stream) {
        PalettedSubChunkStorage storage = PalettedSubChunkStorage.ofBlock();
        for (int i = 0; i < SECTION_SIZE; i++) {
            int id = blockIds[i] & 0xff;
            int meta = blockData.get(i);

            int runtimeId;
            try {
                runtimeId = GlobalBlockPalette.getOrCreateRuntimeIdGeneral(id, meta);
            } catch (Exception e) {
                log.trace("Unmapped block {}:{}", id, meta, e);
                runtimeId = 0;
            }
            storage.set(i, runtimeId);
        }
        storage.writeTo(stream);
    }

    /**
     * @return all air
     */
    public boolean writeToCache(BinaryStream stream) {
        return writeToCache(stream, Blocks::getBlockFullNameById);
    }

    /**
     * @return all air
     */
    public boolean writeToCache(BinaryStream stream, IntFunction<String> blockIdToName) {
        return writeToCache(stream, (BlockView) null);
    }

    /**
     * 写出客户端缓存格式前按方块视图替换方块；视图为空时不替换。
     * @return all air（按替换后的方块判断）
     */
    public boolean writeToCache(BinaryStream stream, @Nullable BlockView view) {
        PalettedSubChunkStorage storage = PalettedSubChunkStorage.ofBlock(Block.AIR);
        int airCount = 0;
        for (int i = 0; i < SECTION_SIZE; i++) {
            int blockId = blockIds[i] & 0xff;
            // 不替换时保持 Anvil 既有的缓存编码，视图只接受标准完整方块 ID
            int fullId = blockId << 4 | blockData.get(i);
            if (view != null) {
                fullId = view.remap(Block.getFullId(blockId, blockData.get(i)));
                blockId = Block.getIdFromFullId(fullId);
            }
            if (blockId == Block.AIR) {
                ++airCount;
            }
            storage.set(i, fullId);
        }
        storage.writeToCache(stream);
        return airCount == SECTION_SIZE;
    }

    public void writeToDisk(BinaryStream stream) {
        PalettedSubChunkStorage storage = PalettedSubChunkStorage.ofBlock(Block.AIR);
        for (int i = 0; i < SECTION_SIZE; i++) {
            storage.set(i, ((blockIds[i] & 0xff) << 4) | blockData.get(i));
        }
        storage.writeToDisk(stream);
    }

    public BlockStorage copy() {
        return new BlockStorage(blockIds.clone(), blockData.copy());
    }
}
