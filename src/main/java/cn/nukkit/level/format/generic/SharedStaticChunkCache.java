package cn.nukkit.level.format.generic;

import cn.nukkit.level.GlobalBlockPaletteInterface.StaticVersion;

import javax.annotation.Nullable;
import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 跨房间共享的纯静态只读区块网络缓存池（按模板 key 隔离）。
 * 仅存放未修改的静态区块编码包，由 Level 结合动态块排除集合及写自动旁路机制保证不被污染。
 */
public final class SharedStaticChunkCache {
    private static final Map<String, SharedStaticChunkCache> POOLS = new ConcurrentHashMap<>();

    private final String key;
    private final ConcurrentHashMap<Long, ChunkCachedData> entries = new ConcurrentHashMap<>();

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
    public static SharedStaticChunkCache getIfPresent(String key) {
        return key == null ? null : POOLS.get(key);
    }

    public static void evict(String key) {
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
        return entries.get(chunkIndex);
    }

    public boolean hasAllVersions(long chunkIndex, Collection<StaticVersion> requiredVersions) {
        ChunkCachedData data = entries.get(chunkIndex);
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
    public boolean putOrUpgrade(long chunkIndex, ChunkCachedData candidate) {
        if (candidate == null || candidate.getPacketCache() == null) {
            return false;
        }
        final boolean[] updated = {false};
        entries.compute(chunkIndex, (k, existing) -> {
            if (existing == null || existing.getPacketCache() == null) {
                updated[0] = true;
                return candidate;
            }
            Set<StaticVersion> existingVersions = existing.getPacketCache().getRequestedVersions();
            Set<StaticVersion> candidateVersions = candidate.getPacketCache().getRequestedVersions();
            if (candidateVersions.containsAll(existingVersions) && candidateVersions.size() > existingVersions.size()) {
                updated[0] = true;
                return candidate;
            }
            if (existingVersions.isEmpty() && !candidateVersions.isEmpty()) {
                updated[0] = true;
                return candidate;
            }
            return existing;
        });
        return updated[0];
    }

    public int size() {
        return entries.size();
    }

    public void clear() {
        entries.clear();
    }
}
