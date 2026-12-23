package cn.nukkit.entity;

import cn.nukkit.Player;
import cn.nukkit.entity.data.EntityMetadata;
import cn.nukkit.Server;
import cn.nukkit.level.ChunkLoader;
import cn.nukkit.level.format.anvil.Chunk;
import cn.nukkit.level.Level;
import cn.nukkit.level.format.FullChunk;
import cn.nukkit.level.format.LevelProvider;
import cn.nukkit.level.format.generic.BaseFullChunk;
import cn.nukkit.math.SimpleAxisAlignedBB;
import cn.nukkit.math.Vector3;
import cn.nukkit.plugin.PluginManager;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 验证强制卸载区块后，留在同一区块内的 Player 与 Entity 在同区块传送/定位时会重新绑定到新加载区块并恢复碰撞检测。
 */
class EntityChunkRebindTest {

    @Test
    void playerAndEntityRebindImmediatelyBelowNegativeChunkBoundaries() throws Exception {
        TestWorld world = createWorld();
        Player player = createPlayer(world.level, 101L, 0, 64, -16);
        Entity entity = createGenericEntity(world.level, 102L, 0, 64, -16);
        FullChunk original = world.level.getChunkIfLoaded(0, -1);
        assertSame(original, player.chunk);
        assertSame(original, entity.chunk);

        for (Entity moving : new Entity[]{player, entity}) {
            assertTrue(moving.setPosition(new Vector3(-0.5, 64, -16.5)));
            assertSame(world.level.getChunkIfLoaded(-1, -2), moving.chunk);
            assertSame(moving, moving.chunk.getEntities().get(moving.getId()));
            assertFalse(original.getEntities().containsKey(moving.getId()));
        }
    }

    @Test
    void playerSameChunkSetPositionAfterForcedUnloadRebindsChunkAndRestoresCollision() throws Exception {
        int chunkX = 2;
        int chunkZ = -3;
        TestWorld world = createWorld();
        BaseFullChunk oldChunk = world.level.getChunk(chunkX, chunkZ, true);

        Player player = createPlayer(world.level, 101L, 36.5, 65.0, -40.5);
        assertSame(oldChunk, player.chunk);
        assertTrue(world.level.getChunkEntities(chunkX, chunkZ, false).containsKey(player.getId()));

        // 模拟 BuildUHC 回合切换强制卸载地图区块（safe=false, trySave=false）
        assertTrue(world.level.unloadChunk(chunkX, chunkZ, false, false));
        assertFalse(oldChunk.isLoaded());
        assertFalse(world.level.isChunkLoaded(chunkX, chunkZ));

        // 模拟新回合传送至同一区块出生点
        assertTrue(player.setPosition(new Vector3(37.5, 65.0, -41.5)));

        FullChunk newChunk = player.chunk;
        assertNotSame(oldChunk, newChunk);
        assertTrue(newChunk.isLoaded());
        assertSame(newChunk, world.level.getChunkIfLoaded(chunkX, chunkZ));
        assertFalse(oldChunk.getEntities().containsKey(player.getId()));
        assertTrue(world.level.getChunkEntities(chunkX, chunkZ, false).containsKey(player.getId()));

        Entity projectile = createColliderEntity(world.level, 999L);
        Entity[] hits = world.level.getCollidingEntities(
                new SimpleAxisAlignedBB(37.2, 65.2, -41.8, 37.8, 66.5, -41.2),
                projectile
        );
        assertEquals(1, hits.length);
        assertSame(player, hits[0]);
    }

    @Test
    void playerSameChunkSetPositionAfterChunkReplacedByReloadRebindsToCurrentChunk() throws Exception {
        int chunkX = 0;
        int chunkZ = 0;
        TestWorld world = createWorld();
        BaseFullChunk oldChunk = world.level.getChunk(chunkX, chunkZ, true);

        Player player = createPlayer(world.level, 102L, 4.5, 64.0, 4.5);
        assertSame(oldChunk, player.chunk);

        assertTrue(world.level.unloadChunk(chunkX, chunkZ, false, false));
        // 新区块先被其他逻辑加载（例如其他玩家先传送进来）
        BaseFullChunk reloadedChunk = world.level.getChunk(chunkX, chunkZ, true);
        assertNotSame(oldChunk, reloadedChunk);
        assertFalse(reloadedChunk.getEntities().containsKey(player.getId()));

        // 原玩家随后在同一区块内被传送，必须绑定到已加载的 reloadedChunk
        assertTrue(player.setPosition(new Vector3(5.5, 64.0, 5.5)));

        assertSame(reloadedChunk, player.chunk);
        assertTrue(reloadedChunk.getEntities().containsKey(player.getId()));
        assertFalse(oldChunk.getEntities().containsKey(player.getId()));
    }

    @Test
    void entitySameChunkSetPositionAfterForcedUnloadRebindsChunkAndRestoresCollision() throws Exception {
        int chunkX = 1;
        int chunkZ = 1;
        TestWorld world = createWorld();
        BaseFullChunk oldChunk = world.level.getChunk(chunkX, chunkZ, true);

        Entity entity = createGenericEntity(world.level, 201L, 20.5, 70.0, 20.5);
        assertSame(oldChunk, entity.chunk);
        assertTrue(world.level.getChunkEntities(chunkX, chunkZ, false).containsKey(entity.getId()));

        // 先从旧区块卸载列表里保留 entity 引用但将旧区块从 level 卸载，模拟陈旧 chunk 引用场景
        oldChunk.removeEntity(entity);
        assertTrue(world.level.unloadChunk(chunkX, chunkZ, false, false));
        assertFalse(oldChunk.isLoaded());

        assertTrue(entity.setPosition(new Vector3(21.5, 70.0, 21.5)));

        FullChunk newChunk = entity.chunk;
        assertNotSame(oldChunk, newChunk);
        assertTrue(newChunk.isLoaded());
        assertSame(newChunk, world.level.getChunkIfLoaded(chunkX, chunkZ));
        assertTrue(world.level.getChunkEntities(chunkX, chunkZ, false).containsKey(entity.getId()));

        Entity projectile = createColliderEntity(world.level, 998L);
        Entity[] hits = world.level.getCollidingEntities(
                new SimpleAxisAlignedBB(21.2, 70.2, 21.2, 21.8, 71.5, 21.8),
                projectile
        );
        assertEquals(1, hits.length);
        assertSame(entity, hits[0]);
    }

    @Test
    void normalMovementWithinLoadedChunkDoesNotReloadChunk() throws Exception {
        int chunkX = 3;
        int chunkZ = 4;
        TestWorld world = createWorld();
        BaseFullChunk initialChunk = world.level.getChunk(chunkX, chunkZ, true);

        Player player = createPlayer(world.level, 103L, 50.5, 64.0, 66.5);
        assertSame(initialChunk, player.chunk);
        int loadsAfterSpawn = world.chunkCreations.get();

        assertTrue(player.setPosition(new Vector3(52.5, 64.0, 68.5)));

        assertSame(initialChunk, player.chunk);
        assertEquals(loadsAfterSpawn, world.chunkCreations.get());
        assertTrue(initialChunk.getEntities().containsKey(player.getId()));
    }

    private static TestWorld createWorld() throws Exception {
        Level level = mock(Level.class, CALLS_REAL_METHODS);
        Server server = mock(Server.class);
        PluginManager pluginManager = mock(PluginManager.class);
        LevelProvider provider = mock(LevelProvider.class);
        Map<Long, BaseFullChunk> levelChunks = new ConcurrentHashMap<>();
        Map<Long, BaseFullChunk> providerChunks = new ConcurrentHashMap<>();
        AtomicInteger chunkCreations = new AtomicInteger();

        when(server.isPrimaryThread()).thenReturn(true);
        when(server.getPluginManager()).thenReturn(pluginManager);
        when(provider.getLevel()).thenReturn(level);
        when(provider.getSpawn()).thenReturn(new Vector3(1000, 64, 1000));
        when(provider.isChunkLoaded(anyInt(), anyInt())).thenAnswer(inv ->
                providerChunks.containsKey(Level.chunkHash(inv.getArgument(0), inv.getArgument(1))));
        when(provider.isChunkLoaded(anyLong())).thenAnswer(inv ->
                providerChunks.containsKey(inv.getArgument(0)));
        when(provider.getLoadedChunk(anyLong())).thenAnswer(inv ->
                providerChunks.get(inv.getArgument(0)));
        when(provider.getChunk(anyInt(), anyInt(), anyBoolean())).thenAnswer(inv -> {
            int cx = inv.getArgument(0);
            int cz = inv.getArgument(1);
            boolean create = inv.getArgument(2);
            long hash = Level.chunkHash(cx, cz);
            BaseFullChunk existing = providerChunks.get(hash);
            if (existing != null || !create) {
                return existing;
            }
            Chunk created = new Chunk(provider);
            created.setPosition(cx, cz);
            created.setGenerated(true);
            created.setPopulated(true);
            chunkCreations.incrementAndGet();
            providerChunks.put(hash, created);
            return created;
        });
        when(provider.unloadChunk(anyInt(), anyInt(), anyBoolean())).thenAnswer(inv -> {
            int cx = inv.getArgument(0);
            int cz = inv.getArgument(1);
            boolean safe = inv.getArgument(2);
            long hash = Level.chunkHash(cx, cz);
            BaseFullChunk chunk = providerChunks.get(hash);
            if (chunk != null && chunk.unload(false, safe)) {
                providerChunks.remove(hash, chunk);
                return true;
            }
            return false;
        });

        setField(Level.class, level, "server", server);
        setField(Level.class, level, "provider", provider);
        setField(Level.class, level, "chunks", levelChunks);
        setField(Level.class, level, "chunkLoaders", new Long2ObjectOpenHashMap<Int2ObjectMap<ChunkLoader>>());
        setField(Level.class, level, "playerLoaders", new Long2ObjectOpenHashMap<Int2ObjectMap<Player>>());
        setField(Level.class, level, "chunkTickList", new Long2IntOpenHashMap());
        setField(Level.class, level, "unloadQueue", new Long2IntOpenHashMap());
        long[] lastPos = new long[4];
        Arrays.fill(lastPos, Long.MAX_VALUE);
        setField(Level.class, level, "lastChunkPos", lastPos);
        setField(Level.class, level, "lastChunk", new BaseFullChunk[4]);

        return new TestWorld(level, chunkCreations);
    }

    private static Player createPlayer(Level level, long id, double x, double y, double z) throws Exception {
        Player player = mock(Player.class, CALLS_REAL_METHODS);
        initCommonEntityFields(player, level, id);
        setField(Player.class, player, "usedChunks", new Long2BooleanOpenHashMap());
        assertTrue(player.setPosition(new Vector3(x, y, z)));
        return player;
    }

    private static Entity createGenericEntity(Level level, long id, double x, double y, double z) throws Exception {
        Entity entity = mock(Entity.class, CALLS_REAL_METHODS);
        initCommonEntityFields(entity, level, id);
        assertTrue(entity.setPosition(new Vector3(x, y, z)));
        return entity;
    }

    private static Entity createColliderEntity(Level level, long id) throws Exception {
        Entity entity = mock(Entity.class);
        when(entity.getId()).thenReturn(id);
        when(entity.canCollide()).thenReturn(true);
        when(entity.canCollideWith(org.mockito.ArgumentMatchers.any(Entity.class))).thenReturn(true);
        return entity;
    }

    private static void initCommonEntityFields(Entity entity, Level level, long id) throws Exception {
        setField(Entity.class, entity, "id", id);
        setField(Entity.class, entity, "level", level);
        setField(Entity.class, entity, "boundingBox", new SimpleAxisAlignedBB(0, 0, 0, 0, 0, 0));
        setField(Entity.class, entity, "hasSpawned", new Int2ObjectOpenHashMap<Player>());
        setField(Entity.class, entity, "justCreated", false);
        setField(Entity.class, entity, "closed", false);
        setField(Entity.class, entity, "health", 20f);
        setField(Entity.class, entity, "scale", 1f);
        setField(Entity.class, entity, "dataProperties", new EntityMetadata());
        doReturn(0.6f).when(entity).getWidth();
        doReturn(1.8f).when(entity).getHeight();
        doReturn(true).when(entity).isAlive();
    }

    private static void setField(Class<?> owner, Object target, String name, Object value) throws Exception {
        Class<?> current = owner;
        while (current != null) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                field.set(target, value);
                return;
            } catch (NoSuchFieldException ignored) {
                current = current.getSuperclass();
            }
        }
        throw new NoSuchFieldException(owner.getName() + "#" + name);
    }

    private record TestWorld(Level level, AtomicInteger chunkCreations) {
    }

}
