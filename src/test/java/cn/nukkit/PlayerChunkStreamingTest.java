package cn.nukkit;

import cn.nukkit.block.Block;
import cn.nukkit.data.ServerConfiguration;
import cn.nukkit.entity.attribute.Attribute;
import cn.nukkit.item.Item;
import cn.nukkit.level.Dimension;
import cn.nukkit.level.GlobalBlockPaletteInterface.StaticVersion;
import cn.nukkit.level.Level;
import cn.nukkit.level.format.LevelProvider;
import cn.nukkit.level.format.generic.BaseFullChunk;
import cn.nukkit.level.format.generic.ChunkCachedData;
import cn.nukkit.level.format.generic.ChunkPacketCache;
import cn.nukkit.network.protocol.ChunkRadiusUpdatedPacket;
import cn.nukkit.network.protocol.DataPacket;
import cn.nukkit.network.protocol.LevelChunkPacket12060;
import cn.nukkit.plugin.PluginManager;
import it.unimi.dsi.fastutil.Pair;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.IntSet;
import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.util.Collections;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PlayerChunkStreamingTest {

    @BeforeAll
    static void initRegistries() {
        Block.init();
        Item.init();
        Attribute.init();
    }

    private static ProbePlayer createPlayer(Server server, Level level) {
        ProbePlayer player;
        try (MockedStatic<Server> global = mockStatic(Server.class)) {
            global.when(Server::getInstance).thenReturn(server);
            player = mock(ProbePlayer.class, withSettings().useConstructor().defaultAnswer(CALLS_REAL_METHODS));
        }
        player.prepare(server, level);
        doReturn(true).when(player).dataPacket(any(DataPacket.class));
        return player;
    }

    private static Server createServer(Level level, int serverViewDistance) {
        Server server = mock(Server.class);
        when(server.getConfiguration()).thenReturn(mock(ServerConfiguration.class));
        when(server.getDefaultLevel()).thenReturn(level);
        when(server.getViewDistance()).thenReturn(serverViewDistance);
        when(server.getPluginManager()).thenReturn(mock(PluginManager.class));
        when(level.getDimension()).thenReturn(Dimension.OVERWORLD);
        when(level.getChunkEntities(anyInt(), anyInt())).thenReturn(Collections.emptyMap());
        return server;
    }

    @Test
    void orderChunksUsesFloorChunkCenterForNegativeCoordinates() {
        Level level = mock(Level.class);
        Server server = createServer(level, 8);
        ProbePlayer player = createPlayer(server, level);
        player.x = -0.5;
        player.z = -0.5;
        player.chunkRadius = 1;

        assertTrue(player.orderChunks());

        assertTrue(player.loadQueue.containsKey(Level.chunkHash(-1, -1)));
        assertTrue(player.loadQueue.containsKey(Level.chunkHash(-2, -1)),
                "Negative coordinate -0.5 belongs to chunk -1, so (-2, -1) is at distance 1");
        assertFalse(player.loadQueue.containsKey(Level.chunkHash(1, -1)),
                "Chunk (1, -1) is at distance 2 from (-1, -1) and must not be queued");
    }

    @Test
    void orderChunksAppliesUnloadHysteresisWithoutExpandingLoadRadius() {
        Level level = mock(Level.class);
        Server server = createServer(level, 8);
        ProbePlayer player = createPlayer(server, level);
        player.x = 0.5;
        player.z = 0.5;
        player.chunkRadius = 4;
        player.hysteresis = 2; // unloadRadius = 6

        long keptInBuffer = Level.chunkHash(5, 0);
        long evictedBeyondBuffer = Level.chunkHash(7, 0);
        player.usedChunks.put(keptInBuffer, true);
        player.usedChunks.put(evictedBeyondBuffer, true);

        assertTrue(player.orderChunks());

        assertTrue(player.usedChunks.containsKey(keptInBuffer),
                "Loaded chunk within radius + hysteresis must be retained");
        assertFalse(player.usedChunks.containsKey(evictedBeyondBuffer),
                "Loaded chunk beyond radius + hysteresis must be unloaded");
        assertFalse(player.loadQueue.containsKey(Level.chunkHash(0, 5)),
                "Unloaded chunk in hysteresis ring must NOT be added to loadQueue");
    }

    @Test
    void orderChunksDeduplicatesInFlightChunksAndFailureUnblocksRetry() throws Exception {
        Level level = mock(Level.class, CALLS_REAL_METHODS);
        LevelProvider provider = mock(LevelProvider.class);
        Long2ObjectMap<Int2ObjectMap<Pair<Player, IntSet>>> chunkSendQueue = new Long2ObjectOpenHashMap<>();
        Long2ObjectMap<Int2ObjectMap<Pair<Player, IntSet>>> subChunkSendQueue = new Long2ObjectOpenHashMap<>();
        LongSet chunkSendTasks = new LongOpenHashSet();
        setField(level, "provider", provider);
        setField(level, "chunkSendQueue", chunkSendQueue);
        setField(level, "subChunkSendQueue", subChunkSendQueue);
        setField(level, "chunkSendTasks", chunkSendTasks);
        doReturn(Dimension.OVERWORLD).when(level).getDimension();
        doReturn(Collections.emptyMap()).when(level).getChunkEntities(anyInt(), anyInt());

        Server server = createServer(level, 8);
        ProbePlayer player = createPlayer(server, level);
        player.x = 0.5;
        player.z = 0.5;
        player.chunkRadius = 2;
        doReturn(11).when(player).getLoaderId();

        long inFlight = Level.chunkHash(1, 0);
        player.usedChunks.put(inFlight, false);
        level.requestChunk(1, 0, player, 0);
        chunkSendTasks.add(inFlight);

        assertTrue(player.orderChunks());
        assertFalse(player.loadQueue.containsKey(inFlight),
                "In-flight chunk (usedChunks value == false) must not be re-queued on chunk crossing");

        // Failure settles the in-flight request and removes the pending entry from usedChunks.
        level.chunkRequestFailureCallback(1, 0);
        assertFalse(player.usedChunks.containsKey(inFlight),
                "Failed chunk request must remove pending false entry from usedChunks");

        assertTrue(player.orderChunks());
        assertTrue(player.loadQueue.containsKey(inFlight),
                "After failure cleanup, next orderChunks must re-queue the chunk for retry");
    }

    @Test
    void setViewDistanceHonorsMaxChunkRadiusOverrideAndTriggersChunkOrder() {
        Level level = mock(Level.class);
        Server server = createServer(level, 5);
        ProbePlayer player = createPlayer(server, level);
        player.viewDistance = 16;
        player.chunkRadius = 5;
        player.maxRadiusOverride = 14;
        player.nextChunkOrderRun = 200;

        assertTrue(player.setViewDistance(14));
        assertEquals(14, player.getViewDistance());
        assertEquals(0, player.nextChunkOrderRun, "Changing view distance must trigger requestChunkOrder");

        ArgumentCaptor<DataPacket> captor = ArgumentCaptor.forClass(DataPacket.class);
        verify(player).dataPacket(captor.capture());
        assertInstanceOf(ChunkRadiusUpdatedPacket.class, captor.getValue());
        assertEquals(14, ((ChunkRadiusUpdatedPacket) captor.getValue()).radius);

        // Requesting above stage override must clamp to 14 rather than increasing to 20 or dropping to server=5.
        assertFalse(player.setViewDistance(20));
        assertEquals(14, player.getViewDistance());
    }

    @Test
    void requestChunkFastPathDeliversCachedChunkImmediatelyWhenCacheChunksEnabled() throws Exception {
        Level level = mock(Level.class, CALLS_REAL_METHODS);
        Long2ObjectMap<Int2ObjectMap<Pair<Player, IntSet>>> chunkSendQueue = new Long2ObjectOpenHashMap<>();
        Long2ObjectMap<Int2ObjectMap<Pair<Player, IntSet>>> subChunkSendQueue = new Long2ObjectOpenHashMap<>();
        LongSet chunkSendTasks = new LongOpenHashSet();
        setField(level, "chunkSendQueue", chunkSendQueue);
        setField(level, "subChunkSendQueue", subChunkSendQueue);
        setField(level, "chunkSendTasks", chunkSendTasks);

        BaseFullChunk chunk = mock(BaseFullChunk.class);
        LevelChunkPacket12060 cachedPacket = new LevelChunkPacket12060();
        cachedPacket.chunkX = 3;
        cachedPacket.chunkZ = 4;
        ChunkPacketCache packetCache = new ChunkPacketCache(
                Collections.emptyMap(),
                Map.of(StaticVersion.V1_21_40, cachedPacket),
                null,
                null,
                null,
                Collections.emptyMap(),
                Collections.emptyMap(),
                Collections.singleton(StaticVersion.V1_21_40)
        );
        ChunkCachedData cachedData = new ChunkCachedData(8, new byte[0], new byte[0][], new boolean[0], null, packetCache, 1L);
        when(chunk.getCachedData()).thenReturn(cachedData);
        doReturn(chunk).when(level).getChunk(3, 4, false);

        Player player = mock(Player.class);
        player.usedChunks = new Long2BooleanOpenHashMap();
        player.usedChunks.put(Level.chunkHash(3, 4), false);
        when(player.getLoaderId()).thenReturn(9);
        when(player.isConnected()).thenReturn(true);
        when(player.isMainThreadInputEnabled()).thenReturn(false);
        when(player.getBlockVersion()).thenReturn(StaticVersion.V1_21_40);
        when(player.isSubChunkRequestAvailable()).thenReturn(false);
        when(player.getProtocol()).thenReturn(748);

        // Cache disabled -> falls back to queue.
        level.setCacheChunks(false);
        level.requestChunk(3, 4, player, 0);
        verify(player, never()).sendChunk(anyInt(), anyInt(), anyInt(), anyInt(), any(), any(DataPacket.class));
        assertTrue(chunkSendQueue.containsKey(Level.chunkHash(3, 4)));

        // Cache enabled -> delivers immediately without touching queue.
        chunkSendQueue.clear();
        level.setCacheChunks(true);
        level.requestChunk(3, 4, player, 0);
        verify(player, times(1)).sendChunk(0, 3, 4, 8, cachedData, cachedPacket);
        assertTrue(chunkSendQueue.isEmpty(), "Fast-path cache hit must not enqueue into chunkSendQueue");
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Class<?> type = target.getClass();
        while (type != null) {
            try {
                Field f = type.getDeclaredField(name);
                f.setAccessible(true);
                f.set(target, value);
                return;
            } catch (NoSuchFieldException ignored) {
                type = type.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static class ProbePlayer extends Player {
        int hysteresis;
        int maxRadiusOverride = -1;

        private ProbePlayer() {
            super(null, 0L, InetSocketAddress.createUnresolved("localhost", 0));
        }

        private void prepare(Server server, Level level) {
            this.server = server;
            this.level = level;
            this.connected = true;
            this.spawned = true;
            this.usedChunks = new Long2BooleanOpenHashMap();
            this.loadQueue = new Long2IntOpenHashMap();
        }

        @Override
        public int getChunkUnloadHysteresis() {
            return hysteresis;
        }

        @Override
        public int getMaxChunkRadiusOverride() {
            return maxRadiusOverride;
        }
    }
}
