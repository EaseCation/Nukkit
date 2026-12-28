package cn.nukkit.level;

import cn.nukkit.block.Block;
import cn.nukkit.level.format.generic.ChunkCachedData;
import cn.nukkit.level.format.generic.ChunkViewCache;
import cn.nukkit.level.util.PalettedSubChunkStorage;
import cn.nukkit.level.format.leveldb.LevelDbChunk;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ChunkViewTest {
    private record Mapping(int source, int target) implements BlockView {
        @Override
        public int remap(int fullId) {
            return fullId == source ? target : fullId;
        }

        @Override
        public String getName() {
            return "test";
        }
    }

    @Test
    void updatesRespectSectionBoundariesAndLayers() {
        BlockView palette = new Mapping(7, 9);
        ChunkView view = section -> section == -1 ? palette : null;
        assertEquals(9, view.remapUpdate(0, -16, 0, 0, 7));
        assertEquals(9, view.remapUpdate(0, -1, 0, 1, 7));
        assertEquals(7, view.remapUpdate(0, -17, 0, 0, 7));
        assertEquals(7, view.remapUpdate(0, 0, 0, 1, 7));
        assertEquals(4, view.remapUpdate(0, -1, 0, 0, 4));
    }

    @Test
    void derivedCacheUsesIdentityAndEvictsOnlyDerivedData() {
        LevelDbChunk chunk = new LevelDbChunk(null, 1, -2);
        ChunkView first = new Mapping(1, 2);
        ChunkView second = new Mapping(1, 2);
        ChunkView third = new Mapping(2, 3);
        ChunkCachedData original = data(chunk);
        ChunkCachedData one = data(chunk);
        ChunkCachedData two = data(chunk);
        chunk.setCachedData(original);
        chunk.setCachedData(first, one);
        assertSame(one, chunk.getCachedData(first));
        assertNull(chunk.getCachedData(second));
        chunk.setCachedData(second, two);
        assertEquals(ChunkViewCache.Result.BYPASSED, chunk.cacheView(third, original));
        assertSame(two, chunk.getCachedData(second));
        assertEquals(ChunkViewCache.Result.REPLACED, chunk.cacheView(third, original));
        assertNull(chunk.getCachedData(first));
        assertSame(two, chunk.getCachedData(second));
        assertSame(original, chunk.getCachedData());
        chunk.invalidateNetworkCache();
        assertNull(chunk.getCachedData());
        assertNull(chunk.getCachedData(second));
        assertNull(chunk.getCachedData(third));
    }

    @Test
    void cloneDoesNotShareCacheOrEvictionState() {
        LevelDbChunk chunk = new LevelDbChunk(null, 1, -2);
        ChunkView view = new Mapping(1, 2);
        ChunkCachedData original = data(chunk);
        chunk.setCachedData(original);
        chunk.setCachedData(view, original);
        LevelDbChunk copy = (LevelDbChunk) chunk.clone();
        assertSame(original, copy.getCachedData());
        assertNull(copy.getCachedData(view));
        copy.setCachedData(view, data(copy));
        copy.clearCachedData(view);
        assertSame(original, chunk.getCachedData(view));
    }

    @Test
    void cyclicAccessRetainsTwoActiveViews() {
        LevelDbChunk chunk = new LevelDbChunk(null, 1, -2);
        ChunkView[] views = {new Mapping(1, 2), new Mapping(1, 3), new Mapping(1, 4)};
        int hits = 0;
        for (int i = 0; i < 300; i++) {
            ChunkView view = views[i % views.length];
            if (chunk.getCachedData(view) != null) {
                hits++;
            } else {
                chunk.setCachedData(view, data(chunk));
            }
        }
        assertEquals(198, hits);
    }

    @Test
    void mappedAirIgnoresUnusedPaletteEntriesAndKeepsSourceIntact() {
        int air = Block.getFullId(Block.AIR, 0);
        int stone = Block.getFullId(Block.STONE, 0);
        int gold = Block.getFullId(Block.GOLD_BLOCK, 0);
        PalettedSubChunkStorage storage = PalettedSubChunkStorage.ofBlock(air);
        BlockView view = new Mapping(gold, air);
        storage.set(1, gold);
        assertTrue(storage.isEmptyForView(view));
        storage.set(2, stone);
        assertFalse(storage.isEmptyForView(view));
        storage.set(2, air);
        assertTrue(storage.isEmptyForView(view));
        assertEquals(gold, storage.get(1));
    }

    @Test
    void unchangedPaletteCanSkipEncoding() {
        PalettedSubChunkStorage storage = PalettedSubChunkStorage.ofBlock(0);
        BlockView view = new Mapping(7, 9);
        assertTrue(storage.isUnchangedBy(view));
        storage.set(2, 7);
        assertFalse(storage.isUnchangedBy(view));
    }

    private static ChunkCachedData data(LevelDbChunk chunk) {
        return new ChunkCachedData(0, new byte[0], new byte[0][], new boolean[0], null, null, chunk.getNetworkRevision());
    }
}
