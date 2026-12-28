package cn.nukkit.level.format;

import cn.nukkit.level.ChunkView;
import cn.nukkit.level.GameRules;
import cn.nukkit.level.HeightRange;
import cn.nukkit.level.Level;
import cn.nukkit.level.format.LevelProviderManager.LevelProviderHandle;
import cn.nukkit.level.format.generic.BaseFullChunk;
import cn.nukkit.level.generator.Generator;
import cn.nukkit.level.generator.GeneratorOptions;
import cn.nukkit.math.Vector3;
import cn.nukkit.math.Vector3f;
import cn.nukkit.scheduler.AsyncTask;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;

import javax.annotation.Nullable;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/**
 * author: MagicDroidX
 * Nukkit Project
 */
public interface LevelProvider {
    byte ORDER_YZX = 0;
    byte ORDER_ZXY = 1;

    LevelProviderHandle getHandle();

    AsyncTask requestChunkTask(int X, int Z);

    /**
     * 按观察者方块视图生成区块网络数据；视图为空时与 {@link #requestChunkTask(int, int)} 相同。
     * 不支持视图的格式拒绝该任务，避免将异步回调结算到其他队列。
     */
    default AsyncTask requestChunkTask(int x, int z, @Nullable ChunkView view) {
        return view == null ? requestChunkTask(x, z) : null;
    }

    String getPath();

    Class<? extends Generator> getGenerator();

    Map<String, Object> getGeneratorOptions();

    BaseFullChunk getLoadedChunk(int X, int Z);

    BaseFullChunk getLoadedChunk(long hash);

    BaseFullChunk getChunk(int X, int Z);

    BaseFullChunk getChunk(int X, int Z, boolean create);

    BaseFullChunk getEmptyChunk(int x, int z);

    void saveChunks();

    void saveChunk(int X, int Z);

    void saveChunk(int X, int Z, FullChunk chunk);

    default void unloadChunks() {
        unloadChunks(true);
    }

    void unloadChunks(boolean save);

    boolean loadChunk(int X, int Z);

    boolean loadChunk(int X, int Z, boolean create);

    boolean unloadChunk(int X, int Z);

    boolean unloadChunk(int X, int Z, boolean safe);

    boolean isChunkGenerated(int X, int Z);

    boolean isChunkPopulated(int X, int Z);

    boolean isChunkLoaded(int X, int Z);

    boolean isChunkLoaded(long hash);

    void setChunk(int chunkX, int chunkZ, FullChunk chunk);

    String getName();

    boolean isRaining();

    void setRaining(boolean raining);

    int getRainTime();

    void setRainTime(int rainTime);

    boolean isThundering();

    void setThundering(boolean thundering);

    int getThunderTime();

    void setThunderTime(int thunderTime);

    long getCurrentTick();

    void setCurrentTick(long currentTick);

    long getTime();

    void setTime(long value);

    long getSeed();

    void setSeed(long value);

    Vector3 getSpawn();

    void setSpawn(Vector3 pos);

    Map<Long, ? extends FullChunk> getLoadedChunks();

    Long2ObjectMap<? extends FullChunk> getLoadedChunksUnsafe();

    void doGarbageCollection();

    default void doGarbageCollection(long time) {

    }

    Level getLevel();

    CompletableFuture<Void> close();

    void saveLevelData();

    void updateLevelName(String name);

    GameRules getGamerules();

    void setGameRules(GameRules rules);

    default void forEachChunks(Predicate<FullChunk> action) {
        forEachChunks(action, false);
    }

    void forEachChunks(Predicate<FullChunk> action, boolean skipCorrupted);

    void setSaveChunksOnClose(boolean save);

    default void setAsyncClose(boolean async) {
    }

    HeightRange getHeightRange();

    GeneratorOptions getWorldGeneratorOptions();

    default String[] getDynamicPropertyIds(String module) {
        return new String[0];
    }

    default boolean hasDynamicProperty(String module, String name) {
        return false;
    }

    default double getDynamicPropertyDouble(String module, String name) {
        return getDynamicPropertyDouble(module, name, 0);
    }

    default double getDynamicPropertyDouble(String module, String name, double defaultValue) {
        return defaultValue;
    }

    default boolean getDynamicPropertyBoolean(String module, String name) {
        return getDynamicPropertyBoolean(module, name, false);
    }

    default boolean getDynamicPropertyBoolean(String module, String name, boolean defaultValue) {
        return defaultValue;
    }

    default String getDynamicPropertyString(String module, String name) {
        return getDynamicPropertyString(module, name, "");
    }

    default String getDynamicPropertyString(String module, String name, String defaultValue) {
        return defaultValue;
    }

    default Vector3f getDynamicPropertyVector3f(String module, String name) {
        return getDynamicPropertyVector3f(module, name, new Vector3f());
    }

    default Vector3f getDynamicPropertyVector3f(String module, String name, Vector3f defaultValue) {
        return defaultValue;
    }

    default void setDynamicProperty(String module, String name, double value) {
    }

    default void setDynamicProperty(String module, String name, boolean value) {
    }

    default void setDynamicProperty(String module, String name, String value) {
    }

    default void setDynamicProperty(String module, String name, Vector3f value) {
    }

    default void clearDynamicProperty(String module, String name) {
    }

    default void clearDynamicProperties(String module) {
    }

    default void clearDynamicProperties() {
    }
}
