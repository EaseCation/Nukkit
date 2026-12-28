package cn.nukkit.level.format.generic;

import cn.nukkit.Server;
import cn.nukkit.blockentity.BlockEntity;
import cn.nukkit.blockentity.BlockEntitySpawnable;
import cn.nukkit.level.BlockView;
import cn.nukkit.level.ChunkView;
import cn.nukkit.level.GlobalBlockPalette;
import cn.nukkit.level.GlobalBlockPaletteInterface.StaticVersion;
import cn.nukkit.level.HeightRange;
import cn.nukkit.level.Level;
import cn.nukkit.level.format.Chunk;
import cn.nukkit.level.format.ChunkSection;
import cn.nukkit.level.format.LevelProvider;
import cn.nukkit.level.format.leveldb.LevelDbChunk;
import cn.nukkit.level.format.leveldb.LevelDbSubChunk;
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
    /**
     * 本次序列化使用的观察者方块视图，为空时生成原始区块数据
     */
    @Nullable
    private final ChunkView view;

    private final Map<StaticVersion, byte[]> fullChunkPayloads = new EnumMap<>(StaticVersion.class);

    private byte[] subRequestModeFullChunkPayload;
    private byte[] subRequestModeFullChunkPayloadLegacy;
    private final Map<StaticVersion, byte[][]> subChunkPayloads = new EnumMap<>(StaticVersion.class);

    private ChunkCachedData chunkCachedData;
    @Nullable
    private final ChunkCachedData original;

    public ChunkRequestTask(Chunk chunk) {
        this(chunk, null);
    }

    public ChunkRequestTask(Chunk chunk, @Nullable ChunkView view) {
        this.chunk = chunk;
        this.view = view;
        chunkX = chunk.getX();
        chunkZ = chunk.getZ();
        heightRange = chunk.getHeightRange();
        blockEntities = chunk.getBlockEntities().values().toArray(new BlockEntity[0]);
        heightmap = chunk.getHeightmap().clone();
        borders = chunk.getBorders().clone();
        LevelProvider provider = chunk.getProvider();
        level = provider.getLevel();
        if (view == null) {
            this.requestedVersions = EnumSet.copyOf(PRELOAD_VERSIONS);
            this.requestedVersions.addAll(level.getRequestChunkVersions().keySet());
            level.collectExtraChunkRequestVersions(chunkX, chunkZ, this.requestedVersions);
        } else {
            this.requestedVersions = level.getChunkTaskVersions(view, Level.chunkHash(chunkX, chunkZ));
        }
        networkRevision = chunk.getNetworkRevision();
        ChunkCachedData cached = view != null && chunk instanceof BaseFullChunk base
                ? level.originalForChunkView(base, Level.chunkHash(chunkX, chunkZ), networkRevision) : null;
        original = cached != null && cached.getBlobCache() != null && cached.getPacketCache() != null
                && cached.getPacketCache().getRequestedVersions().containsAll(requestedVersions) ? cached : null;
    }

    private void updateViewHeightmap(ChunkSection[] sections, int minY, int maxY, int offset) {
        for (int y = maxY; y >= minY; y--) {
            BlockView palette = view.paletteForSection(y);
            ChunkSection section = sections[Level.subChunkYtoIndex(y)];
            if (palette == null || (section instanceof LevelDbSubChunk db
                    ? !db.changesLightBlocking(palette) : section.isEmpty())) {
                continue;
            }
            // 仅遮光性变化时重算任务私有副本；上层被移除时还需查找未映射的下层。
            int[] highest = LevelDbChunk.highestLightBlockingY(sections, heightRange, view);
            for (int i = 0; i < highest.length; i++) {
                heightmap[i] = highest[i] == Integer.MIN_VALUE ? 0 : (short) Level.yToIndex(highest[i] + 1, offset);
            }
            return;
        }
    }

    private boolean canReuseOriginal(int minY, int maxY) {
        ChunkSection[] sections = chunk.getSections();
        for (int y = minY; y < maxY; y++) {
            BlockView palette = view.paletteForSection(y);
            if (palette != null && !sections[Level.subChunkYtoIndex(y)].isUnchangedBy(palette)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public void onRun() {
        try {
            int minChunkY = heightRange.getMinChunkY();
            int maxChunkY = heightRange.getMaxChunkY();
            // 复用主线程选定的同一份本地或跨房静态缓存，不在异步线程访问缓存容器。
            if (original != null && level.isCacheChunks() && canReuseOriginal(minChunkY, maxChunkY)) {
                chunkCachedData = original;
                return;
            }
            int chunkYIndexOffset = heightRange.getChunkYIndexOffset();
            int yIndexOffset = heightRange.getYIndexOffset();

            BinaryStream stream = new BinaryStream(1024);

            chunk.writeBiomeTo(stream, true, IntLists.emptyList());
            byte[] biome = stream.getBuffer();

            stream.reuse();
            chunk.writeBiomeTo(stream, true, null);
            byte[] biomeLegacy = stream.getBuffer();

            int cnt = 0;
            ChunkSection[] sections = chunk.getSections();
            int topChunkY = maxChunkY - 1;
            for (; topChunkY >= minChunkY; topChunkY--) {
                if (!sections[Level.subChunkYtoIndex(topChunkY)].isEmpty()) {
                    cnt = topChunkY - minChunkY + 1;
                    break;
                }
            }
            int count = cnt;

            boolean emptyChunk = count == 0;
            boolean[] emptySection = new boolean[count];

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

            if (view != null) {
                updateViewHeightmap(sections, minChunkY, topChunkY, yIndexOffset);
            }
            byte[] heightmapType = new byte[count];
            byte[][] heightmapData = new byte[count][];

            for (int chunkY = minChunkY; chunkY <= topChunkY; chunkY++) {
                int index = Level.yToIndex(chunkY, chunkYIndexOffset);
                int minY = chunkY << 4;
                int maxY = ((chunkY + 1) << 4) - 1;
                int tooLowCount = 0;
                int tooHighCount = 0;
                byte[] subChunkHeightmap = new byte[SUB_CHUNK_2D_SIZE];
                for (int i = 0; i < SUB_CHUNK_2D_SIZE; i++) {
                    int height = Level.indexToY(heightmap[i], yIndexOffset);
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

            int blobCount = count + 1; // N subChunks + 1 biome
            Long2ObjectMap<byte[]> blobs = new Long2ObjectOpenHashMap<>(blobCount);
            LongList blobIds = new LongArrayList(blobCount);

            Long2ObjectMap<byte[]> blobsLegacy = new Long2ObjectOpenHashMap<>(blobCount);
            LongList blobIdsLegacy = new LongArrayList(blobCount);

            boolean unchanged = original != null && original.getSubChunkCount() == count
                    && Arrays.equals(original.getHeightMapType(), heightmapType)
                    && Arrays.deepEquals(original.getHeightMapData(), heightmapData);
            for (int chunkY = minChunkY; chunkY <= topChunkY; chunkY++) {
                stream.reuse();
                emptySection[Level.yToIndex(chunkY, chunkYIndexOffset)] = sections[Level.subChunkYtoIndex(chunkY)]
                        .writeToCache(stream, view == null ? null : view.paletteForSection(chunkY));
                byte[] subChunk = stream.getBuffer();

                long hash = Hash.xxh64(subChunk);
                if (unchanged && (original.getBlobCache().getBlobIds()[chunkY - minChunkY] != hash
                        || !Arrays.equals(original.getBlobCache().getBlobs().get(hash), subChunk))) {
                    unchanged = false;
                }
                blobIds.add(hash);
                blobs.put(hash, subChunk);
            }
            // 同一网络版本且各段内容相同，直接共享整份编码结果，跳过协议转换和压缩。
            if (unchanged && level.isCacheChunks()) {
                chunkCachedData = original;
                return;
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
            subRequestModeFullChunkPayload = stream.getBuffer(); // biome + borderBlocks. (without cache)

            stream.reuse();
            stream.put(biomeLegacy);
            stream.put(borderBlocks);
            subRequestModeFullChunkPayloadLegacy = stream.getBuffer();

            for (StaticVersion version : requestedVersions) {
                boolean available = GlobalBlockPalette.getStaticBlockPalette(version) != null;
                byte[][] blockStorages = new byte[count][];
                stream.reuse();
                for (int chunkY = minChunkY; chunkY <= topChunkY; chunkY++) {
                    int mark = stream.getCount();
                    if (available) {
                        sections[Level.subChunkYtoIndex(chunkY)].writeTo(stream, version, view == null ? null : view.paletteForSection(chunkY));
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

                if (!emptyChunk && fullChunkBlockEntities.length != 0) {
                    for (int i = 0; i < count; i++) {
                        byte[] blockEntities = subChunkBlockEntities[i];
                        if (blockEntities.length == 0) {
                            continue;
                        }
                        byte[] blockStorage = blockStorages[i];

                        stream.reuse();
                        stream.put(blockStorage);
                        stream.put(blockEntities);
                        blockStorages[i] = stream.getBuffer(); // subChunkBlocks + subChunkBlockEntities
                    }
                }

                this.subChunkPayloads.put(version, blockStorages);
            }

            ChunkPacketCache packetCache;
            if (level.isCacheChunks()) {
                Map<StaticVersion, BatchPacket> packets = new EnumMap<>(StaticVersion.class);
                Map<StaticVersion, LevelChunkPacket12060> packetsUncompressed = new EnumMap<>(StaticVersion.class);
                Map<StaticVersion, BatchPacket[]> subPackets = new EnumMap<>(StaticVersion.class);
                Map<StaticVersion, SubChunkPacket[]> subPacketsUncompressed = new EnumMap<>(StaticVersion.class);

                fullChunkPayloads.forEach((version, payload) -> {
                    Supplier<SubChunkPacket> subChunkPacketFactory = version.getProtocol() >= StaticVersion.V1_21_90.getProtocol() ? SubChunkPacket12190::new : SubChunkPacket11810::new;
                    byte[][] subChunkData = subChunkPayloads.get(version);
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
                uncompressed.data = subRequestModeFullChunkPayload;
                uncompressed.setBuffer(null, 0);

                LevelChunkPacket12060 uncompressedLegacy = new LevelChunkPacket12060();
                uncompressedLegacy.chunkX = chunkX;
                uncompressedLegacy.chunkZ = chunkZ;
                uncompressedLegacy.dimension = level.getDimension().getId();
                uncompressedLegacy.subChunkCount = LevelChunkPacket.CLIENT_REQUEST_TRUNCATED_COLUMN_FAKE_COUNT;
                uncompressedLegacy.subChunkRequestLimit = count;
                uncompressedLegacy.data = subRequestModeFullChunkPayloadLegacy;
                uncompressedLegacy.setBuffer(null, 0);

                packetCache = new ChunkPacketCache(
                        packets,
                        packetsUncompressed,
                        level.getChunkCacheFromData(level.getServer().getCompressor(), chunkX, chunkZ, LevelChunkPacket.CLIENT_REQUEST_TRUNCATED_COLUMN_FAKE_COUNT, count, subRequestModeFullChunkPayload),
                        uncompressed,
                        uncompressedLegacy,
                        subPackets,
                        subPacketsUncompressed,
                        requestedVersions);
            } else {
                packetCache = null;
            }

            chunkCachedData = new ChunkCachedData(count, heightmapType, heightmapData, emptySection, new ChunkBlobCache(blobIds.toLongArray(), blobs, blobIdsLegacy.toLongArray(), blobsLegacy, cacheModeFullChunkPayload, borderBlocks, subChunkBlockEntities), packetCache, networkRevision);
        } catch (Exception e) {
            log.warn("Chunk network serialization failed: [{},{}] {} view {}", chunkX, chunkZ, level.getFolderName(), view, e);
        }
    }

    @Override
    public void onCompletion(Server server) {
        if (chunkCachedData == null) {
            if (view == null) {
                level.chunkRequestFailureCallback(chunkX, chunkZ);
            } else {
                level.chunkRequestFailureCallback(chunkX, chunkZ, view);
            }
            return;
        }
        level.chunkRequestCallback(networkRevision, chunkX, chunkZ, view, chunkCachedData, fullChunkPayloads, subRequestModeFullChunkPayload, subRequestModeFullChunkPayloadLegacy, subChunkPayloads);
    }

    public static boolean addPreloadVersion(StaticVersion version) {
        return PRELOAD_VERSIONS.add(version);
    }

    public static Set<StaticVersion> getPreloadVersions() {
        return PRELOAD_VERSIONS;
    }
}
