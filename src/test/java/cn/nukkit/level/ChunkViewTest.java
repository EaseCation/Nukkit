package cn.nukkit.level;

import cn.nukkit.level.format.generic.ChunkCachedData;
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
        chunk.setCachedData(third, original);
        assertNull(chunk.getCachedData(first));
        assertSame(two, chunk.getCachedData(second));
        assertSame(original, chunk.getCachedData());
        chunk.invalidateNetworkCache();
        assertNull(chunk.getCachedData());
        assertNull(chunk.getCachedData(second));
        assertNull(chunk.getCachedData(third));
    }

    private static ChunkCachedData data(LevelDbChunk chunk) {
        return new ChunkCachedData(0, new byte[0], new byte[0][], new boolean[0], null, null, chunk.getNetworkRevision());
    }
}
