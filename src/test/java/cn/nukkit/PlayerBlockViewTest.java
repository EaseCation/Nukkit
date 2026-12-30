package cn.nukkit;

import cn.nukkit.block.Block;
import cn.nukkit.block.BlockSerializer;
import cn.nukkit.level.BlockView;
import cn.nukkit.level.Dimension;
import cn.nukkit.level.GlobalBlockPaletteInterface.StaticVersion;
import cn.nukkit.level.HeightRange;
import cn.nukkit.level.Level;
import cn.nukkit.level.Position;
import cn.nukkit.level.biome.BiomeNetworkManager;
import cn.nukkit.level.biome.Biomes;
import cn.nukkit.level.biome.CustomBiome;
import cn.nukkit.level.format.LevelProvider;
import cn.nukkit.level.format.generic.ChunkCachedData;
import cn.nukkit.level.format.generic.ChunkRequestTask;
import cn.nukkit.level.format.leveldb.LevelDbChunk;
import cn.nukkit.math.Vector3;
import cn.nukkit.nbt.tag.CompoundTag;
import cn.nukkit.network.protocol.BatchPacket;
import cn.nukkit.network.protocol.DataPacket;
import cn.nukkit.network.protocol.SubChunkPacket;
import cn.nukkit.network.protocol.UpdateBlockPacket;
import cn.nukkit.network.protocol.UpdateSubChunkBlocksPacket;
import cn.nukkit.plugin.PluginManager;
import cn.nukkit.scheduler.AsyncTask;
import cn.nukkit.scheduler.ServerScheduler;
import it.unimi.dsi.fastutil.Pair;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import javax.annotation.Nullable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiFunction;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 验证进入世界时选定的方块视图在每条投递路径上都只影响对应玩家。
 */
class PlayerBlockViewTest {
    private static final int X = 3;
    private static final int Z = -2;
    private static final long INDEX = Level.chunkHash(X, Z);
    private static final StaticVersion VERSION = StaticVersion.V1_21_40;
    private static final StaticVersion OTHER_VERSION = StaticVersion.V1_21_60;

    private static final int DIAMOND = Block.getFullId(Block.DIAMOND_BLOCK, 0);
    private static final int GOLD = Block.getFullId(Block.GOLD_BLOCK, 0);
    private static final int GLASS = Block.getFullId(Block.GLASS, 0);

    @BeforeAll
    static void initRegistries() {
        Block.init();
        BlockSerializer.setRuntimeSerializer(new BlockSerializer.RuntimeBlockSerializer() {
            @Override
            public CompoundTag serialize(int fullId) {
                return new CompoundTag().putInt("id", fullId);
            }

            @Override
            public int deserialize(CompoundTag tag) {
                return tag.getInt("id");
            }

            @Override
            public void registerCustomBlock(String name, int id, BiFunction<Integer, Boolean, CompoundTag> definitionSupplier) {
            }

            @Override
            public void rebuildPalette() {
            }
        });
        Biomes.setNetworkManager(new BiomeNetworkManager() {
            @Override
            public void registerCustomBiome(int id, String name, String fullName, CustomBiome biome) {
            }

            @Override
            public void rebuildCache() {
            }

            @Override
            public int toClientId(int id, boolean legacy) {
                return id;
            }
        });
    }

    @Test
    void sameColumnDeliversEachPlayersViewAndServesBothFromCache() throws Exception {
        Fixture fixture = new Fixture(true, new Mapping(DIAMOND, GOLD));
        Player original = fixture.join(1, false, VERSION);
        Player simplified = fixture.join(2, true, VERSION);
        fixture.requestAll(original);
        fixture.requestAll(simplified);

        fixture.process();
        fixture.completeTask();

        ChunkCachedData expectedOriginal = encodeAlone(createChunk(Block.DIAMOND_BLOCK));
        ChunkCachedData expectedSimplified = encodeAlone(createChunk(Block.GOLD_BLOCK));
        assertFalse(Arrays.equals(
                expectedOriginal.getPacketCache().getSubChunkPacketsUncompressed(VERSION)[4].data,
                expectedSimplified.getPacketCache().getSubChunkPacketsUncompressed(VERSION)[4].data
        ), "The two views must encode differently");
        assertSameContent(expectedOriginal, chunkData(original, 1));
        assertSameContent(expectedOriginal, subChunkData(original, 1));
        assertSameContent(expectedSimplified, chunkData(simplified, 1));
        assertSameContent(expectedSimplified, subChunkData(simplified, 1));
        assertEquals(Block.DIAMOND_BLOCK, fixture.chunk.getBlockId(0, 1, 70, 1), "World data must stay untouched");
        fixture.assertIdle();

        // 两种视图都能走缓存快路径，不再产生任务
        fixture.requestAll(original);
        fixture.requestAll(simplified);
        assertSameContent(expectedOriginal, chunkData(original, 2));
        assertSameContent(expectedSimplified, chunkData(simplified, 2));
        assertSameContent(expectedSimplified, subChunkData(simplified, 2));
        fixture.assertIdle();
        assertEquals(1, fixture.tasksStarted);
    }

    @Test
    void viewWaiterJoiningInFlightIsServedByOneFollowUpTaskThatReusesOriginalEncoding() throws Exception {
        Fixture fixture = new Fixture(true, new Mapping(DIAMOND, GOLD));
        Player original = fixture.join(1, false, VERSION);
        fixture.requestAll(original);
        fixture.process();

        Player late = fixture.join(2, true, VERSION);
        fixture.requestAll(late);
        fixture.completeTask();
        verify(late, never()).sendChunk(anyInt(), anyInt(), anyInt(), anyInt(), any(), any(DataPacket.class));
        verify(late, never()).sendSubChunks(anyInt(), anyInt(), anyInt(), anyInt(), any(), any(), any());
        ChunkCachedData first = fixture.chunk.getCachedData();

        fixture.process();
        fixture.completeTask();

        ChunkCachedData expected = encodeAlone(createChunk(Block.GOLD_BLOCK));
        assertSameContent(expected, chunkData(late, 1));
        assertSameContent(expected, subChunkData(late, 1));
        assertSame(first.getPacketCache(), fixture.chunk.getCachedData().getPacketCache(), "Original encoding must be reused");
        fixture.assertIdle();
        fixture.process();
        assertEquals(2, fixture.tasksStarted);
    }

    @Test
    void subChunkOnlyWaiterGetsItsView() throws Exception {
        Fixture fixture = new Fixture(true, new Mapping(DIAMOND, GOLD));
        Player simplified = fixture.join(2, true, VERSION);
        assertTrue(fixture.level.requestSubChunks(X, Z, simplified, 0));
        fixture.process();
        fixture.completeTask();

        assertSameContent(encodeAlone(createChunk(Block.GOLD_BLOCK)), subChunkData(simplified, 1));
        fixture.assertIdle();
        assertEquals(1, fixture.tasksStarted);
    }

    @Test
    void invalidationReencodesBothViewsTogetherAndNewVersionKeepsExistingOnes() throws Exception {
        Fixture fixture = new Fixture(true, new Mapping(DIAMOND, GOLD));
        Player original = fixture.join(1, false, VERSION);
        Player simplified = fixture.join(2, true, VERSION);
        fixture.requestAll(original);
        fixture.requestAll(simplified);
        fixture.process();
        fixture.completeTask();

        setBlock(fixture.chunk, 5, 71, 5, Block.DIAMOND_BLOCK);
        assertNull(fixture.chunk.getCachedData());
        fixture.requestAll(original);
        fixture.requestAll(simplified);
        fixture.process();
        fixture.completeTask();

        LevelDbChunk expected = createChunk(Block.GOLD_BLOCK);
        setBlock(expected, 5, 71, 5, Block.GOLD_BLOCK);
        assertSameContent(encodeAlone(expected), chunkData(simplified, 2));
        fixture.assertIdle();
        assertEquals(2, fixture.tasksStarted);

        Player newVersion = fixture.join(3, false, OTHER_VERSION);
        fixture.requestAll(newVersion);
        fixture.process();
        fixture.completeTask();
        ChunkCachedData view = fixture.chunk.getCachedData().forView(fixture.view);
        assertNotNull(view, "Replacing the cache must not drop the encoded view");
        assertTrue(view.getPacketCache().hasRequested(VERSION));

        fixture.requestAll(simplified);
        fixture.assertIdle();
        assertEquals(3, fixture.tasksStarted);
    }

    @Test
    void payloadModeDeliversEachViewAndRequeuesLateWaiter() throws Exception {
        Fixture fixture = new Fixture(false, new Mapping(DIAMOND, GOLD));
        Player original = fixture.join(1, false, VERSION);
        Player simplified = fixture.join(2, true, VERSION);
        fixture.requestAll(original);
        fixture.process();
        fixture.requestAll(simplified);
        fixture.completeTask();
        verify(simplified, never()).sendChunk(anyInt(), anyInt(), anyInt(), anyInt(), any(), any(byte[].class), any(byte[].class));
        fixture.process();
        fixture.completeTask();

        ArgumentCaptor<byte[]> originalPayload = ArgumentCaptor.forClass(byte[].class);
        ArgumentCaptor<byte[]> simplifiedPayload = ArgumentCaptor.forClass(byte[].class);
        verify(original).sendChunk(eq(0), eq(X), eq(Z), anyInt(), any(), originalPayload.capture(), any(byte[].class));
        verify(simplified).sendChunk(eq(0), eq(X), eq(Z), anyInt(), any(), simplifiedPayload.capture(), any(byte[].class));
        assertArrayEquals(encodeAlone(createChunk(Block.DIAMOND_BLOCK)).getPacketCache().getFullChunkPacketUncompressed(VERSION).data, originalPayload.getValue());
        assertArrayEquals(encodeAlone(createChunk(Block.GOLD_BLOCK)).getPacketCache().getFullChunkPacketUncompressed(VERSION).data, simplifiedPayload.getValue());

        ArgumentCaptor<Map<StaticVersion, byte[][]>> sections = ArgumentCaptor.captor();
        verify(simplified).sendSubChunks(eq(0), eq(X), eq(Z), anyInt(), any(), sections.capture(), any(), any());
        assertArrayEquals(encodeAlone(createChunk(Block.GOLD_BLOCK)).getPacketCache().getSubChunkPacketsUncompressed(VERSION)[4].data, sections.getValue().get(VERSION)[4]);
        fixture.assertIdle();
        assertEquals(2, fixture.tasksStarted);
    }

    @Test
    void viewEncodingFailureFallsBackToOriginalForWholeColumn() throws Exception {
        Mapping mapping = new Mapping(DIAMOND, GOLD);
        Fixture fixture = new Fixture(true, mapping);
        Player original = fixture.join(1, false, VERSION);
        Player simplified = fixture.join(2, true, VERSION);
        mapping.fail = true;
        fixture.requestAll(original);
        fixture.requestAll(simplified);
        fixture.process();
        fixture.completeTask();

        ChunkCachedData expected = encodeAlone(createChunk(Block.DIAMOND_BLOCK));
        assertSameContent(expected, chunkData(original, 1));
        assertSameContent(expected, chunkData(simplified, 1));
        assertSameContent(expected, subChunkData(simplified, 1));
        fixture.assertIdle();

        mapping.fail = false;
        fixture.chunk.setChanged();
        fixture.requestAll(simplified);
        fixture.process();
        fixture.completeTask();
        assertSameContent(encodeAlone(createChunk(Block.GOLD_BLOCK)), chunkData(simplified, 2));
        fixture.assertIdle();
    }

    @Test
    void changeBeforeEncodingNeverSendsReusedOldContent() throws Exception {
        Fixture fixture = new Fixture(true, new Mapping(DIAMOND, GOLD));
        fixture.requestAll(fixture.join(1, false, VERSION));
        fixture.process();
        fixture.completeTask();

        fixture.requestAll(fixture.join(2, true, VERSION));
        fixture.process();
        setBlock(fixture.chunk, 2, 10, 2, Block.GOLD_BLOCK);
        Player late = fixture.join(3, false, VERSION);
        fixture.requestAll(late);
        fixture.completeTask();

        LevelDbChunk changed = createChunk(Block.DIAMOND_BLOCK);
        setBlock(changed, 2, 10, 2, Block.GOLD_BLOCK);
        assertSameContent(encodeAlone(changed), chunkData(late, 1));
    }

    @Test
    void waiterMissingViewIsAnsweredWhenColumnWasUnloaded() throws Exception {
        for (boolean cacheChunks : new boolean[]{true, false}) {
            Fixture fixture = new Fixture(cacheChunks, new Mapping(DIAMOND, GOLD));
            fixture.requestAll(fixture.join(1, false, VERSION));
            fixture.process();
            Player late = fixture.join(2, true, VERSION);
            fixture.requestAll(late);
            when(fixture.chunk.getProvider().getChunk(X, Z, false)).thenReturn(null);
            fixture.completeTask();

            verify(late, times(1)).onSubChunkRequestFail(0, X, Z);
            assertTrue(fixture.subChunkSendQueue.isEmpty());
        }
    }

    @Test
    void waitersLeavingDuringCachedDeliveryDoNotAffectOthers() throws Exception {
        Fixture fixture = new Fixture(true, new Mapping(DIAMOND, GOLD));
        List<Player> players = new ObjectArrayList<>();
        for (int id = 1; id <= 4; id++) {
            Player player = fixture.join(id, false, VERSION);
            assertTrue(fixture.level.requestSubChunks(X, Z, player, 0));
            players.add(player);
        }
        Player waitingView = fixture.join(5, true, VERSION);
        assertTrue(fixture.level.requestSubChunks(X, Z, waitingView, 0));
        // 排队之后缓存才就绪，例如同模板的另一个房间先完成了编码
        fixture.chunk.setCachedData(encodeAlone(createChunk(Block.DIAMOND_BLOCK)));
        List<Player> served = new ObjectArrayList<>();
        for (Player player : players) {
            doAnswer(call -> {
                served.add(player);
                for (Player other : players) {
                    if (served.size() == 1 && other != player) {
                        fixture.level.removeSubChunkRequest(other, INDEX);
                        when(other.getLevel()).thenReturn(mock(Level.class));
                    }
                }
                return null;
            }).when(player).sendSubChunks(anyInt(), anyInt(), anyInt(), anyInt(), any(), any(), any());
        }

        fixture.process();
        assertEquals(1, served.size());
        fixture.completeTask();
        assertSameContent(encodeAlone(createChunk(Block.GOLD_BLOCK)), subChunkData(waitingView, 1));
        fixture.assertIdle();
    }

    @Test
    void pendingSubChunksAreAnsweredOnlyAfterOldLevelIsReleased() throws Exception {
        Fixture old = new Fixture(true, null);
        Fixture target = new Fixture(true, null);
        Player player = realPlayer(old);
        player.usedChunks.put(INDEX, true);
        old.level.registerChunkLoader(player, X, Z, false);

        boolean[] answered = {false};
        doAnswer(call -> {
            // 发包监听器可能在此关闭玩家或再次传送，旧世界不能再持有该玩家
            assertTrue(player.usedChunks.isEmpty());
            assertFalse(old.level.isChunkInUse(X, Z));
            answered[0] = true;
            player.closed = true;
            return null;
        }).when(player).cancelSubChunkRequests(old.level);

        player.x = 5;
        assertFalse(player.setPosition(new Position(100, 64, 100, target.level)));
        assertEquals(5, player.x, "An aborted switch must not write its coordinates");
        assertTrue(answered[0]);
        verify(player, never()).onLevelSwitch(any(), any());
    }

    @Test
    void heightMapAndEmptySectionsFollowReplacedBlocks() throws Exception {
        // 顶部方块变透明后，高度图要落到下面未替换的方块上
        Fixture transparent = new Fixture(true, new Mapping(DIAMOND, GLASS));
        assertSameContent(encodeAlone(createChunk(Block.GLASS)), transparent.encodeForView());
        assertFalse(transparent.chunk.getCachedData().getHeightMapData()[4] == null);

        Fixture removed = new Fixture(true, new Mapping(DIAMOND, Block.getFullId(Block.AIR, 0)));
        ChunkCachedData view = removed.encodeForView();
        assertFalse(removed.chunk.getCachedData().getEmptySection()[4]);
        assertTrue(view.getEmptySection()[4]);
        assertEquals(SubChunkPacket.REQUEST_RESULT_SUCCESS_ALL_AIR, view.getPacketCache().getSubChunkPacketsUncompressed(VERSION)[4].requestResult);
        assertEquals(SubChunkPacket.HEIGHT_MAP_TYPE_ALL_TOO_LOW, view.getHeightMapType()[4]);
    }

    @Test
    void unaffectedColumnSharesOriginalEncoding() throws Exception {
        Fixture fixture = new Fixture(true, new Mapping(Block.getFullId(Block.EMERALD_BLOCK, 0), GOLD));
        ChunkCachedData view = fixture.encodeForView();
        assertSame(fixture.chunk.getCachedData().getPacketCache(), view.getPacketCache());
        assertSame(fixture.chunk.getCachedData().getBlobCache(), view.getBlobCache());
    }

    @Test
    void blockPlacedWhileViewIsCheckedNeverLeaksOriginalIntoView() throws Exception {
        LevelDbChunk chunk = createChunk(Block.GOLD_BLOCK);
        BlockView view = new BlockView() {
            private boolean placed;

            @Override
            public int remap(int fullId) {
                // 检查到高处区段时，已检查过的低处区段里放下了需要替换的方块
                if (fullId == GOLD && !placed) {
                    placed = true;
                    setBlock(chunk, 3, 10, 3, Block.DIAMOND_BLOCK);
                }
                return fullId == DIAMOND ? GLASS : fullId;
            }

            @Override
            public String getName() {
                return "racing";
            }
        };
        Fixture fixture = new Fixture(true, view, chunk);
        Player player = fixture.join(1, true, VERSION);
        fixture.requestAll(player);
        fixture.process();
        fixture.completeTask();

        assertSameContent(encodeAlone(createChunk(Block.GOLD_BLOCK)), chunkData(player, 1));
    }

    @Test
    void levelWithoutRegisteredViewNeverSelectsOrEncodesOne() throws Exception {
        Fixture fixture = new Fixture(true, null);
        Player player = fixture.join(1, true, VERSION);
        fixture.requestAll(player);
        fixture.process();
        fixture.completeTask();
        fixture.level.sendBlocks(new Player[]{player}, new Vector3[]{new Vector3((X << 4) + 1, 70, (Z << 4) + 1)});

        assertSame(fixture.chunk.getCachedData(), chunkData(player, 1));
        assertNull(fixture.chunk.getCachedData().forView(new Mapping(DIAMOND, GOLD)));
        verify(player, never()).getBlockView();
    }

    @Test
    void blockUpdatesUseSeparatePacketsOnlyForReplacedBlocks() throws Exception {
        Fixture fixture = new Fixture(true, new Mapping(DIAMOND, GOLD));
        Player original = fixture.join(1, false, VERSION);
        Player simplified = fixture.join(2, true, VERSION);
        Player[] players = {original, simplified};
        Vector3 replaced = new Vector3((X << 4) + 1, 70, (Z << 4) + 1);
        Vector3 untouched = new Vector3((X << 4) + 2, 10, (Z << 4) + 2);

        fixture.level.sendBlocks(players, new Vector3[]{replaced, untouched});
        List<UpdateBlockPacket> originalUpdates = sent(original, UpdateBlockPacket.class);
        List<UpdateBlockPacket> simplifiedUpdates = sent(simplified, UpdateBlockPacket.class);
        assertEquals(Block.DIAMOND_BLOCK, originalUpdates.get(0).blockId);
        assertEquals(Block.GOLD_BLOCK, simplifiedUpdates.get(0).blockId);
        assertSame(originalUpdates.get(1), simplifiedUpdates.get(1), "Unchanged blocks must share one packet");

        doReturn(new Int2ObjectOpenHashMap<>(Map.of(1, original, 2, simplified))).when(fixture.level).getChunkPlayers(X, Z);
        fixture.changeBlock(1, 70, 1);
        fixture.changeBlock(2, 10, 2);
        fixture.sendChangedBlocks();
        List<UpdateSubChunkBlocksPacket> originalBatches = sent(original, UpdateSubChunkBlocksPacket.class);
        List<UpdateSubChunkBlocksPacket> simplifiedBatches = sent(simplified, UpdateSubChunkBlocksPacket.class);
        assertEquals(2, originalBatches.size());
        assertEquals(2, simplifiedBatches.size());
        for (int i = 0; i < 2; i++) {
            UpdateSubChunkBlocksPacket batch = originalBatches.get(i);
            if (batch.subChunkBlockY == 64) {
                assertEquals(DIAMOND, batch.layer0[0].block());
                assertEquals(GOLD, simplifiedBatches.get(i).layer0[0].block());
            } else {
                assertSame(batch, simplifiedBatches.get(i));
            }
        }
    }

    @Test
    void viewIsSelectedOncePerStayAndAgainOnReentry() throws Exception {
        boolean[] simplify = {true};
        Mapping mapping = new Mapping(DIAMOND, GOLD);
        Fixture first = new Fixture(true, null);
        first.level.setBlockView(mapping, player -> simplify[0]);
        Fixture second = new Fixture(true, null);
        Player player = realPlayer(first);

        assertSame(mapping, player.getBlockView());
        simplify[0] = false;
        assertSame(mapping, player.getBlockView(), "Setting changes must not affect the current stay");

        assertTrue(player.switchLevel(second.level));
        assertNull(player.getBlockView());
        assertTrue(player.switchLevel(first.level));
        assertNull(player.getBlockView());
        simplify[0] = true;
        assertNull(player.getBlockView());

        // 中途没有读取过视图时，A→B→A 也必须重新选择
        assertTrue(player.switchLevel(second.level));
        assertTrue(player.switchLevel(first.level));
        assertSame(mapping, player.getBlockView());
    }

    @Test
    void failingSelectorFallsBackToOriginalBlocks() throws Exception {
        Fixture fixture = new Fixture(true, null);
        fixture.level.setBlockView(new Mapping(DIAMOND, GOLD), player -> {
            throw new IllegalStateException("forced selector failure");
        });
        assertNull(fixture.level.selectBlockView(mock(Player.class)));
    }

    @Test
    void switchingLevelDropsOldDeliveriesWithMainThreadInput() throws Exception {
        assertSwitchingLevelDropsOldDeliveries(true);
    }

    @Test
    void switchingLevelDropsOldDeliveriesWithoutMainThreadInput() throws Exception {
        assertSwitchingLevelDropsOldDeliveries(false);
    }

    private static void assertSwitchingLevelDropsOldDeliveries(boolean mainThreadInput) throws Exception {
        for (boolean cacheChunks : new boolean[]{true, false}) {
            Fixture old = new Fixture(cacheChunks, new Mapping(DIAMOND, GOLD));
            Fixture target = new Fixture(cacheChunks, null);
            Player player = realPlayer(old);
            doReturn(mainThreadInput).when(player).isMainThreadInputEnabled();
            doReturn(true).when(player).isAcceptingInputPackets();
            doReturn(true).when(player).isLevelSwitchStateCurrent(any(), anyLong());
            player.usedChunks.put(INDEX, false);
            old.requestAll(player);
            old.process();

            assertTrue(player.switchLevel(target.level));
            verify(player).cancelSubChunkRequests(old.level);

            // 新世界同坐标的请求仍在等待时，旧任务完成
            player.usedChunks.put(INDEX, false);
            target.requestAll(player);
            old.completeTask();
            old.assertIdle();
            assertTrue(player.usedChunks.containsKey(INDEX), "Old level must not touch the new level's pending chunk");
            verify(player, never()).sendChunk(anyInt(), anyInt(), anyInt(), anyInt(), any(), any(DataPacket.class));
            verify(player, never()).sendChunk(anyInt(), anyInt(), anyInt(), anyInt(), any(), any(byte[].class), any(byte[].class));
            verify(player, never()).sendSubChunks(anyInt(), anyInt(), anyInt(), anyInt(), any(), any(), any());
            verify(player, never()).sendSubChunks(anyInt(), anyInt(), anyInt(), anyInt(), any(), any(), any(), any());

            target.process();
            target.completeTask();
            if (cacheChunks) {
                verify(player).sendChunk(eq(0), eq(X), eq(Z), anyInt(), any(), any(DataPacket.class));
                verify(player).sendSubChunks(eq(0), eq(X), eq(Z), anyInt(), any(), any(), any());
            } else {
                verify(player).sendChunk(eq(0), eq(X), eq(Z), anyInt(), any(), any(byte[].class), any(byte[].class));
                verify(player).sendSubChunks(eq(0), eq(X), eq(Z), anyInt(), any(), any(), any(), any());
            }
            verify(player, never()).onSubChunkRequestFail(anyInt(), anyInt(), anyInt());
        }
    }

    private static LevelDbChunk createChunk(int topBlock) {
        LevelProvider provider = mock(LevelProvider.class);
        when(provider.getHeightRange()).thenReturn(HeightRange.blockY(0, 256));
        LevelDbChunk chunk = new LevelDbChunk(provider, X, Z);
        setBlock(chunk, 1, 10, 1, Block.STONE);
        setBlock(chunk, 2, 10, 2, Block.STONE);
        setBlock(chunk, 1, 70, 1, topBlock);
        return chunk;
    }

    private static void setBlock(LevelDbChunk chunk, int x, int y, int z, int blockId) {
        chunk.getSection(y >> 4).setBlockId(0, x, y & 0xf, z, blockId);
        chunk.setChanged();
    }

    /**
     * 不经过视图，直接编码真实含有这些方块的区块，作为独立的期望值。
     */
    private static ChunkCachedData encodeAlone(LevelDbChunk chunk) throws Exception {
        Fixture fixture = new Fixture(true, null, chunk);
        Player player = fixture.join(1, false, VERSION);
        fixture.requestAll(player);
        fixture.process();
        fixture.completeTask();
        return chunk.getCachedData();
    }

    private static void assertSameContent(ChunkCachedData expected, ChunkCachedData actual) {
        assertEquals(expected.getSubChunkCount(), actual.getSubChunkCount());
        assertArrayEquals(expected.getEmptySection(), actual.getEmptySection());
        assertArrayEquals(expected.getHeightMapType(), actual.getHeightMapType());
        assertArrayEquals(expected.getHeightMapData(), actual.getHeightMapData());
        assertArrayEquals(expected.getBlobCache().getBlobIds(), actual.getBlobCache().getBlobIds());
        assertArrayEquals(expected.getPacketCache().getFullChunkPacketUncompressed(VERSION).data, actual.getPacketCache().getFullChunkPacketUncompressed(VERSION).data);
        SubChunkPacket[] expectedSections = expected.getPacketCache().getSubChunkPacketsUncompressed(VERSION);
        SubChunkPacket[] actualSections = actual.getPacketCache().getSubChunkPacketsUncompressed(VERSION);
        for (int i = 0; i < expectedSections.length; i++) {
            assertArrayEquals(expectedSections[i].data, actualSections[i].data);
        }
    }

    private static ChunkCachedData chunkData(Player player, int times) {
        ArgumentCaptor<ChunkCachedData> data = ArgumentCaptor.forClass(ChunkCachedData.class);
        ArgumentCaptor<DataPacket> packet = ArgumentCaptor.forClass(DataPacket.class);
        verify(player, times(times)).sendChunk(eq(0), eq(X), eq(Z), anyInt(), data.capture(), packet.capture());
        assertSame(data.getValue().getPacketCache().getFullChunkPacketUncompressed(VERSION), packet.getValue());
        return data.getValue();
    }

    private static ChunkCachedData subChunkData(Player player, int times) {
        ArgumentCaptor<ChunkCachedData> data = ArgumentCaptor.forClass(ChunkCachedData.class);
        verify(player, times(times)).sendSubChunks(eq(0), eq(X), eq(Z), anyInt(), data.capture(), any(), any());
        return data.getValue();
    }

    private static <T extends DataPacket> List<T> sent(Player player, Class<T> type) {
        ArgumentCaptor<DataPacket> packets = ArgumentCaptor.forClass(DataPacket.class);
        verify(player, atLeastOnce()).dataPacket(packets.capture());
        return packets.getAllValues().stream().filter(type::isInstance).map(type::cast).toList();
    }

    /**
     * 使用真实的选择与换世界逻辑，只隔离发包和实体清理。
     */
    private static Player realPlayer(Fixture fixture) throws Exception {
        Player player = mock(Player.class, CALLS_REAL_METHODS);
        player.level = fixture.level;
        player.usedChunks = new Long2BooleanOpenHashMap();
        setField(player, "server", fixture.server);
        setField(player, "loadQueue", new Long2IntOpenHashMap());
        doReturn(9).when(player).getLoaderId();
        doReturn(true).when(player).isConnected();
        doReturn(VERSION).when(player).getBlockVersion();
        doReturn(748).when(player).getProtocol();
        doReturn(0).when(player).getDummyDimension();
        doReturn(true).when(player).onLevelSwitch(any(), any());
        doNothing().when(player).despawnFromAll();
        doNothing().when(player).sendChunk(anyInt(), anyInt(), anyInt(), anyInt(), any(), any(DataPacket.class));
        doNothing().when(player).sendChunk(anyInt(), anyInt(), anyInt(), anyInt(), any(), any(byte[].class), any(byte[].class));
        return player;
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Class<?> type = target.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                field.set(target, value);
                return;
            } catch (NoSuchFieldException ignored) {
                type = type.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static final class Mapping implements BlockView {
        private final int source;
        private final int target;
        private volatile boolean fail;

        private Mapping(int source, int target) {
            this.source = source;
            this.target = target;
        }

        @Override
        public int remap(int fullId) {
            if (fail) {
                throw new IllegalStateException("forced view failure");
            }
            return fullId == source ? target : fullId;
        }

        @Override
        public String getName() {
            return "test";
        }
    }

    /**
     * 真实区块、真实编码任务和真实投递队列，只由测试决定异步任务何时完成。
     */
    private static final class Fixture {
        private final Level level = mock(Level.class, CALLS_REAL_METHODS);
        private final Server server = mock(Server.class);
        private final LevelDbChunk chunk;
        @Nullable
        private final BlockView view;
        private final Long2ObjectMap<Int2ObjectMap<Pair<Player, IntSet>>> chunkSendQueue = new Long2ObjectOpenHashMap<>();
        private final Long2ObjectMap<Int2ObjectMap<Pair<Player, IntSet>>> subChunkSendQueue = new Long2ObjectOpenHashMap<>();
        private final LongSet chunkSendTasks = new LongOpenHashSet();
        private final Map<StaticVersion, LongSet> requestVersions = new EnumMap<>(StaticVersion.class);
        private final Long2ObjectMap<Int2ObjectMap<IntSet>> changedBlocks = new Long2ObjectOpenHashMap<>();
        private final List<AsyncTask<?>> tasks = new ObjectArrayList<>();
        private int tasksStarted;

        private Fixture(boolean cacheChunks, @Nullable BlockView view) throws Exception {
            this(cacheChunks, view, createChunk(Block.DIAMOND_BLOCK));
        }

        private Fixture(boolean cacheChunks, @Nullable BlockView view, LevelDbChunk chunk) throws Exception {
            this.chunk = chunk;
            this.view = view;
            LevelProvider provider = chunk.getProvider();
            when(provider.getLevel()).thenReturn(level);
            when(provider.getChunk(X, Z, false)).thenReturn(chunk);
            when(provider.requestChunkTask(X, Z)).thenAnswer(call -> new ChunkRequestTask(chunk));
            ServerScheduler scheduler = mock(ServerScheduler.class);
            when(scheduler.scheduleAsyncTask(isNull(), any())).thenAnswer(call -> {
                tasks.add(call.getArgument(1));
                tasksStarted++;
                return null;
            });
            when(server.getScheduler()).thenReturn(scheduler);
            when(server.getPluginManager()).thenReturn(mock(PluginManager.class));

            setField(level, "server", server);
            setField(level, "provider", provider);
            setField(level, "players", new Long2ObjectOpenHashMap<>());
            setField(level, "chunkLoaders", new Long2ObjectOpenHashMap<>());
            setField(level, "playerLoaders", new Long2ObjectOpenHashMap<>());
            setField(level, "loaders", new Int2ObjectOpenHashMap<>());
            setField(level, "loaderCounter", new Int2IntOpenHashMap());
            setField(level, "unloadQueue", new Long2IntOpenHashMap());
            setField(level, "chunkTickList", new Long2IntOpenHashMap());
            setField(level, "chunkSendQueue", chunkSendQueue);
            setField(level, "subChunkSendQueue", subChunkSendQueue);
            setField(level, "chunkSendTasks", chunkSendTasks);
            setField(level, "requestChunkVersions", requestVersions);
            setField(level, "changedBlocks", changedBlocks);
            setField(level, "changeBlockLock", new ReentrantLock());
            requestVersions.put(VERSION, new LongOpenHashSet());
            level.setCacheChunks(cacheChunks);
            doReturn(Dimension.OVERWORLD).when(level).getDimension();
            doReturn(chunk).when(level).getChunk(X, Z);
            doReturn(chunk).when(level).getChunk(X, Z, false);
            doReturn(new Long2ObjectOpenHashMap<>()).when(level).getChunkEntities(anyInt(), anyInt());
            doReturn(false).when(level).isSpawnChunk(anyInt(), anyInt());
            doNothing().when(level).addEntity(any());
            doNothing().when(level).removeEntity(any());
            doNothing().when(level).onPlayerAdd(any());
            // 压缩依赖全局 Server，未压缩数据包已足够比较内容
            doReturn(new BatchPacket()).when(level).getChunkCacheFromData(any(), anyInt(), anyInt(), anyInt(), anyInt(), any());
            doAnswer(call -> {
                SubChunkPacket packet = call.getArgument(1);
                packet.data = call.getArgument(5);
                return new BatchPacket();
            }).when(level).getSubChunkCacheFromData(any(), any(), anyInt(), anyInt(), anyInt(), any(), anyByte(), any());
            if (view != null) {
                Predicate<Player> selector = Player::isSneaking;
                level.setBlockView(view, selector);
            }
        }

        private Player join(int loaderId, boolean simplified, StaticVersion version) {
            requestVersions.computeIfAbsent(version, key -> new LongOpenHashSet()).add(loaderId);
            Player player = mock(Player.class);
            player.usedChunks = new Long2BooleanOpenHashMap();
            when(player.getLoaderId()).thenReturn(loaderId);
            when(player.getLevel()).thenReturn(level);
            when(player.isConnected()).thenReturn(true);
            when(player.getBlockVersion()).thenReturn(version);
            when(player.getProtocol()).thenReturn(version.getProtocol());
            when(player.getBlockView()).thenReturn(simplified ? view : null);
            doAnswer(call -> player.usedChunks.put(INDEX, true)).when(player)
                    .sendChunk(anyInt(), anyInt(), anyInt(), anyInt(), any(), any(DataPacket.class));
            doAnswer(call -> player.usedChunks.put(INDEX, true)).when(player)
                    .sendChunk(anyInt(), anyInt(), anyInt(), anyInt(), any(), any(byte[].class), any(byte[].class));
            return player;
        }

        private void requestAll(Player player) {
            player.usedChunks.put(INDEX, false);
            level.requestChunk(X, Z, player, 0);
            assertTrue(level.requestSubChunks(X, Z, player, 0));
        }

        private ChunkCachedData encodeForView() throws Exception {
            requestAll(join(2, true, VERSION));
            process();
            completeTask();
            return chunk.getCachedData().forView(view);
        }

        private void process() throws Exception {
            invoke("processChunkRequest");
        }

        private void sendChangedBlocks() throws Exception {
            setField(level, "players", new Long2ObjectOpenHashMap<>(Map.of(1L, mock(Player.class))));
            invoke("sendChangedBlocks");
        }

        private void changeBlock(int x, int y, int z) {
            changedBlocks.computeIfAbsent(INDEX, key -> new Int2ObjectOpenHashMap<>())
                    .computeIfAbsent(y >> 4, key -> new IntOpenHashSet())
                    .add(x << 8 | z << 4 | y & 0xf);
        }

        private void completeTask() {
            assertEquals(1, tasks.size(), "Each column must have exactly one task in flight");
            AsyncTask<?> task = tasks.remove(0);
            task.onRun();
            task.onCompletion(server);
        }

        private void assertIdle() {
            assertTrue(chunkSendQueue.isEmpty());
            assertTrue(subChunkSendQueue.isEmpty());
            assertTrue(chunkSendTasks.isEmpty());
            assertTrue(tasks.isEmpty());
        }

        private void invoke(String name) throws Exception {
            Method method = Level.class.getDeclaredMethod(name);
            method.setAccessible(true);
            method.invoke(level);
        }
    }
}
