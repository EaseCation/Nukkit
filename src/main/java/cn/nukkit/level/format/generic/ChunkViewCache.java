package cn.nukkit.level.format.generic;

import cn.nukkit.level.ChunkView;

import javax.annotation.Nullable;

/**
 * 每区块最多两个派生结果。两槽均活跃时，给已有结果一次机会，
 * 本次新结果仅用于投递。冷槽下次可被替换，不保留未入选的视图引用。
 */
public final class ChunkViewCache {
    // 跨房复用的原始编码可能来自另一列，按本地列版本判断有效性。
    final long revision;

    ChunkViewCache(long revision) {
        this.revision = revision;
    }

    public enum Result {
        STORED,
        REPLACED,
        BYPASSED
    }

    @Nullable
    private ChunkView first;
    @Nullable
    private ChunkView second;
    @Nullable
    private ChunkCachedData firstData;
    @Nullable
    private ChunkCachedData secondData;
    private boolean firstUsed;
    private boolean secondUsed;

    @Nullable
    ChunkCachedData get(ChunkView view) {
        if (first == view) {
            firstUsed = true;
            return firstData;
        }
        if (second == view) {
            secondUsed = true;
            return secondData;
        }
        return null;
    }

    Result put(ChunkView view, ChunkCachedData data) {
        if (first == view) {
            firstData = data;
            firstUsed = true;
            return Result.STORED;
        }
        if (second == view) {
            secondData = data;
            secondUsed = true;
            return Result.STORED;
        }
        boolean full = first != null && second != null;
        if (full && firstUsed && secondUsed) {
            firstUsed = secondUsed = false;
            return Result.BYPASSED;
        }
        if (first == null || (full && !firstUsed)) {
            first = view;
            firstData = data;
            firstUsed = true;
        } else {
            second = view;
            secondData = data;
            secondUsed = true;
        }
        return full ? Result.REPLACED : Result.STORED;
    }

    boolean remove(ChunkView view) {
        if (first == view) {
            first = null;
            firstData = null;
        } else if (second == view) {
            second = null;
            secondData = null;
        }
        return first == null && second == null;
    }
}
