package cn.nukkit.level;

import cn.nukkit.Player;
import cn.nukkit.level.GlobalBlockPaletteInterface.StaticVersion;
import cn.nukkit.level.format.generic.ChunkPacketCache;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMaps;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArraySet;
import it.unimi.dsi.fastutil.ints.IntSet;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import javax.annotation.Nullable;
import java.util.ArrayDeque;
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
        return waiter != null && waiter.player() == player && waiter.current();
    }

    // 每轮最多重建一次。已作废的列必须按当前选择重新分派，不能重启旧任务。
    boolean retry(Column column) {
        if (column.retried || column.discard || !column.started || columns.get(column.index) != column) {
            return false;
        }
        column.retried = true;
        column.started = false;
        waiting.addLast(column);
        return true;
    }

    void recordChange(long index, int position) {
        Column column = columns.get(index);
        if (column != null && column.started && column.retried) {
            if (column.changes == null) {
                column.changes = new IntOpenHashSet();
            }
            column.changes.add(position);
        }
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
        private boolean retried;
        @Nullable
        IntSet changes;

        boolean hasRefresh() {
            for (Waiter waiter : full.values()) {
                if (waiter.refresh() && waiter.current()) {
                    return true;
                }
            }
            return false;
        }

        Int2ObjectMap<Waiter> full = Int2ObjectMaps.emptyMap();
        Int2ObjectMap<Waiter> sub = Int2ObjectMaps.emptyMap();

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
            if (waiter == null || waiter.player() != player || !waiter.current()) {
                waiter = new Waiter(player, new IntArraySet(1), refresh, player.getChunkStreamEpoch());
                waiters.put(id, waiter);
            }
            waiter.dimensions().add(dimension);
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
            for (Waiter waiter : full.values()) {
                if (!waiter.coveredBy(cache)) {
                    return false;
                }
            }
            for (Waiter waiter : sub.values()) {
                if (!waiter.coveredBy(cache)) {
                    return false;
                }
            }
            return true;
        }
    }

    record Waiter(Player player, IntSet dimensions, boolean refresh, int epoch) {
        boolean current() {
            return epoch == player.getChunkStreamEpoch();
        }

        private void addVersion(Set<StaticVersion> versions) {
            StaticVersion version = player.getBlockVersion();
            if (version != null) {
                versions.add(version);
            }
        }

        private boolean coveredBy(ChunkPacketCache cache) {
            StaticVersion version = player.getBlockVersion();
            return version == null || cache.hasRequested(version);
        }
    }
}
