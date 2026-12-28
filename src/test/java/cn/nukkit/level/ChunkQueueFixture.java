package cn.nukkit.level;

import cn.nukkit.Player;
import it.unimi.dsi.fastutil.Pair;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.IntSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongSet;

public final class ChunkQueueFixture {
    private ChunkQueueFixture() {
    }

    public static Object create(Long2ObjectMap<Int2ObjectMap<Pair<Player, IntSet>>> chunks,
                                Long2ObjectMap<Int2ObjectMap<Pair<Player, IntSet>>> subChunks,
                                LongSet tasks) {
        return new Level.ChunkSendQueues(chunks, subChunks, tasks);
    }
}
