package cn.nukkit.level.format.generic;

import cn.nukkit.Server;
import cn.nukkit.blockentity.BlockEntity;
import cn.nukkit.blockentity.BlockEntitySpawnable;
import cn.nukkit.level.BlockView;
import cn.nukkit.level.GlobalBlockPalette;
import cn.nukkit.level.GlobalBlockPaletteInterface.StaticVersion;
import cn.nukkit.level.HeightRange;
import cn.nukkit.level.Level;
import cn.nukkit.level.format.Chunk;
import cn.nukkit.level.format.ChunkSection;
import cn.nukkit.level.format.LevelProvider;
import cn.nukkit.nbt.NBTIO;
import cn.nukkit.nbt.tag.CompoundTag;
import cn.nukkit.network.Compressor;
import cn.nukkit.network.protocol.*;
import cn.nukkit.scheduler.AsyncTask;
import cn.nukkit.utils.BinaryStream;
import cn.nukkit.utils.Hash;
import it.unimi.dsi.fastutil.bytes.ByteArrayList;
import it.unimi.dsi.fastutil.bytes.ByteList;
import it.unimi.dsi.fastutil.ints.IntLists;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongList;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import lombok.extern.log4j.Log4j2;

import javax.annotation.Nullable;
import java.io.IOException;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import static cn.nukkit.level.format.leveldb.LevelDbConstants.*;

@Log4j2
public class ChunkRequestTask extends AsyncTask<Void> {
    private static final EnumSet<StaticVersion> PRELOAD_VERSIONS = EnumSet.noneOf(StaticVersion.class);

    private static final byte[] EMPTY = new byte[0];

    private final long networkRevision;
    private final Chunk chunk;
    private final int chunkX;
    private final int chunkZ;
    private final HeightRange heightRange;
    private final short[] heightmap;
    private final boolean[] borders;
    private final BlockEntity[] blockEntities;
    private final Level level;
    private final Set<StaticVersion> requestedVersions;

    private final boolean cacheChunks;
    /**
     * 当前仍然有效且已覆盖全部所需协议版本的原版编码，不为空时本次只补编备用视图
     */
    @Nullable
    private final ChunkCachedData reusableData;
    @Nullable
    private final BlockView blockView;
    /**
     * 需要备用视图的协议版本，为空时不编码备用视图
     */
    private final Set<StaticVersion> blockViewVersions = EnumSet.noneOf(StaticVersion.class);

    private ChunkCachedData chunkCachedData;
    @Nullable
    private ChunkPayloads payloads;
    @Nullable
    private ChunkPayloads blockViewPayloads;

    public ChunkRequestTask(Chunk chunk) {
        this.chunk = chunk;
        chunkX = chunk.getX();
        chunkZ = chunk.getZ();
        heightRange = chunk.getHeightRange();
        blockEntities = chunk.getBlockEntities().values().toArray(new BlockEntity[0]);
        heightmap = chunk.getHeightmap().clone();
        borders = chunk.getBorders().clone();
        LevelProvider provider = chunk.getProvider();
        level = provider.getLevel();
        this.requestedVersions = EnumSet.copyOf(PRELOAD_VERSIONS);
        this.requestedVersions.addAll(level.getRequestChunkVersions().keySet());
        level.collectExtraChunkRequestVersions(chunkX, chunkZ, this.requestedVersions);
        networkRevision = chunk.getNetworkRevision();
        cacheChunks = level.isCacheChunks();
        blockView = level.getBlockView();
        reusableData = blockView != null ? prepareBlockView() : null;
    }

    /**
     * 收集需要备用视图的协议版本，并检查当前缓存的原版编码能否直接复用。
     */
    @Nullable
    private ChunkCachedData prepareBlockView() {
        level.collectBlockViewRequestVersions(chunkX, chunkZ, blockViewVersions);

        ChunkCachedData cached = chunk instanceof BaseFullChunk fullChunk ? fullChunk.getCachedData() : null;
        if (cached != null && (cached.getPacketCache() == null || cached.getNetworkRevision() != networkRevision)) {
            cached = null;
        }
        ChunkCachedData cachedView = cached != null ? cached.forView(blockView) : null;
        if (cachedView != null && cachedView.getPacketCache() != null) {
            // 新数据会整体替换当前缓存，不能丢掉已有的版本
            blockViewVersions.addAll(cachedView.getPacketCache().getRequestedVersions());
        }

        // 区块不受视图影响时直接复用原版编码，因此原版编码必须包含备用视图的全部版本
        requestedVersions.addAll(blockViewVersions);
        if (cached == null || !cacheChunks || blockViewVersions.isEmpty()
                || !cached.getPacketCache().getRequestedVersions().containsAll(requestedVersions)) {
            return null;
        }
        return cached.withBlockView(null, null);
    }

    @Override
    public void onRun() {
        try {
            ChunkSection[] sections = chunk.getSections();
            boolean encodeView = !blockViewVersions.isEmpty();
            // 任务开始前区块已被修改时，旧编码不能再发给修改之后才请求的玩家
            boolean reusable = reusableData != null && chunk.getNetworkRevision() == networkRevision;
            ColumnData column = reusable ? null : encodeColumn(sections);
            EncodedChunk original = reusable ? new EncodedChunk(reusableData, null) : encodeChunk(sections, column, heightmap, null, requestedVersions);
            payloads = original.payloads();
            if (!encodeView) {
                chunkCachedData = original.data();
                return;
            }

            EncodedChunk replaced = encodeBlockView(sections, column, original);
            blockViewPayloads = replaced.payloads();
            chunkCachedData = original.data().withBlockView(blockView, replaced.data());
        } catch (Exception e) {
            log.warn("Chunk network serialization failed: [{},{}] {}", chunkX, chunkZ, level.getFolderName(), e);
        }
    }

    /**
     * 备用视图编码失败时退回原版数据，不影响同一列的其他玩家。区块下次变化后会重新编码。
     */
    private EncodedChunk encodeBlockView(ChunkSection[] sections, @Nullable ColumnData column, EncodedChunk original) {
        try {
            // 区块可能在编码期间被修改，必须在原版编码之后判断，否则刚放下的方块会以原样进入视图数据
            if (isUnchangedByView(sections)) {
                return original;
            }
            return encodeChunk(sections, column == null ? encodeColumn(sections) : column, createViewHeightmap(sections), blockView, blockViewVersions);
        } catch (Exception e) {
            log.error("Block view serialization failed, original blocks will be sent: [{},{}] {}", chunkX, chunkZ, level.getFolderName(), e);
            return original;
        }
    }

    private boolean isUnchangedByView(ChunkSection[] sections) {
        for (int chunkY = heightRange.getMinChunkY(); chunkY < heightRange.getMaxChunkY(); chunkY++) {
            if (!sections[Level.subChunkYtoIndex(chunkY)].isUnchangedBy(blockView)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 只有遮光情况变化时才重新计算整列高度图，不修改区块自身的高度图。
     */
    private short[] createViewHeightmap(ChunkSection[] sections) {
        int minChunkY = heightRange.getMinChunkY();
        int maxChunkY = heightRange.getMaxChunkY();
        boolean changed = false;
        for (int chunkY = minChunkY; chunkY < maxChunkY && !changed; chunkY++) {
            changed = sections[Level.subChunkYtoIndex(chunkY)].changesLightBlocking(blockView);
        }
        if (!changed) {
            return heightmap;
        }

        int[] highestY = new int[SUB_CHUNK_2D_SIZE];
        Arrays.fill(highestY, Integer.MIN_VALUE);
        int remaining = SUB_CHUNK_2D_SIZE;
        for (int chunkY = maxChunkY - 1; chunkY >= minChunkY && remaining > 0; chunkY--) {
            remaining = sections[Level.subChunkYtoIndex(chunkY)].fillHighestLightBlockingY(highestY, remaining, chunkY << 4, blockView);
        }
        short[] result = new short[SUB_CHUNK_2D_SIZE];
        for (int i = 0; i < SUB_CHUNK_2D_SIZE; i++) {
            // 与区块自身的高度图一致：没有遮光方块的列为 0
            result[i] = highestY[i] == Integer.MIN_VALUE ? 0 : (short) Level.yToIndex(highestY[i] + 1, heightRange.getYIndexOffset());
        }
        return result;
    }

    /**
     * 编码与方块视图无关的部分：群系、方块实体、边界方块，以及需要下发的区段数量。
     */
    private ColumnData encodeColumn(ChunkSection[] sections) {
        int minChunkY = heightRange.getMinChunkY();
        int maxChunkY = heightRange.getMaxChunkY();
        int chunkYIndexOffset = heightRange.getChunkYIndexOffset();

        BinaryStream stream = new BinaryStream(1024);

        chunk.writeBiomeTo(stream, true, IntLists.emptyList());
        byte[] biome = stream.getBuffer();

        stream.reuse();
        chunk.writeBiomeTo(stream, true, null);
        byte[] biomeLegacy = stream.getBuffer();

        int cnt = 0;
        int topChunkY = maxChunkY - 1;
        for (; topChunkY >= minChunkY; topChunkY--) {
            if (!sections[Level.subChunkYtoIndex(topChunkY)].isEmpty()) {
                cnt = topChunkY - minChunkY + 1;
                break;
            }
        }
        int count = cnt;

        boolean emptyChunk = count == 0;
        byte[][] subChunkBlockEntities = new byte[count][];
        byte[] fullChunkBlockEntities = EMPTY;
        Arrays.fill(subChunkBlockEntities, EMPTY);
        if (!emptyChunk && blockEntities.length != 0) {
            stream.reuse();
            List<CompoundTag>[] tagLists = new List[count];

            for (BlockEntity blockEntity : blockEntities) {
                if (blockEntity instanceof BlockEntitySpawnable) {
                    if (blockEntity.isClosed()) {
                        continue;
                    }
                    int subChunkY = blockEntity.getSubChunkY();
                    int subChunkIndex = Level.yToIndex(subChunkY, chunkYIndexOffset);
                    if (subChunkIndex >= tagLists.length) {
                        continue;
                    }
                    List<CompoundTag> tagList = tagLists[subChunkIndex];
                    if (tagList == null) {
                        tagList = new ObjectArrayList<>();
                        tagLists[subChunkIndex] = tagList;
                    }
                    CompoundTag nbt = ((BlockEntitySpawnable) blockEntity).getSpawnCompound(true);
                    if (nbt.isEmpty()) {
                        continue;
                    }
                    tagList.add(nbt);
                }
            }

            for (int i = 0; i < count; i++) {
                List<CompoundTag> tagList = tagLists[i];
                if (tagList == null) {
                    continue;
                }

                byte[] data;
                try {
                    data = NBTIO.write(tagList, ByteOrder.LITTLE_ENDIAN, true);
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
                subChunkBlockEntities[i] = data;

                stream.put(data);
            }

            fullChunkBlockEntities = stream.getBuffer();
        }

        ByteList borderBlockIndexes = new ByteArrayList();
        for (int i = 0; i < borders.length; i++) {
            if (borders[i]) {
                borderBlockIndexes.add((byte) i);
            }
        }
        byte[] validBorderBlocks = borderBlockIndexes.size() != SUB_CHUNK_2D_SIZE ? borderBlockIndexes.toByteArray() : new byte[0]; // vanilla bug :(
        stream.reuse();
        stream.putByte(validBorderBlocks.length);
        stream.put(validBorderBlocks);
        byte[] borderBlocks = stream.getBuffer();

        return new ColumnData(count, biome, biomeLegacy, subChunkBlockEntities, fullChunkBlockEntities, borderBlocks);
    }

    /**
     * 编码一份完整的区块网络数据。
     *
     * @param view 为空时编码原方块
     */
    private EncodedChunk encodeChunk(ChunkSection[] sections, ColumnData column, short[] columnHeights, @Nullable BlockView view, Set<StaticVersion> versions) {
        int minChunkY = heightRange.getMinChunkY();
        int chunkYIndexOffset = heightRange.getChunkYIndexOffset();
        int yIndexOffset = heightRange.getYIndexOffset();
        int count = column.count();
        byte[] biome = column.biome();
        byte[] biomeLegacy = column.biomeLegacy();
        byte[][] subChunkBlockEntities = column.subChunkBlockEntities();
        byte[] fullChunkBlockEntities = column.fullChunkBlockEntities();
        byte[] borderBlocks = column.borderBlocks();

        BinaryStream stream = new BinaryStream(1024);
        boolean[] emptySection = new boolean[count];
        byte[] heightmapType = new byte[count];
        byte[][] heightmapData = new byte[count][];

        for (int chunkY = minChunkY; chunkY < minChunkY + count; chunkY++) {
            int index = Level.yToIndex(chunkY, chunkYIndexOffset);
            int minY = chunkY << 4;
            int maxY = ((chunkY + 1) << 4) - 1;
            int tooLowCount = 0;
            int tooHighCount = 0;
            byte[] subChunkHeightmap = new byte[SUB_CHUNK_2D_SIZE];
            for (int i = 0; i < SUB_CHUNK_2D_SIZE; i++) {
                int height = Level.indexToY(columnHeights[i], yIndexOffset);
                if (height < minY) {
                    subChunkHeightmap[i] = -1;
                    ++tooLowCount;
                } else if (height > maxY) {
                    subChunkHeightmap[i] = 0xf + 1;
                    ++tooHighCount;
                } else {
                    subChunkHeightmap[i] = (byte) (height & 0xf);
                }
            }
            if (tooLowCount == SUB_CHUNK_2D_SIZE) {
                heightmapType[index] = SubChunkPacket.HEIGHT_MAP_TYPE_ALL_TOO_LOW;
            } else if (tooHighCount == SUB_CHUNK_2D_SIZE) {
                heightmapType[index] = SubChunkPacket.HEIGHT_MAP_TYPE_ALL_TOO_HIGH;
            } else {
                heightmapType[index] = SubChunkPacket.HEIGHT_MAP_TYPE_HAS_DATA;
                heightmapData[index] = subChunkHeightmap;
            }
        }

        int blobCount = count + 1; // N subChunks + 1 biome
        Long2ObjectMap<byte[]> blobs = new Long2ObjectOpenHashMap<>(blobCount);
        LongList blobIds = new LongArrayList(blobCount);

        Long2ObjectMap<byte[]> blobsLegacy = new Long2ObjectOpenHashMap<>(blobCount);
        LongList blobIdsLegacy = new LongArrayList(blobCount);

        for (int chunkY = minChunkY; chunkY < minChunkY + count; chunkY++) {
            stream.reuse();
            emptySection[Level.yToIndex(chunkY, chunkYIndexOffset)] = sections[Level.subChunkYtoIndex(chunkY)]
                    .writeToCache(stream, view);
            byte[] subChunk = stream.getBuffer();

            long hash = Hash.xxh64(subChunk);
            blobIds.add(hash);
            blobs.put(hash, subChunk);
        }
        blobsLegacy.putAll(blobs);
        blobIdsLegacy.addAll(blobIds);

        long hash = Hash.xxh64(biome);
        blobIds.add(hash);
        blobs.put(hash, biome);

        long hashLegacy = Hash.xxh64(biomeLegacy);
        blobIdsLegacy.add(hashLegacy);
        blobsLegacy.put(hashLegacy, biomeLegacy);

        stream.reuse();
        stream.put(borderBlocks);
        stream.put(fullChunkBlockEntities);
        byte[] cacheModeFullChunkPayload = stream.getBuffer(); // borderBlocks + blockEntities

        stream.reuse();
        stream.put(biome);
        stream.put(borderBlocks);
        byte[] subRequestModeFullChunkPayload = stream.getBuffer(); // biome + borderBlocks. (without cache)

        stream.reuse();
        stream.put(biomeLegacy);
        stream.put(borderBlocks);
        byte[] subRequestModeFullChunkPayloadLegacy = stream.getBuffer();

        Map<StaticVersion, byte[]> fullChunkPayloads = new EnumMap<>(StaticVersion.class);
        Map<StaticVersion, byte[][]> subChunkPayloads = new EnumMap<>(StaticVersion.class);
        for (StaticVersion version : versions) {
            boolean available = GlobalBlockPalette.getStaticBlockPalette(version) != null;
            byte[][] blockStorages = new byte[count][];
            stream.reuse();
            for (int chunkY = minChunkY; chunkY < minChunkY + count; chunkY++) {
                int mark = stream.getCount();
                if (available) {
                    sections[Level.subChunkYtoIndex(chunkY)].writeTo(stream, version, view);
                } else {
                    stream.putByte(8); // version
                    stream.putByte(0); // empty
                }
                blockStorages[Level.yToIndex(chunkY, chunkYIndexOffset)] = stream.getBuffer(mark);
            }
            stream.put(version.getProtocol() >= StaticVersion.V1_21_40.getProtocol() ? biome : biomeLegacy);
            stream.put(borderBlocks);
            stream.put(fullChunkBlockEntities);
            fullChunkPayloads.put(version, stream.getBuffer());

            if (fullChunkBlockEntities.length != 0) {
                for (int i = 0; i < count; i++) {
                    byte[] blockEntityData = subChunkBlockEntities[i];
                    if (blockEntityData.length == 0) {
                        continue;
                    }
                    byte[] blockStorage = blockStorages[i];

                    stream.reuse();
                    stream.put(blockStorage);
                    stream.put(blockEntityData);
                    blockStorages[i] = stream.getBuffer(); // subChunkBlocks + subChunkBlockEntities
                }
            }

            subChunkPayloads.put(version, blockStorages);
        }

        ChunkPayloads payloads = new ChunkPayloads(fullChunkPayloads, subRequestModeFullChunkPayload, subRequestModeFullChunkPayloadLegacy, subChunkPayloads);
        ChunkPacketCache packetCache = cacheChunks ? createPacketCache(count, heightmapType, heightmapData, emptySection, payloads, versions) : null;
        ChunkBlobCache blobCache = new ChunkBlobCache(blobIds.toLongArray(), blobs, blobIdsLegacy.toLongArray(), blobsLegacy, cacheModeFullChunkPayload, borderBlocks, subChunkBlockEntities);
        return new EncodedChunk(new ChunkCachedData(count, heightmapType, heightmapData, emptySection, blobCache, packetCache, networkRevision), payloads);
    }

    private ChunkPacketCache createPacketCache(int count, byte[] heightmapType, byte[][] heightmapData, boolean[] emptySection, ChunkPayloads payloads, Set<StaticVersion> versions) {
        int chunkYIndexOffset = heightRange.getChunkYIndexOffset();
        Map<StaticVersion, BatchPacket> packets = new EnumMap<>(StaticVersion.class);
        Map<StaticVersion, LevelChunkPacket12060> packetsUncompressed = new EnumMap<>(StaticVersion.class);
        Map<StaticVersion, BatchPacket[]> subPackets = new EnumMap<>(StaticVersion.class);
        Map<StaticVersion, SubChunkPacket[]> subPacketsUncompressed = new EnumMap<>(StaticVersion.class);

        payloads.fullChunkPayloads().forEach((version, payload) -> {
            Supplier<SubChunkPacket> subChunkPacketFactory = version.getProtocol() >= StaticVersion.V1_21_90.getProtocol() ? SubChunkPacket12190::new : SubChunkPacket11810::new;
            byte[][] subChunkData = payloads.subChunkPayloads().get(version);
            BatchPacket[] compressed = new BatchPacket[count];
            SubChunkPacket[] uncompressed = new SubChunkPacket[count];
            for (int i = 0; i < count; i++) {
                SubChunkPacket packet = subChunkPacketFactory.get();
                if (emptySection[i]) {
                    packet.requestResult = SubChunkPacket.REQUEST_RESULT_SUCCESS_ALL_AIR;
                }
                compressed[i] = level.getSubChunkCacheFromData(Compressor.byProtocol(version.getProtocol()), packet, chunkX, Level.indexToY(i, chunkYIndexOffset), chunkZ, subChunkData[i], heightmapType[i], heightmapData[i]);
                packet.renderHeightMapType = SubChunkPacket.HEIGHT_MAP_TYPE_ALL_COPIED;
                packet.setBuffer(null, 0); // release buffer
                uncompressed[i] = packet;
            }
            subPackets.put(version, compressed);
            subPacketsUncompressed.put(version, uncompressed);

            if (version.getProtocol() >= StaticVersion.V1_20_60.getProtocol()) {
                LevelChunkPacket12060 packet = new LevelChunkPacket12060();
                packet.chunkX = chunkX;
                packet.chunkZ = chunkZ;
                packet.dimension = level.getDimension().getId();
                packet.subChunkCount = count;
                packet.subChunkRequestLimit = 0;
                packet.data = payload;
                packet.setBuffer(null, 0);
                packetsUncompressed.put(version, packet);
            } else {
                packets.put(version, level.getChunkCacheFromData(Compressor.byProtocol(version.getProtocol()), chunkX, chunkZ, count, payload));
            }
        });

        LevelChunkPacket12060 uncompressed = new LevelChunkPacket12060();
        uncompressed.chunkX = chunkX;
        uncompressed.chunkZ = chunkZ;
        uncompressed.dimension = level.getDimension().getId();
        uncompressed.subChunkCount = LevelChunkPacket.CLIENT_REQUEST_TRUNCATED_COLUMN_FAKE_COUNT;
        uncompressed.subChunkRequestLimit = count;
        uncompressed.data = payloads.subRequestModeFullChunkPayload();
        uncompressed.setBuffer(null, 0);

        LevelChunkPacket12060 uncompressedLegacy = new LevelChunkPacket12060();
        uncompressedLegacy.chunkX = chunkX;
        uncompressedLegacy.chunkZ = chunkZ;
        uncompressedLegacy.dimension = level.getDimension().getId();
        uncompressedLegacy.subChunkCount = LevelChunkPacket.CLIENT_REQUEST_TRUNCATED_COLUMN_FAKE_COUNT;
        uncompressedLegacy.subChunkRequestLimit = count;
        uncompressedLegacy.data = payloads.subRequestModeFullChunkPayloadLegacy();
        uncompressedLegacy.setBuffer(null, 0);

        return new ChunkPacketCache(
                packets,
                packetsUncompressed,
                level.getChunkCacheFromData(level.getServer().getCompressor(), chunkX, chunkZ, LevelChunkPacket.CLIENT_REQUEST_TRUNCATED_COLUMN_FAKE_COUNT, count, payloads.subRequestModeFullChunkPayload()),
                uncompressed,
                uncompressedLegacy,
                subPackets,
                subPacketsUncompressed,
                versions);
    }

    @Override
    public void onCompletion(Server server) {
        if (chunkCachedData == null) {
            level.chunkRequestFailureCallback(chunkX, chunkZ);
            return;
        }
        level.chunkRequestCallback(networkRevision, chunkX, chunkZ, chunkCachedData, payloads, blockViewPayloads);
    }

    public static boolean addPreloadVersion(StaticVersion version) {
        return PRELOAD_VERSIONS.add(version);
    }

    public static Set<StaticVersion> getPreloadVersions() {
        return PRELOAD_VERSIONS;
    }

    private record ColumnData(
            int count,
            byte[] biome,
            byte[] biomeLegacy,
            byte[][] subChunkBlockEntities,
            byte[] fullChunkBlockEntities,
            byte[] borderBlocks
    ) {
    }

    /**
     * @param payloads 复用缓存中的编码时为空，此时必然有可直接投递的数据包
     */
    private record EncodedChunk(ChunkCachedData data, @Nullable ChunkPayloads payloads) {
    }
}
