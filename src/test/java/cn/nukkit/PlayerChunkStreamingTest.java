package cn.nukkit;

import cn.nukkit.block.Block;
import cn.nukkit.data.ServerConfiguration;
import cn.nukkit.entity.attribute.Attribute;
import cn.nukkit.item.Item;
import cn.nukkit.event.level.ChunkPopulateEvent;
import cn.nukkit.event.player.PlayerChunkRequestEvent;
import cn.nukkit.lang.BaseLang;
import cn.nukkit.lang.TranslationContainer;
import cn.nukkit.level.ChunkLoader;
import cn.nukkit.level.Dimension;
import cn.nukkit.level.GlobalBlockPaletteInterface.StaticVersion;
import cn.nukkit.level.Level;
import cn.nukkit.level.format.LevelProvider;
import cn.nukkit.level.format.generic.BaseFullChunk;
import cn.nukkit.level.format.generic.ChunkCachedData;
import cn.nukkit.level.format.generic.ChunkPacketCache;
import cn.nukkit.math.Vector3;
import cn.nukkit.network.SourceInterface;
import cn.nukkit.network.protocol.ChunkRadiusUpdatedPacket;
import cn.nukkit.network.protocol.DataPacket;
import cn.nukkit.network.protocol.LevelChunkPacket12060;
import cn.nukkit.plugin.PluginManager;
import it.unimi.dsi.fastutil.Pair;
import it.unimi.dsi.fastutil.ints.Int2IntMap;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntSet;
import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntMap;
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
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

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

    private static Level createLevelWithRealLoaderRegistry(Server server, LevelProvider provider,
                                                           Long2ObjectMap<Int2ObjectMap<Pair<Player, IntSet>>> chunkSendQueue,
                                                           Long2ObjectMap<Int2ObjectMap<Pair<Player, IntSet>>> subChunkSendQueue,
                                                           LongSet chunkSendTasks,
                                                           Int2ObjectMap<ChunkLoader> loaders,
                                                           Int2IntMap loaderCounter) throws Exception {
        Level level = mock(Level.class, CALLS_REAL_METHODS);
        setField(level, "server", server);
        setField(level, "provider", provider);
        setField(level, "loaders", loaders);
        setField(level, "loaderCounter", loaderCounter);
        setField(level, "chunkLoaders", new Long2ObjectOpenHashMap<Int2ObjectMap<ChunkLoader>>());
        setField(level, "playerLoaders", new Long2ObjectOpenHashMap<Int2ObjectMap<Player>>());
        setField(level, "unloadQueue", new Long2IntOpenHashMap());
        setField(level, "chunkTickList", new Long2IntOpenHashMap());
        setField(level, "players", new Long2ObjectOpenHashMap<Player>());
        setField(level, "entities", new Long2ObjectOpenHashMap<>());
        setField(level, "updateEntities", new Long2ObjectOpenHashMap<>());
        setField(level, "chunkSendQueue", chunkSendQueue);
        setField(level, "subChunkSendQueue", subChunkSendQueue);
        setField(level, "chunkSendTasks", chunkSendTasks);
        doReturn(Dimension.OVERWORLD).when(level).getDimension();
        doReturn(Collections.emptyMap()).when(level).getChunkEntities(anyInt(), anyInt());
        doNothing().when(level).checkSleep();
        doNothing().when(level).onPlayerRemove(any(Player.class));
        return level;
    }

    @Test
    void orderChunksDeduplicatesInFlightChunksAndFailureUnblocksRetry() throws Exception {
        LevelProvider provider = mock(LevelProvider.class);
        when(provider.getSpawn()).thenReturn(new Vector3(1000, 64, 1000));
        Long2ObjectMap<Int2ObjectMap<Pair<Player, IntSet>>> chunkSendQueue = new Long2ObjectOpenHashMap<>();
        Long2ObjectMap<Int2ObjectMap<Pair<Player, IntSet>>> subChunkSendQueue = new Long2ObjectOpenHashMap<>();
        LongSet chunkSendTasks = new LongOpenHashSet();
        Int2ObjectMap<ChunkLoader> loaders = new Int2ObjectOpenHashMap<>();
        Int2IntMap loaderCounter = new Int2IntOpenHashMap();
        Server server = mock(Server.class);
        Level level = createLevelWithRealLoaderRegistry(server, provider, chunkSendQueue, subChunkSendQueue, chunkSendTasks, loaders, loaderCounter);
        when(server.getConfiguration()).thenReturn(mock(ServerConfiguration.class));
        when(server.getDefaultLevel()).thenReturn(level);
        when(server.getViewDistance()).thenReturn(8);
        when(server.getPluginManager()).thenReturn(mock(PluginManager.class));

        ProbePlayer player = createPlayer(server, level);
        player.x = 0.5;
        player.z = 0.5;
        player.chunkRadius = 2;
        doReturn(11).when(player).getLoaderId();

        long inFlight = Level.chunkHash(1, 0);
        player.usedChunks.put(inFlight, false);
        level.registerChunkLoader(player, 1, 0, false);
        level.requestChunk(1, 0, player, 0);
        chunkSendTasks.add(inFlight);

        assertTrue(level.isChunkInUse(1, 0));
        assertTrue(player.orderChunks());
        assertFalse(player.loadQueue.containsKey(inFlight),
                "In-flight chunk (usedChunks value == false) must not be re-queued on chunk crossing");

        // Failure settles the in-flight request, removes usedChunks, and unregisters the chunk loader.
        level.chunkRequestFailureCallback(1, 0);
        assertFalse(player.usedChunks.containsKey(inFlight),
                "Failed chunk request must remove pending false entry from usedChunks");
        assertFalse(level.isChunkInUse(1, 0),
                "Failed chunk request must unregister chunk loader so chunk can unload");
        assertEquals(0, level.getChunkLoaders(1, 0).length);
        assertTrue(level.getChunkPlayers(1, 0).isEmpty());
        assertTrue(loaders.isEmpty());
        assertTrue(loaderCounter.isEmpty());

        // Repeat unregister is idempotent and safe.
        level.unregisterChunkLoader(player, 1, 0);
        assertFalse(level.isChunkInUse(1, 0));

        assertTrue(player.orderChunks());
        assertTrue(player.loadQueue.containsKey(inFlight),
                "After failure cleanup, next orderChunks must re-queue the chunk for retry");
    }

    @Test
    void sendQueuedChunkCancelledEventUnregistersLoaderAndLeavesNoLeakAfterSwitchLevel() throws Exception {
        Long2ObjectMap<Int2ObjectMap<Pair<Player, IntSet>>> chunkSendQueue = new Long2ObjectOpenHashMap<>();
        Long2ObjectMap<Int2ObjectMap<Pair<Player, IntSet>>> subChunkSendQueue = new Long2ObjectOpenHashMap<>();
        LongSet chunkSendTasks = new LongOpenHashSet();
        Int2ObjectMap<ChunkLoader> loaders = new Int2ObjectOpenHashMap<>();
        Int2IntMap loaderCounter = new Int2IntOpenHashMap();
        Server server = mock(Server.class);
        PluginManager plugins = mock(PluginManager.class);
        Level level = createLevelWithRealLoaderRegistry(server, null, chunkSendQueue, subChunkSendQueue, chunkSendTasks, loaders, loaderCounter);
        when(server.getConfiguration()).thenReturn(mock(ServerConfiguration.class));
        when(server.getDefaultLevel()).thenReturn(level);
        when(server.getViewDistance()).thenReturn(8);
        when(server.getPluginManager()).thenReturn(plugins);
        doReturn(true).when(level).populateChunk(2, 3);
        doAnswer(call -> {
            ((PlayerChunkRequestEvent) call.getArgument(0)).setCancelled(true);
            return null;
        }).when(plugins).callEvent(any(PlayerChunkRequestEvent.class));

        ProbePlayer player = createPlayer(server, level);
        doReturn(17).when(player).getLoaderId();
        doNothing().when(player).despawnFromAll();
        doReturn(true).when(player).onLevelSwitch(any(), any());

        // Keep one normally loaded chunk alongside the cancelled request to verify switchLevel cleanup too.
        long kept = Level.chunkHash(0, 0);
        long cancelled = Level.chunkHash(2, 3);
        player.usedChunks.put(kept, true);
        level.registerChunkLoader(player, 0, 0, false);
        player.loadQueue.put(cancelled, 13);

        assertFalse(player.sendQueuedChunk());
        verify(level, times(1)).registerChunkLoader(player, 2, 3, false);
        verify(level, times(1)).unregisterChunkLoader(player, 2, 3);
        assertFalse(player.usedChunks.containsKey(cancelled));
        assertFalse(player.loadQueue.containsKey(cancelled));
        assertFalse(level.isChunkInUse(2, 3),
                "Cancelled PlayerChunkRequestEvent must immediately unregister chunk loader");
        assertEquals(0, level.getChunkLoaders(2, 3).length);
        assertTrue(level.getChunkPlayers(2, 3).isEmpty());
        verify(level, never()).requestChunk(eq(2), eq(3), any(), anyInt());

        Level targetLevel = mock(Level.class);
        assertTrue(player.switchLevel(targetLevel));
        assertFalse(level.isChunkInUse(0, 0));
        assertFalse(level.isChunkInUse(2, 3));
        assertTrue(loaders.isEmpty(), "switchLevel must leave zero player loader references in old level");
        assertTrue(loaderCounter.isEmpty());
    }

    @Test
    void sendQueuedChunkPopulateFalseUnregistersLoaderAndLeavesNoLeakAfterClose() throws Exception {
        Long2ObjectMap<Int2ObjectMap<Pair<Player, IntSet>>> chunkSendQueue = new Long2ObjectOpenHashMap<>();
        Long2ObjectMap<Int2ObjectMap<Pair<Player, IntSet>>> subChunkSendQueue = new Long2ObjectOpenHashMap<>();
        LongSet chunkSendTasks = new LongOpenHashSet();
        Int2ObjectMap<ChunkLoader> loaders = new Int2ObjectOpenHashMap<>();
        Int2IntMap loaderCounter = new Int2IntOpenHashMap();
        Server server = mock(Server.class);
        Level level = createLevelWithRealLoaderRegistry(server, null, chunkSendQueue, subChunkSendQueue, chunkSendTasks, loaders, loaderCounter);
        when(server.getConfiguration()).thenReturn(mock(ServerConfiguration.class));
        when(server.getDefaultLevel()).thenReturn(level);
        when(server.getViewDistance()).thenReturn(8);
        when(server.getPluginManager()).thenReturn(mock(PluginManager.class));
        when(server.getLanguage()).thenReturn(mock(BaseLang.class));
        when(server.getOnlinePlayerList()).thenReturn(new Player[0]);
        doReturn(false).when(level).populateChunk(4, -2);

        ProbePlayer player = createPlayer(server, level);
        doReturn(19).when(player).getLoaderId();
        doNothing().when(player).despawnFromAll();
        setField(player, "interfaz", mock(SourceInterface.class));

        long kept = Level.chunkHash(0, 0);
        long unpopulated = Level.chunkHash(4, -2);
        player.usedChunks.put(kept, true);
        level.registerChunkLoader(player, 0, 0, false);
        player.loadQueue.put(unpopulated, 20);

        assertFalse(player.sendQueuedChunk());
        verify(level, times(1)).registerChunkLoader(player, 4, -2, false);
        verify(level, times(1)).populateChunk(4, -2);
        verify(level, times(1)).unregisterChunkLoader(player, 4, -2);
        assertFalse(player.usedChunks.containsKey(unpopulated));
        assertTrue(player.loadQueue.containsKey(unpopulated),
                "Unpopulated chunk must remain queued for retry on subsequent ticks");
        assertFalse(level.isChunkInUse(4, -2),
                "populateChunk returning false must unregister chunk loader");
        assertEquals(0, level.getChunkLoaders(4, -2).length);
        assertTrue(level.getChunkPlayers(4, -2).isEmpty());

        try (MockedStatic<Server> global = mockStatic(Server.class)) {
            global.when(Server::getInstance).thenReturn(server);
            player.close(new TranslationContainer(""), "", false);
        }
        assertFalse(level.isChunkInUse(0, 0));
        assertFalse(level.isChunkInUse(4, -2));
        assertTrue(loaders.isEmpty(), "Player.close must leave zero loader references in level");
        assertTrue(loaderCounter.isEmpty());
    }

    @Test
    void failChunkRequestUnregistersOnlyPendingPlayersAndLeavesNoLeakAfterClose() throws Exception {
        Long2ObjectMap<Int2ObjectMap<Pair<Player, IntSet>>> chunkSendQueue = new Long2ObjectOpenHashMap<>();
        Long2ObjectMap<Int2ObjectMap<Pair<Player, IntSet>>> subChunkSendQueue = new Long2ObjectOpenHashMap<>();
        LongSet chunkSendTasks = new LongOpenHashSet();
        Int2ObjectMap<ChunkLoader> loaders = new Int2ObjectOpenHashMap<>();
        Int2IntMap loaderCounter = new Int2IntOpenHashMap();
        Server server = mock(Server.class);
        Level level = createLevelWithRealLoaderRegistry(server, null, chunkSendQueue, subChunkSendQueue, chunkSendTasks, loaders, loaderCounter);
        when(server.getConfiguration()).thenReturn(mock(ServerConfiguration.class));
        when(server.getDefaultLevel()).thenReturn(level);
        when(server.getViewDistance()).thenReturn(8);
        when(server.getPluginManager()).thenReturn(mock(PluginManager.class));
        when(server.getLanguage()).thenReturn(mock(BaseLang.class));
        when(server.getOnlinePlayerList()).thenReturn(new Player[0]);
        doReturn(true).when(level).populateChunk(5, 6);

        ProbePlayer pendingPlayer = createPlayer(server, level);
        doReturn(21).when(pendingPlayer).getLoaderId();
        doNothing().when(pendingPlayer).despawnFromAll();
        setField(pendingPlayer, "interfaz", mock(SourceInterface.class));

        ProbePlayer loadedPlayer = createPlayer(server, level);
        doReturn(22).when(loadedPlayer).getLoaderId();
        doNothing().when(loadedPlayer).despawnFromAll();
        setField(loadedPlayer, "interfaz", mock(SourceInterface.class));

        long index = Level.chunkHash(5, 6);
        loadedPlayer.usedChunks.put(index, true);
        level.registerChunkLoader(loadedPlayer, 5, 6, false);

        pendingPlayer.loadQueue.put(index, 1);
        assertTrue(pendingPlayer.sendQueuedChunk());
        assertTrue(chunkSendQueue.containsKey(index));
        assertEquals(2, level.getChunkLoaders(5, 6).length);
        assertEquals(2, level.getChunkPlayers(5, 6).size());

        chunkSendTasks.add(index);
        level.chunkRequestFailureCallback(5, 6);

        assertFalse(pendingPlayer.usedChunks.containsKey(index));
        assertTrue(loadedPlayer.usedChunks.get(index));
        assertTrue(level.isChunkInUse(5, 6), "Chunk must stay in use while another player still holds it");
        assertEquals(1, level.getChunkLoaders(5, 6).length);
        assertFalse(level.getChunkPlayers(5, 6).containsKey(21));
        assertTrue(level.getChunkPlayers(5, 6).containsKey(22));
        assertFalse(loaders.containsKey(21));
        assertFalse(loaderCounter.containsKey(21));

        try (MockedStatic<Server> global = mockStatic(Server.class)) {
            global.when(Server::getInstance).thenReturn(server);
            pendingPlayer.close(new TranslationContainer(""), "", false);
            loadedPlayer.close(new TranslationContainer(""), "", false);
        }
        assertFalse(level.isChunkInUse(5, 6));
        assertTrue(loaders.isEmpty());
        assertTrue(loaderCounter.isEmpty());
    }

    @Test
    void processChunkRequestFailureOnNullTaskAndRuntimeExceptionCleansUpAndAllowsRetry() throws Exception {
        for (boolean throwOnStart : new boolean[]{false, true}) {
            LevelProvider provider = mock(LevelProvider.class);
            when(provider.getSpawn()).thenReturn(new Vector3(1000, 64, 1000));
            if (throwOnStart) {
                when(provider.requestChunkTask(1, 0)).thenThrow(new RuntimeException("serialization boom"));
            } else {
                when(provider.requestChunkTask(1, 0)).thenReturn(null);
            }

            Long2ObjectMap<Int2ObjectMap<Pair<Player, IntSet>>> chunkSendQueue = new Long2ObjectOpenHashMap<>();
            Long2ObjectMap<Int2ObjectMap<Pair<Player, IntSet>>> subChunkSendQueue = new Long2ObjectOpenHashMap<>();
            LongSet chunkSendTasks = new LongOpenHashSet();
            Int2ObjectMap<ChunkLoader> loaders = new Int2ObjectOpenHashMap<>();
            Int2IntMap loaderCounter = new Int2IntOpenHashMap();
            Server server = mock(Server.class);
            Level level = createLevelWithRealLoaderRegistry(server, provider, chunkSendQueue, subChunkSendQueue, chunkSendTasks, loaders, loaderCounter);
            when(server.getConfiguration()).thenReturn(mock(ServerConfiguration.class));
            when(server.getDefaultLevel()).thenReturn(level);
            when(server.getViewDistance()).thenReturn(8);
            when(server.getPluginManager()).thenReturn(mock(PluginManager.class));
            doReturn(true).when(level).populateChunk(1, 0);
            doReturn(null).when(level).getChunk(1, 0);

            ProbePlayer player = createPlayer(server, level);
            player.x = 0.5;
            player.z = 0.5;
            player.chunkRadius = 2;
            doReturn(throwOnStart ? 24 : 23).when(player).getLoaderId();

            long target = Level.chunkHash(1, 0);
            player.loadQueue.put(target, 1);
            assertTrue(player.sendQueuedChunk());
            assertTrue(player.usedChunks.containsKey(target));
            assertFalse(player.usedChunks.get(target));
            assertTrue(level.isChunkInUse(1, 0));
            assertTrue(chunkSendQueue.containsKey(target));

            Method processChunkRequest = Level.class.getDeclaredMethod("processChunkRequest");
            processChunkRequest.setAccessible(true);
            processChunkRequest.invoke(level);

            assertTrue(chunkSendQueue.isEmpty(), "Failed startup must remove entry from chunkSendQueue");
            assertTrue(chunkSendTasks.isEmpty(), "Failed startup must clear chunkSendTasks");
            assertFalse(player.usedChunks.containsKey(target),
                    "Failed startup via processChunkRequest must clear pending usedChunks entry (throwOnStart=" + throwOnStart + ")");
            assertFalse(level.isChunkInUse(1, 0),
                    "Failed startup via processChunkRequest must unregister chunk loader (throwOnStart=" + throwOnStart + ")");
            assertEquals(0, level.getChunkLoaders(1, 0).length);
            assertTrue(level.getChunkPlayers(1, 0).isEmpty());
            assertTrue(loaders.isEmpty());
            assertTrue(loaderCounter.isEmpty());

            assertTrue(player.orderChunks());
            assertTrue(player.loadQueue.containsKey(target),
                    "After processChunkRequest startup failure, next orderChunks must re-queue chunk for retry");
        }
    }

    @Test
    void cancelledEventSwitchingLevelInsideCallbackPreservesTargetLevelStateAndCleansOldLevel() throws Exception {
        Long2ObjectMap<Int2ObjectMap<Pair<Player, IntSet>>> oldQueue = new Long2ObjectOpenHashMap<>();
        Long2ObjectMap<Int2ObjectMap<Pair<Player, IntSet>>> oldSubQueue = new Long2ObjectOpenHashMap<>();
        LongSet oldTasks = new LongOpenHashSet();
        Int2ObjectMap<ChunkLoader> oldLoaders = new Int2ObjectOpenHashMap<>();
        Int2IntMap oldLoaderCounter = new Int2IntOpenHashMap();

        Long2ObjectMap<Int2ObjectMap<Pair<Player, IntSet>>> newQueue = new Long2ObjectOpenHashMap<>();
        Long2ObjectMap<Int2ObjectMap<Pair<Player, IntSet>>> newSubQueue = new Long2ObjectOpenHashMap<>();
        LongSet newTasks = new LongOpenHashSet();
        Int2ObjectMap<ChunkLoader> newLoaders = new Int2ObjectOpenHashMap<>();
        Int2IntMap newLoaderCounter = new Int2IntOpenHashMap();

        Server server = mock(Server.class);
        PluginManager plugins = mock(PluginManager.class);
        Level oldLevel = createLevelWithRealLoaderRegistry(server, null, oldQueue, oldSubQueue, oldTasks, oldLoaders, oldLoaderCounter);
        Level targetLevel = createLevelWithRealLoaderRegistry(server, null, newQueue, newSubQueue, newTasks, newLoaders, newLoaderCounter);
        when(server.getConfiguration()).thenReturn(mock(ServerConfiguration.class));
        when(server.getDefaultLevel()).thenReturn(oldLevel);
        when(server.getViewDistance()).thenReturn(8);
        when(server.getPluginManager()).thenReturn(plugins);
        doReturn(true).when(oldLevel).populateChunk(2, 3);
        doNothing().when(targetLevel).addEntity(any());
        doNothing().when(targetLevel).onPlayerAdd(any());

        ProbePlayer player = createPlayer(server, oldLevel);
        doReturn(25).when(player).getLoaderId();
        doNothing().when(player).despawnFromAll();
        doReturn(true).when(player).onLevelSwitch(any(), any());

        long index = Level.chunkHash(2, 3);
        doAnswer(call -> {
            PlayerChunkRequestEvent ev = call.getArgument(0);
            ev.setCancelled(true);
            assertTrue(player.switchLevel(targetLevel));
            // Simulate target level immediately tracking the same coordinates.
            player.usedChunks.put(index, true);
            targetLevel.registerChunkLoader(player, 2, 3, false);
            return null;
        }).when(plugins).callEvent(any(PlayerChunkRequestEvent.class));

        player.loadQueue.put(index, 13);
        assertFalse(player.sendQueuedChunk());

        assertFalse(oldLevel.isChunkInUse(2, 3), "Old level must have zero remaining loader after in-callback switchLevel");
        assertTrue(oldLoaders.isEmpty());
        assertTrue(oldLoaderCounter.isEmpty());

        assertTrue(player.usedChunks.get(index), "Target level usedChunks must not be wiped by old level cancellation rollback");
        assertTrue(targetLevel.isChunkInUse(2, 3), "Target level chunk loader must not be unregistered by old level rollback");
    }

    @Test
    void voidPopulateChunkFastPathFiresPopulateEventAndLoaderCallbackExactlyOnce() throws Exception {
        Long2ObjectMap<Int2ObjectMap<Pair<Player, IntSet>>> chunkSendQueue = new Long2ObjectOpenHashMap<>();
        Long2ObjectMap<Int2ObjectMap<Pair<Player, IntSet>>> subChunkSendQueue = new Long2ObjectOpenHashMap<>();
        LongSet chunkSendTasks = new LongOpenHashSet();
        Int2ObjectMap<ChunkLoader> loaders = new Int2ObjectOpenHashMap<>();
        Int2IntMap loaderCounter = new Int2IntOpenHashMap();
        Server server = mock(Server.class);
        PluginManager plugins = mock(PluginManager.class);
        LevelProvider provider = mock(LevelProvider.class);
        Level level = createLevelWithRealLoaderRegistry(server, provider, chunkSendQueue, subChunkSendQueue, chunkSendTasks, loaders, loaderCounter);
        setField(level, "generatorClass", cn.nukkit.level.generator.Void.class);
        setField(level, "chunkPopulationQueue", new Long2BooleanOpenHashMap());
        setField(level, "chunkPopulationQueueSize", 8);
        when(server.getPluginManager()).thenReturn(plugins);

        AtomicBoolean populated = new AtomicBoolean(false);
        AtomicBoolean generated = new AtomicBoolean(false);
        BaseFullChunk chunk = mock(BaseFullChunk.class);
        when(chunk.isPopulated()).thenAnswer(inv -> populated.get());
        doAnswer(inv -> {
            populated.set(inv.getArgument(0));
            return null;
        }).when(chunk).setPopulated(anyBoolean());
        doAnswer(inv -> {
            generated.set(inv.getArgument(0));
            return null;
        }).when(chunk).setGenerated(anyBoolean());
        when(chunk.getProvider()).thenReturn(provider);
        doReturn(chunk).when(level).getChunk(3, -4, true);

        ChunkLoader loader = mock(ChunkLoader.class);
        when(loader.getLoaderId()).thenReturn(31);
        level.registerChunkLoader(loader, 3, -4, false);

        AtomicInteger eventCount = new AtomicInteger();
        doAnswer(call -> {
            ChunkPopulateEvent ev = call.getArgument(0);
            assertSame(chunk, ev.getChunk());
            eventCount.incrementAndGet();
            // Re-entrant populateChunk inside listener must not emit duplicate notifications.
            assertTrue(level.populateChunk(3, -4));
            return null;
        }).when(plugins).callEvent(any(ChunkPopulateEvent.class));

        assertTrue(level.populateChunk(3, -4));
        assertTrue(level.populateChunk(3, -4));

        assertTrue(generated.get());
        assertTrue(populated.get());
        assertEquals(1, eventCount.get(), "Void fast path must emit ChunkPopulateEvent exactly once");
        verify(loader, times(1)).onChunkPopulated(chunk);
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
        when(player.getLevel()).thenReturn(level);
        when(player.isConnected()).thenReturn(true);
        when(player.isMainThreadInputEnabled()).thenReturn(false);
        when(player.getBlockVersion()).thenReturn(StaticVersion.V1_21_40);
        when(player.isSubChunkRequestAvailable()).thenReturn(false);
        when(player.getProtocol()).thenReturn(748);
        // 与真实 sendChunk 一样，投递后标记该列已发送
        doAnswer(call -> player.usedChunks.put(Level.chunkHash(3, 4), true)).when(player)
                .sendChunk(anyInt(), anyInt(), anyInt(), anyInt(), any(), any(DataPacket.class));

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

    @Test
    void skippedDimensionOrAbortedSendChunkClearsPendingUsedChunkAndSchedulesRetry() throws Exception {
        Long2ObjectMap<Int2ObjectMap<Pair<Player, IntSet>>> chunkSendQueue = new Long2ObjectOpenHashMap<>();
        Long2ObjectMap<Int2ObjectMap<Pair<Player, IntSet>>> subChunkSendQueue = new Long2ObjectOpenHashMap<>();
        LongSet chunkSendTasks = new LongOpenHashSet();
        Int2ObjectMap<ChunkLoader> loaders = new Int2ObjectOpenHashMap<>();
        Int2IntMap loaderCounter = new Int2IntOpenHashMap();
        Server server = mock(Server.class);
        LevelProvider provider = mock(LevelProvider.class);
        when(provider.getSpawn()).thenReturn(new Vector3(1000, 64, 1000));
        Level level = createLevelWithRealLoaderRegistry(server, provider, chunkSendQueue, subChunkSendQueue, chunkSendTasks, loaders, loaderCounter);
        when(server.getConfiguration()).thenReturn(mock(ServerConfiguration.class));
        when(server.getDefaultLevel()).thenReturn(level);
        when(server.getViewDistance()).thenReturn(8);
        when(server.getPluginManager()).thenReturn(mock(PluginManager.class));

        BaseFullChunk chunk = mock(BaseFullChunk.class);
        LevelChunkPacket12060 cachedPacket = new LevelChunkPacket12060();
        cachedPacket.chunkX = 1;
        cachedPacket.chunkZ = 0;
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
        doReturn(chunk).when(level).getChunk(1, 0);
        doReturn(chunk).when(level).getChunk(1, 0, false);

        ProbePlayer player = createPlayer(server, level);
        player.x = 0.5;
        player.z = 0.5;
        player.chunkRadius = 2;
        player.nextChunkOrderRun = 200;
        doReturn(23).when(player).getLoaderId();
        doReturn(true).when(player).isMainThreadInputEnabled();
        doReturn(true).when(player).isAcceptingInputPackets();
        doReturn(StaticVersion.V1_21_40).when(player).getBlockVersion();
        doReturn(false).when(player).isSubChunkRequestAvailable();
        doReturn(748).when(player).getProtocol();

        long index = Level.chunkHash(1, 0);
        Method processChunkRequest = Level.class.getDeclaredMethod("processChunkRequest");
        processChunkRequest.setAccessible(true);

        // 场景 1：processChunkRequest 执行时玩家 dummyDimension 已变化，forEachCurrentChunkDimension 跳过投递
        doReturn(0).when(player).getDummyDimension();
        player.usedChunks.put(index, false);
        level.registerChunkLoader(player, 1, 0, false);
        level.setCacheChunks(false);
        level.requestChunk(1, 0, player, 0);
        doReturn(1).when(player).getDummyDimension();

        processChunkRequest.invoke(level);
        assertFalse(player.usedChunks.containsKey(index),
                "Skipped dimension delivery in processChunkRequest must clear pending usedChunks=false");
        assertFalse(level.isChunkInUse(1, 0),
                "Skipped dimension delivery must unregister chunk loader");
        assertTrue(player.nextChunkOrderRun <= 5,
                "Skipped delivery for active player must schedule short chunk order retry");
        assertTrue(player.orderChunks());
        assertTrue(player.loadQueue.containsKey(index));

        // 场景 2：chunkRequestCallback 执行时 sendChunk 因上下文失效提前返回（未把 usedChunks 改为 true）
        player.nextChunkOrderRun = 200;
        player.usedChunks.put(index, false);
        level.registerChunkLoader(player, 1, 0, false);
        level.requestChunk(1, 0, player, 1);
        chunkSendTasks.add(index);
        doNothing().when(player).sendChunk(eq(1), eq(1), eq(0), anyInt(), any(), any(DataPacket.class));

        level.chunkRequestCallback(1L, 1, 0, cachedData, Map.of(StaticVersion.V1_21_40, new byte[]{1}), new byte[0], new byte[0], Collections.emptyMap());
        assertFalse(player.usedChunks.containsKey(index),
                "Aborted sendChunk in chunkRequestCallback must clear pending usedChunks=false");
        assertFalse(level.isChunkInUse(1, 0));
        assertTrue(player.nextChunkOrderRun <= 5);

        // 场景 3：trySendCachedChunk 命中快路径，但 sendChunk 提前返回未置 true
        player.nextChunkOrderRun = 200;
        player.usedChunks.put(index, false);
        level.registerChunkLoader(player, 1, 0, false);
        level.setCacheChunks(true);
        level.requestChunk(1, 0, player, 1);
        assertFalse(player.usedChunks.containsKey(index),
                "Aborted sendChunk in trySendCachedChunk fast path must clear pending usedChunks=false");
        assertFalse(level.isChunkInUse(1, 0));
        assertTrue(player.nextChunkOrderRun <= 5);
    }

    @Test
    void orderChunksRecoversOrphanedPendingChunkWithoutDuplicatingInFlightRequest() throws Exception {
        Long2ObjectMap<Int2ObjectMap<Pair<Player, IntSet>>> chunkSendQueue = new Long2ObjectOpenHashMap<>();
        Long2ObjectMap<Int2ObjectMap<Pair<Player, IntSet>>> subChunkSendQueue = new Long2ObjectOpenHashMap<>();
        LongSet chunkSendTasks = new LongOpenHashSet();
        Int2ObjectMap<ChunkLoader> loaders = new Int2ObjectOpenHashMap<>();
        Int2IntMap loaderCounter = new Int2IntOpenHashMap();
        Server server = mock(Server.class);
        LevelProvider provider = mock(LevelProvider.class);
        when(provider.getSpawn()).thenReturn(new Vector3(1000, 64, 1000));
        Level level = createLevelWithRealLoaderRegistry(server, provider, chunkSendQueue, subChunkSendQueue, chunkSendTasks, loaders, loaderCounter);
        when(server.getConfiguration()).thenReturn(mock(ServerConfiguration.class));
        when(server.getDefaultLevel()).thenReturn(level);
        when(server.getViewDistance()).thenReturn(8);
        when(server.getPluginManager()).thenReturn(mock(PluginManager.class));

        ProbePlayer player = createPlayer(server, level);
        player.x = 0.5;
        player.z = 0.5;
        player.chunkRadius = 4;
        player.hysteresis = 2;
        doReturn(29).when(player).getLoaderId();

        long inFlight = Level.chunkHash(1, 0);
        long orphanedInRadius = Level.chunkHash(2, 0);
        long orphanedInHysteresis = Level.chunkHash(5, 0);
        long loadedInHysteresis = Level.chunkHash(0, 5);

        player.usedChunks.put(inFlight, false);
        level.registerChunkLoader(player, 1, 0, false);
        level.requestChunk(1, 0, player, 0);

        player.usedChunks.put(orphanedInRadius, false);
        level.registerChunkLoader(player, 2, 0, false);

        player.usedChunks.put(orphanedInHysteresis, false);
        level.registerChunkLoader(player, 5, 0, false);

        player.usedChunks.put(loadedInHysteresis, true);
        level.registerChunkLoader(player, 0, 5, false);

        assertTrue(player.orderChunks());

        assertFalse(player.loadQueue.containsKey(inFlight),
                "Genuinely in-flight chunk in chunkSendQueue must not be re-queued");
        assertTrue(player.usedChunks.containsKey(inFlight));

        assertTrue(player.loadQueue.containsKey(orphanedInRadius),
                "Orphaned usedChunks=false missing from chunkSendQueue must be recovered and re-queued");
        assertFalse(player.usedChunks.containsKey(orphanedInRadius));
        assertFalse(level.isChunkInUse(2, 0));

        assertFalse(player.usedChunks.containsKey(orphanedInHysteresis),
                "Orphaned undelivered chunk in hysteresis ring must be unloaded instead of pinned");
        assertFalse(level.isChunkInUse(5, 0));

        assertTrue(player.usedChunks.containsKey(loadedInHysteresis),
                "Delivered chunk in hysteresis ring must still be retained");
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
            this.chunksPerTick = 4;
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
