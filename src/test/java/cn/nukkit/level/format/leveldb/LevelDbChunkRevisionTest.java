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

    @Test
    void sectionTransferDoesNotRedirectChangesOrShareStorage() {
        LevelDbChunk source = new LevelDbChunk(null, 0, 0);
        LevelDbChunk target = new LevelDbChunk(null, 1, 0);
        source.setBlock(1, 1, 64, 2, BlockID.WATER, 1);
        assertTrue(target.setSection(4, source.getSection(4)));
        assertNotSame(source.getSection(4), target.getSection(4));
        assertTrue(target.isSubChunksDirty());
        assertTrue(target.getSection(4).isDirty());
        long sourceRevision = source.getNetworkRevision();
        long targetRevision = target.getNetworkRevision();
        source.setChanged(false);
        target.setChanged(false);
        source.setBlockData(1, 1, 64, 2, 2);
        assertTrue(source.hasChanged());
        assertFalse(target.hasChanged());
        assertNotEquals(sourceRevision, source.getNetworkRevision());
        assertEquals(targetRevision, target.getNetworkRevision());
        assertEquals(Block.getFullId(BlockID.WATER, 1), target.getFullBlock(1, 1, 64, 2));
        assertTrue(target.setSection(4, new LevelDbSubChunk(4)));
        assertTrue(target.isSectionEmpty(4));
        target.setSection(5, source.getSection(4).copy());
        assertEquals(5, target.getSection(5).getY());
    }

    @Test
    void replacingSectionOnCloneLeavesOriginalBorderAndRevisionAlone() {
        LevelDbChunk original = new LevelDbChunk(null, 0, 0);
        LevelDbChunk copy = (LevelDbChunk) original.clone();
        LevelDbChunk source = new LevelDbChunk(null, 1, 0);
        source.getSection(4).setBlock(0, 3, 0, 4, BlockID.BORDER_BLOCK, 0);
        long revision = original.getNetworkRevision();

        assertTrue(copy.setSection(4, source.getSection(4)));
        assertTrue(copy.hasBorder(3, 4));
        assertFalse(original.hasBorder(3, 4));
        assertEquals(revision, original.getNetworkRevision());
    }

    @Test
    void latePublicationCannotReviveAnOldRevision() {
        LevelDbChunk chunk = new LevelDbChunk(null, 0, 0);
        ChunkView view = section -> null;
        long before = chunk.getNetworkRevision();
        ChunkCachedData data = new ChunkCachedData(0, new byte[0], new byte[0][], new boolean[0], null, null, before);
        chunk.invalidateNetworkCache();
        chunk.setCachedData(data);
        chunk.cacheView(view, data, before);
        assertNull(chunk.getCachedData());
        assertNull(chunk.getCachedData(view));
        // 跨房间共享时数据携带来源房间版本，派生缓存必须按接收房间的版本判断。
        chunk.cacheView(view, data, chunk.getNetworkRevision());
        assertSame(data, chunk.getCachedData(view));
        chunk.invalidateNetworkCache();
        assertNull(chunk.getCachedData(view));
    }
}
