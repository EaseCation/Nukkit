package cn.nukkit.level;

import cn.nukkit.Server;
import cn.nukkit.data.ServerConfiguration;
import cn.nukkit.block.Block;
import cn.nukkit.blockentity.BlockEntity;
import cn.nukkit.blockentity.BlockEntityBeehive;
import cn.nukkit.entity.Entity;
import cn.nukkit.entity.EntityID;
import cn.nukkit.lang.BaseLang;
import cn.nukkit.level.format.FullChunk;
import cn.nukkit.level.format.LevelProvider;
import cn.nukkit.level.format.LevelProviderManager.LevelProviderHandle;
import cn.nukkit.level.format.leveldb.LevelDB;
import cn.nukkit.level.generator.Flat;
import cn.nukkit.nbt.tag.CompoundTag;
import cn.nukkit.nbt.tag.ListTag;
import cn.nukkit.plugin.PluginManager;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LevelBlockEntityUpdateScheduleTest {

    @BeforeAll
    static void initializeBlocks() {
        Block.init();
    }

    private static final class TestFixture {
        final AtomicInteger serverTick = new AtomicInteger(10);
        final Server server;
        final LevelDB provider;
        final Level level;
        final FullChunk chunk;

        TestFixture() {
            this.server = mock(Server.class);
            ServerConfiguration config = mock(ServerConfiguration.class);
            BaseLang lang = mock(BaseLang.class);
            when(lang.translate(anyString(), any())).thenReturn("");
            when(lang.translate(anyString())).thenReturn("");
            when(server.getAutoSave()).thenReturn(false);
            when(server.isAutoCompactionEnabled()).thenReturn(false);
            when(server.getConfiguration()).thenReturn(config);
            when(server.getLanguage()).thenReturn(lang);
            when(server.getViewDistance()).thenReturn(8);
            when(server.getLevels()).thenReturn(new Int2ObjectOpenHashMap<>());
            when(server.getPluginManager()).thenReturn(new PluginManager(null, null));
            when(server.getTick()).thenAnswer(inv -> serverTick.get());

            when(config.getMaxLiquidScheduledUpdatesPerTick()).thenReturn(200);
            when(config.getChunkTickRadius()).thenReturn(1);
            when(config.getChunkTickingPerTick()).thenReturn(0);
            when(config.getChunkGenerationQueueSize()).thenReturn(1);
            when(config.getChunkPopulationQueueSize()).thenReturn(1);
            when(config.isClearChunksOnTick()).thenReturn(false);
            when(config.isCacheChunks()).thenReturn(false);

            this.provider = mock(LevelDB.class);
            GameRules rules = GameRules.getDefault();
            rules.setGameRule(GameRule.DO_DAYLIGHT_CYCLE, false);
            rules.setGameRule(GameRule.DO_WEATHER_CYCLE, false);
            rules.setGameRule(GameRule.RANDOM_TICK_SPEED, 0);
            when(provider.getHeightRange()).thenReturn(Dimension.OVERWORLD.getHeightRange());
            when(provider.getGamerules()).thenReturn(rules);
            when(provider.getName()).thenReturn("test");
            doReturn(Flat.class).when(provider).getGenerator();
            when(provider.getTime()).thenReturn(0L);
            when(provider.isRaining()).thenReturn(false);
            when(provider.getRainTime()).thenReturn(20000);
            when(provider.isThundering()).thenReturn(false);
            when(provider.getThunderTime()).thenReturn(20000);
            when(provider.getCurrentTick()).thenReturn(0L);
            when(provider.close()).thenReturn(CompletableFuture.completedFuture(null));

            LevelProviderHandle handle = LevelProviderHandle.builder()
                    .clazz(LevelDB.class)
                    .name("leveldb")
                    .order(LevelProvider.ORDER_ZXY)
                    .useSubChunk(true)
                    .instantiator((lvl, path) -> provider)
                    .build();

            this.level = new Level(server, "test", "test-path", handle);
            when(provider.getLevel()).thenReturn(level);

            this.chunk = mock(FullChunk.class);
            when(chunk.getProvider()).thenReturn(provider);
            when(chunk.getX()).thenReturn(0);
            when(chunk.getZ()).thenReturn(0);
        }

        void tickNext() {
            int next = serverTick.incrementAndGet();
            level.doTick(next);
        }

        StubBlockEntity newBlockEntity(int x, int y, int z, BooleanSupplier onUpdateAction) {
            CompoundTag nbt = new CompoundTag()
                    .putInt("x", x)
                    .putInt("y", y)
                    .putInt("z", z);
            return new StubBlockEntity(chunk, nbt, onUpdateAction);
        }
    }

    private static final class StubBlockEntity extends BlockEntity {
        private final AtomicInteger updateCount = new AtomicInteger();
        private BooleanSupplier onUpdateAction;

        StubBlockEntity(FullChunk chunk, CompoundTag nbt, BooleanSupplier onUpdateAction) {
            super(chunk, nbt);
            this.onUpdateAction = onUpdateAction;
        }

        @Override
        public int getTypeId() {
            return 0;
        }

        @Override
        public boolean isValidBlock(int blockId) {
            return true;
        }

        @Override
        public boolean onUpdate() {
            updateCount.incrementAndGet();
            return onUpdateAction.getAsBoolean();
        }

        int getUpdateCount() {
            return updateCount.get();
        }

    }

    @SuppressWarnings("unchecked")
    private static Collection<BlockEntity> getUpdateBlockEntities(Level level) throws Exception {
        Field field = Level.class.getDeclaredField("updateBlockEntities");
        field.setAccessible(true);
        return (Collection<BlockEntity>) field.get(level);
    }

    @Test
    void deduplicatesScheduledUpdatesAndValidatesArguments() {
        TestFixture fixture = new TestFixture();
        TestFixture otherFixture = new TestFixture();

        StubBlockEntity entity = fixture.newBlockEntity(1, 64, 1, () -> false);
        StubBlockEntity foreign = otherFixture.newBlockEntity(2, 64, 2, () -> false);

        assertThrows(NullPointerException.class, () -> fixture.level.scheduleBlockEntityUpdate(null));
        assertThrows(IllegalArgumentException.class, () -> fixture.level.scheduleBlockEntityUpdate(foreign));
        assertThrows(NullPointerException.class, () -> fixture.level.removeBlockEntity(null));
        assertThrows(IllegalArgumentException.class, () -> fixture.level.removeBlockEntity(foreign));

        fixture.level.scheduleBlockEntityUpdate(entity);
        fixture.level.scheduleBlockEntityUpdate(entity);
        fixture.level.scheduleBlockEntityUpdate(entity);

        fixture.tickNext();
        assertEquals(1, entity.getUpdateCount(), "Duplicate schedule calls must invoke onUpdate only once per tick");
    }

    @Test
    void removesInvalidOrCompletedBlockEntitiesAndRetainsActiveOnes() throws Exception {
        TestFixture fixture = new TestFixture();

        StubBlockEntity invalid = fixture.newBlockEntity(1, 64, 1, () -> true);
        StubBlockEntity oneShot = fixture.newBlockEntity(2, 64, 2, () -> false);
        StubBlockEntity repeating = fixture.newBlockEntity(3, 64, 3, () -> true);

        fixture.level.scheduleBlockEntityUpdate(invalid);
        fixture.level.scheduleBlockEntityUpdate(oneShot);
        fixture.level.scheduleBlockEntityUpdate(repeating);

        // Detach level without calling removeBlockEntity to simulate invalid BlockEntity
        invalid.setLevel(null);

        fixture.tickNext();
        assertEquals(0, invalid.getUpdateCount());
        assertEquals(1, oneShot.getUpdateCount());
        assertEquals(1, repeating.getUpdateCount());
        assertFalse(getUpdateBlockEntities(fixture.level).contains(invalid));
        assertFalse(getUpdateBlockEntities(fixture.level).contains(oneShot));
        assertTrue(getUpdateBlockEntities(fixture.level).contains(repeating));

        fixture.tickNext();
        assertEquals(0, invalid.getUpdateCount());
        assertEquals(1, oneShot.getUpdateCount());
        assertEquals(2, repeating.getUpdateCount());

        fixture.level.removeBlockEntity(repeating);
        fixture.tickNext();
        assertEquals(2, repeating.getUpdateCount());
    }

    @Test
    void supportsReentrantScheduleAndRemoveDuringDoTickWithoutCme() {
        TestFixture fixture = new TestFixture();

        StubBlockEntity spawned = fixture.newBlockEntity(10, 64, 10, () -> true);
        StubBlockEntity victim = fixture.newBlockEntity(11, 64, 11, () -> true);
        StubBlockEntity[] selfCloserRef = new StubBlockEntity[1];
        StubBlockEntity selfCloser = fixture.newBlockEntity(12, 64, 12, () -> {
            selfCloserRef[0].close();
            return false;
        });
        selfCloserRef[0] = selfCloser;

        AtomicBoolean mutatedOnce = new AtomicBoolean(false);
        StubBlockEntity[] mutatorRef = new StubBlockEntity[1];
        StubBlockEntity mutator = fixture.newBlockEntity(13, 64, 13, () -> {
            if (mutatedOnce.compareAndSet(false, true)) {
                fixture.level.scheduleBlockEntityUpdate(mutatorRef[0]);
                fixture.level.scheduleBlockEntityUpdate(spawned);
                victim.close();
            }
            return true;
        });
        mutatorRef[0] = mutator;

        fixture.level.scheduleBlockEntityUpdate(mutator);
        fixture.level.scheduleBlockEntityUpdate(victim);
        fixture.level.scheduleBlockEntityUpdate(selfCloser);

        assertDoesNotThrow(fixture::tickNext);
        assertTrue(mutatedOnce.get());
        assertEquals(1, selfCloser.getUpdateCount());
        int victimCountAfterTick1 = victim.getUpdateCount();
        assertTrue(victimCountAfterTick1 <= 1);
        int spawnedCountAfterTick1 = spawned.getUpdateCount();

        fixture.tickNext();
        assertEquals(2, mutator.getUpdateCount());
        assertEquals(1, selfCloser.getUpdateCount(), "Self-closed entity must not run again");
        assertEquals(victimCountAfterTick1, victim.getUpdateCount(), "Closed victim must not run again");
        assertEquals(spawnedCountAfterTick1 + 1, spawned.getUpdateCount(), "Reentrantly scheduled entity must run");
    }

    @Test
    void exceptionInOnUpdatePropagatesWithoutCorruptingSubsequentTicks() {
        TestFixture fixture = new TestFixture();

        AtomicBoolean shouldThrow = new AtomicBoolean(true);
        StubBlockEntity faulty = fixture.newBlockEntity(20, 64, 20, () -> {
            if (shouldThrow.compareAndSet(true, false)) {
                throw new IllegalStateException("boom");
            }
            return false;
        });
        StubBlockEntity healthy = fixture.newBlockEntity(21, 64, 21, () -> true);

        fixture.level.scheduleBlockEntityUpdate(faulty);
        fixture.level.scheduleBlockEntityUpdate(healthy);

        assertThrows(IllegalStateException.class, fixture::tickNext);

        int healthyBefore = healthy.getUpdateCount();
        assertDoesNotThrow(fixture::tickNext);
        assertEquals(healthyBefore + 1, healthy.getUpdateCount());
        assertEquals(2, faulty.getUpdateCount());

        // faulty returned false on tick 2, so tick 3 must only invoke healthy
        fixture.tickNext();
        assertEquals(healthyBefore + 2, healthy.getUpdateCount());
        assertEquals(2, faulty.getUpdateCount());
    }

    @Test
    void closeClearsScheduledBlockEntities() throws Exception {
        TestFixture fixture = new TestFixture();

        StubBlockEntity entityA = fixture.newBlockEntity(30, 64, 30, () -> true);
        StubBlockEntity entityB = fixture.newBlockEntity(31, 64, 31, () -> true);
        fixture.level.scheduleBlockEntityUpdate(entityA);
        fixture.level.scheduleBlockEntityUpdate(entityB);
        assertEquals(2, getUpdateBlockEntities(fixture.level).size());

        fixture.level.close();
        assertTrue(getUpdateBlockEntities(fixture.level).isEmpty(), "Level.close() must clear residual scheduled BlockEntities");
    }

    @Test
    void scalesLinearlyForLargeBatchScheduleAndRemove() {
        TestFixture fixture = new TestFixture();
        int count = 20_000;
        List<StubBlockEntity> entities = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            entities.add(fixture.newBlockEntity(i, 64, 0, () -> true));
        }

        long startNanos = System.nanoTime();
        for (StubBlockEntity entity : entities) {
            fixture.level.scheduleBlockEntityUpdate(entity);
        }
        for (StubBlockEntity entity : entities) {
            fixture.level.scheduleBlockEntityUpdate(entity);
        }
        for (StubBlockEntity entity : entities) {
            fixture.level.removeBlockEntity(entity);
        }
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;

        assertTrue(elapsedMs < 2_000L, "Scheduling, deduplicating, and removing " + count + " BlockEntities should be O(1) per op, took " + elapsedMs + "ms");

        fixture.tickNext();
        assertEquals(0, entities.get(0).getUpdateCount());
        assertEquals(0, entities.get(count - 1).getUpdateCount());
    }

    @Test
    void emptyBeehiveSkipsInitialScheduleWhileOccupiedAndAdmittedBeehivesScheduleUpdates() throws Exception {
        TestFixture fixture = new TestFixture();

        CompoundTag emptyNbt = new CompoundTag()
                .putInt("x", 40)
                .putInt("y", 64)
                .putInt("z", 40);
        BlockEntityBeehive emptyHive = new BlockEntityBeehive(fixture.chunk, emptyNbt);
        assertFalse(getUpdateBlockEntities(fixture.level).contains(emptyHive),
                "Empty beehive must not be scheduled on initBlockEntity()");

        CompoundTag beeSaveData = new CompoundTag().putString("id", "minecraft:bee");
        ListTag<CompoundTag> occupants = new ListTag<>("Occupants");
        occupants.add(new CompoundTag()
                .putInt("TicksLeftToStay", 5)
                .putCompound("SaveData", beeSaveData));
        CompoundTag occupiedNbt = new CompoundTag()
                .putInt("x", 41)
                .putInt("y", 64)
                .putInt("z", 41)
                .putList(occupants);
        BlockEntityBeehive occupiedHive = new BlockEntityBeehive(fixture.chunk, occupiedNbt);
        assertTrue(getUpdateBlockEntities(fixture.level).contains(occupiedHive),
                "Beehive with occupants must schedule update on initBlockEntity()");

        fixture.tickNext();
        assertEquals(4, occupiedHive.getOccupant(0).getTicksLeftToStay());

        Entity bee = mock(Entity.class);
        when(bee.getNetworkId()).thenReturn(EntityID.BEE);
        when(bee.getDataFlag(Entity.DATA_FLAG_POWERED)).thenReturn(false);
        bee.namedTag = new CompoundTag().putString("id", "minecraft:bee");

        assertTrue(emptyHive.tryAdmit(bee));
        assertTrue(getUpdateBlockEntities(fixture.level).contains(emptyHive),
                "tryAdmit() must schedule update for previously empty beehive");

        fixture.tickNext();
        assertEquals(599, emptyHive.getOccupant(0).getTicksLeftToStay());
    }
}
