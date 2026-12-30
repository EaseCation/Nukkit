package cn.nukkit.level.format.generic;

import cn.nukkit.level.BlockView;

import javax.annotation.Nullable;

public class ChunkCachedData {
    private final int subChunkCount;
    private final byte[] heightMapType;
    private final byte[][] heightMapData;
    private final boolean[] emptySection;
    private final ChunkBlobCache blobCache;
    @Nullable
    private final ChunkPacketCache packetCache;
    private final long networkRevision;
    @Nullable
    private final BlockView blockView;
    /**
     * 按 {@link #blockView} 替换后的数据，与原版数据来自同一个网络版本号，一起缓存、一起失效
     */
    @Nullable
    private final ChunkCachedData blockViewData;

    public ChunkCachedData(int subChunkCount, byte[] heightMapType, byte[][] heightMapData, boolean[] emptySection, ChunkBlobCache blobCache, @Nullable ChunkPacketCache packetCache, long networkRevision) {
        this(subChunkCount, heightMapType, heightMapData, emptySection, blobCache, packetCache, networkRevision, null, null);
    }

    private ChunkCachedData(int subChunkCount, byte[] heightMapType, byte[][] heightMapData, boolean[] emptySection, ChunkBlobCache blobCache, @Nullable ChunkPacketCache packetCache, long networkRevision, @Nullable BlockView blockView, @Nullable ChunkCachedData blockViewData) {
        this.subChunkCount = subChunkCount;
        this.heightMapType = heightMapType;
        this.heightMapData = heightMapData;
        this.emptySection = emptySection;
        this.blobCache = blobCache;
        this.packetCache = packetCache;
        this.networkRevision = networkRevision;
        this.blockView = blockView;
        this.blockViewData = blockViewData;
    }

    /**
     * 附带另一种方块视图的数据，原版内容直接共用。两个参数都为空时去掉已附带的视图数据。
     */
    ChunkCachedData withBlockView(@Nullable BlockView view, @Nullable ChunkCachedData viewData) {
        return new ChunkCachedData(subChunkCount, heightMapType, heightMapData, emptySection, blobCache, packetCache, networkRevision, view, viewData);
    }

    /**
     * @param view 玩家的方块视图，为空时返回原版数据
     * @return 没有为该视图编码过时返回空
     */
    @Nullable
    public ChunkCachedData forView(@Nullable BlockView view) {
        if (view == null) {
            return this;
        }
        return view == blockView ? blockViewData : null;
    }

    public int getSubChunkCount() {
        return subChunkCount;
    }

    public byte[] getHeightMapType() {
        return heightMapType;
    }

    public byte[][] getHeightMapData() {
        return heightMapData;
    }

    public boolean[] getEmptySection() {
        return emptySection;
    }

    public ChunkBlobCache getBlobCache() {
        return blobCache;
    }

    @Nullable
    public ChunkPacketCache getPacketCache() {
        return packetCache;
    }

    /**
     * 生成这份数据时区块的网络版本号。
     * 与区块当前的 {@link BaseFullChunk#getNetworkRevision()} 不一致时，说明这份数据已经过期。
     */
    public long getNetworkRevision() {
        return networkRevision;
    }
}
