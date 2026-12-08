package cn.nukkit.level.format.generic;

import cn.nukkit.level.GlobalBlockPaletteInterface.StaticVersion;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import javax.annotation.Nullable;
import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * 跨房间共享的纯静态只读区块网络缓存池（按模板 key 隔离）。
 * 仅存放未修改的静态区块编码包，由 Level 结合动态块排除集合及写自动旁路机制保证不被污染。
 */
public final class SharedStaticChunkCache {
    private static final Map<String, SharedStaticChunkCache> POOLS = new ConcurrentHashMap<>();

    private final String key;
    private final Long2ObjectMap<ChunkCachedData> entries = new Long2ObjectOpenHashMap<>();
    private final ReadWriteLock lock = new ReentrantReadWriteLock();

    private SharedStaticChunkCache(String key) {
        this.key = key;
    }

    public static SharedStaticChunkCache getOrCreate(String key) {
        Objects.requireNonNull(key, "key");
        if (key.isEmpty()) {
            throw new IllegalArgumentException("SharedStaticChunkCache key must not be empty");
        }
        return POOLS.computeIfAbsent(key, SharedStaticChunkCache::new);
    }

    @Nullable
    public static SharedStaticChunkCache getIfPresent(@Nullable String key) {
        return key == null ? null : POOLS.get(key);
    }

    public static void evict(@Nullable String key) {
        if (key == null) {
            return;
        }
        SharedStaticChunkCache removed = POOLS.remove(key);
        if (removed != null) {
            removed.clear();
        }
    }

    public String getKey() {
        return key;
    }

    @Nullable
    public ChunkCachedData get(long chunkIndex) {
        Lock readLock = lock.readLock();
        readLock.lock();
        try {
            return entries.get(chunkIndex);
        } finally {
            readLock.unlock();
        }
    }

    public boolean hasAllVersions(long chunkIndex, @Nullable Collection<StaticVersion> requiredVersions) {
        ChunkCachedData data = get(chunkIndex);
        if (data == null) {
            return false;
        }
        ChunkPacketCache packetCache = data.getPacketCache();
        if (packetCache == null) {
            return false;
        }
        if (requiredVersions == null || requiredVersions.isEmpty()) {
            return true;
        }
        for (StaticVersion version : requiredVersions) {
            if (!packetCache.hasRequested(version)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 仅在尚未缓存或新缓存覆盖的协议版本集合不退化时写入，防止多版本并发编码相互覆盖丢失版本。
     */
    public boolean putOrUpgrade(long chunkIndex, @Nullable ChunkCachedData candidate) {
        if (candidate == null || candidate.getPacketCache() == null) {
            return false;
        }
        Lock writeLock = lock.writeLock();
        writeLock.lock();
        try {
            ChunkCachedData existing = entries.get(chunkIndex);
            if (existing == null || existing.getPacketCache() == null) {
                entries.put(chunkIndex, candidate);
                return true;
            }
            Set<StaticVersion> existingVersions = existing.getPacketCache().getRequestedVersions();
            Set<StaticVersion> candidateVersions = candidate.getPacketCache().getRequestedVersions();
            if (candidateVersions.containsAll(existingVersions) && candidateVersions.size() > existingVersions.size()) {
                entries.put(chunkIndex, candidate);
                return true;
            }
            if (existingVersions.isEmpty() && !candidateVersions.isEmpty()) {
                entries.put(chunkIndex, candidate);
                return true;
            }
            return false;
        } finally {
            writeLock.unlock();
        }
    }

    public int size() {
        Lock readLock = lock.readLock();
        readLock.lock();
        try {
            return entries.size();
        } finally {
            readLock.unlock();
        }
    }

    public void clear() {
        Lock writeLock = lock.writeLock();
        writeLock.lock();
        try {
            entries.clear();
        } finally {
            writeLock.unlock();
        }
    }
}
