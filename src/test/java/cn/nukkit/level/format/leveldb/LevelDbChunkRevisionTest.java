package cn.nukkit.level.format.leveldb;

import cn.nukkit.block.Block;
import cn.nukkit.block.BlockID;
import cn.nukkit.level.ChunkView;
import cn.nukkit.level.format.generic.ChunkCachedData;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LevelDbChunkRevisionTest {
    @Test
    void unchangedWritesPreserveRevisionAndBothCacheKinds() {
        LevelDbChunk chunk = new LevelDbChunk(null, 0, 0);
        ChunkView view = section -> null;
        int water = Block.getFullId(BlockID.WATER, 1);
        assertTrue(chunk.setFullBlockId(1, 1, 64, 2, water));
        chunk.setChanged(false);
        long revision = chunk.getNetworkRevision();
        ChunkCachedData cached = new ChunkCachedData(0, new byte[0], new byte[0][], new boolean[0], null, null, revision);
        chunk.setCachedData(cached);
        chunk.cacheView(view, cached);

        assertFalse(chunk.setFullBlockId(1, 1, 64, 2, water));
        assertFalse(chunk.setBlock(1, 1, 64, 2, BlockID.WATER, 1));
        chunk.setBlockId(1, 1, 64, 2, BlockID.WATER);
        chunk.setBlockData(1, 1, 64, 2, 1);
        assertFalse(chunk.setFullBlockId(1, 1, 80, 2, Block.getFullId(BlockID.AIR)));
        assertEquals(revision, chunk.getNetworkRevision());
        assertFalse(chunk.hasChanged());
        assertSame(cached, chunk.getCachedData());
        assertSame(cached, chunk.getCachedData(view));

        chunk.setBlockData(1, 1, 64, 2, 2);
        assertEquals(Block.getFullId(BlockID.WATER, 2), chunk.getFullBlock(1, 1, 64, 2));
        assertNotEquals(revision, chunk.getNetworkRevision());
        assertTrue(chunk.hasChanged());
        assertNull(chunk.getCachedData());
        assertNull(chunk.getCachedData(view));
    }
}
