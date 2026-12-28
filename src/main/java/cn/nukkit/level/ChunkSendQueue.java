package cn.nukkit.level;

import cn.nukkit.Player;
import cn.nukkit.level.GlobalBlockPaletteInterface.StaticVersion;
import cn.nukkit.level.format.generic.ChunkPacketCache;
import cn.nukkit.network.protocol.UpdateSubChunkBlocksPacket;
import cn.nukkit.network.protocol.types.BlockChangeEntry;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMaps;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArraySet;
import it.unimi.dsi.fastutil.ints.IntSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import javax.annotation.Nullable;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.Set;

/**
 * 主线程持有，每个视图一份。列从排队到编码完成始终只有一个索引项。
 * 发送前先摘除，发包回调重入时创建的新请求留到下一轮。
 */
final class ChunkSendQueue {
    private final Long2ObjectMap<Column> columns = new Long2ObjectOpenHashMap<>();
    private final ArrayDeque<Column> waiting = new ArrayDeque<>();

    Column enqueue(long index) {
        Column column = columns.get(index);
        if (column == null) {
            column = new Column(index);
            columns.put(index, column);
            waiting.addLast(column);
        }
        return column;
    }

    int size() {
        return columns.size();
    }

    int waitingCount() {
        return waiting.size();
    }

    Column start() {
        Column column = waiting.removeFirst();
        column.started = true;
        return column;
    }

    @Nullable
    Column get(long index) {
        return columns.get(index);
    }

    @Nullable
    Column finish(long index) {
        Column column = columns.get(index);
        return column != null && column.started ? columns.remove(index) : null;
    }

    boolean hasPlayer(long index, Player player) {
        Column column = columns.get(index);
        Waiter waiter = column == null ? null : column.full.get(player.getLoaderId());
        return waiter != null && waiter.player == player && waiter.current();
    }

    enum Retry {
        REVISION,
        FAILURE
    }

    // 版本冲突和编码异常各自只允许一次，不能互相耗尽额度。
    boolean retry(Column column, Retry reason) {
        if (column.discard || !column.started || columns.get(column.index) != column) {
            return false;
        }
        if (reason == Retry.REVISION) {
            if (column.rebuilt) {
                return false;
            }
            column.rebuilt = true;
        } else {
            if (column.recovered) {
                return false;
            }
            column.recovered = true;
            // 失败的快照不会投递，新任务从当前数据开始。
            if (column.rebuilt) {
                for (Waiter waiter : column.full.values()) {
                    waiter.changes = null;
                }
                for (Waiter waiter : column.sub.values()) {
                    waiter.changes = null;
                }
            }
        }
        column.started = false;
        waiting.addLast(column);
        return true;
    }

    @Nullable
    Waiter tracking(long index, Player player) {
        Column column = columns.get(index);
        if (column == null || !column.started || !column.rebuilt) {
            return null;
        }
        int id = player.getLoaderId();
        Waiter waiter = column.sub.get(id);
        if (waiter == null || !waiter.current()) {
            waiter = column.full.get(id);
        }
        return waiter != null && waiter.player == player && waiter.current() ? waiter : null;
    }

    void invalidate() {
        for (Column column : columns.values()) {
            column.discard = true;
        }
    }

    static final class Column {
        final long index;
        private boolean started;
        boolean discard;
        private boolean rebuilt;
        private boolean recovered;

        Int2ObjectMap<Waiter> full = Int2ObjectMaps.emptyMap();
        Int2ObjectMap<Waiter> sub = Int2ObjectMaps.emptyMap();

        // 提交前清除已取消的子请求，避免它们参与协议版本选择。空列可能是静态预热。
        boolean pruneCancelledRequests() {
            if (sub.isEmpty()) {
                return true;
            }
            Iterator<Int2ObjectMap.Entry<Waiter>> iterator = Int2ObjectMaps.fastIterator(sub);
            while (iterator.hasNext()) {
                Waiter waiter = iterator.next().getValue();
                if (!waiter.current() || !waiter.player.hasPendingSubChunkRequest(index)) {
                    iterator.remove();
                }
            }
            return !full.isEmpty() || !sub.isEmpty();
        }

        boolean hasRefresh() {
            for (Waiter waiter : full.values()) {
                if (waiter.refresh && waiter.current()) {
                    return true;
                }
            }
            return false;
        }

        private Column(long index) {
            this.index = index;
        }

        void add(Player player, int dimension, boolean subChunks, boolean refresh) {
            Int2ObjectMap<Waiter> waiters = subChunks ? sub : full;
            if (waiters.isEmpty()) {
                waiters = new Int2ObjectOpenHashMap<>(2);
                if (subChunks) {
                    sub = waiters;
                } else {
                    full = waiters;
                }
            }
            int id = player.getLoaderId();
            Waiter waiter = waiters.get(id);
            if (waiter == null || waiter.player != player || !waiter.current()) {
                waiter = new Waiter(player, refresh, started && rebuilt);
                waiters.put(id, waiter);
            }
            waiter.dimensions.add(dimension);
        }

        void collectVersions(Set<StaticVersion> versions) {
            for (Waiter waiter : full.values()) {
                waiter.addVersion(versions);
            }
            for (Waiter waiter : sub.values()) {
                waiter.addVersion(versions);
            }
        }

        boolean coveredBy(ChunkPacketCache cache) {
            // 只在缺少版本时核对等待者。迟到的真实子区块请求不以整列加载关系为前提。
            for (Waiter waiter : full.values()) {
                if (waiter.needsEncoding(cache) && waiter.player.usedChunks.containsKey(index)) {
                    return false;
                }
            }
            for (Waiter waiter : sub.values()) {
                if (waiter.needsEncoding(cache)) {
                    return false;
                }
            }
            return true;
        }
    }

    static final class Waiter {
        final Player player;
        final IntSet dimensions = new IntArraySet(1);
        final boolean refresh;
        // 中途加入者缺少重建开始以来的部分更新，不能用增量追平过期快照。
        final boolean joinedDuringRebuild;
        private final int epoch;
        @Nullable
        private Int2ObjectMap<SectionChanges> changes;

        Waiter(Player player, boolean refresh, boolean joinedDuringRebuild) {
            this.player = player;
            this.refresh = refresh;
            this.joinedDuringRebuild = joinedDuringRebuild;
            this.epoch = player.getChunkStreamEpoch();
        }

        // 只记录实际发给该等待者的层和方块值。不能用新世界状态重新广播定向更新。
        void remember(int layer, BlockChangeEntry entry) {
            if (changes == null) {
                changes = new Int2ObjectOpenHashMap<>(1);
            }
            changes.computeIfAbsent(entry.y() >> 4, ignored -> new SectionChanges()).put(layer, entry);
        }

        void replay(Level world, long index) {
            if (changes == null) {
                return;
            }
            for (Int2ObjectMap.Entry<SectionChanges> section : changes.int2ObjectEntrySet()) {
                if (!current() || !player.isConnected() || player.getLevel() != world || !player.usedChunks.get(index)) {
                    return;
                }
                player.dataPacket(section.getValue().packet(index, section.getIntKey()));
            }
            changes = null;
        }

        boolean current() {
            return epoch == player.getChunkStreamEpoch();
        }

        private void addVersion(Set<StaticVersion> versions) {
            StaticVersion version = player.getBlockVersion();
            if (version != null) {
                versions.add(version);
            }
        }

        private boolean needsEncoding(ChunkPacketCache cache) {
            StaticVersion version = player.getBlockVersion();
            return version != null && !cache.hasRequested(version) && current() && player.isConnected();
        }
    }

    static final class SectionChanges {
        private final Int2ObjectMap<BlockChangeEntry> primary = new Int2ObjectOpenHashMap<>(1);
        private final Int2ObjectMap<BlockChangeEntry> secondary = new Int2ObjectOpenHashMap<>(1);

        void put(int layer, BlockChangeEntry entry) {
            int position = Level.localBlockHash(entry.x(), entry.y(), entry.z());
            (layer == 0 ? primary : secondary).put(position, entry);
        }

        UpdateSubChunkBlocksPacket packet(long index, int sectionY) {
            UpdateSubChunkBlocksPacket packet = new UpdateSubChunkBlocksPacket();
            packet.subChunkBlockX = Level.getHashX(index) << 4;
            packet.subChunkBlockY = sectionY << 4;
            packet.subChunkBlockZ = Level.getHashZ(index) << 4;
            packet.layer0 = primary.values().toArray(BlockChangeEntry[]::new);
            packet.layer1 = secondary.values().toArray(BlockChangeEntry[]::new);
            return packet;
        }
    }
}
