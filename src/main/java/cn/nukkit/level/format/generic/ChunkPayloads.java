package cn.nukkit.level.format.generic;

import cn.nukkit.level.GlobalBlockPaletteInterface.StaticVersion;

import java.util.Map;

/**
 * 世界不缓存区块数据包时，用于逐个玩家组包的区块载荷。
 *
 * @param subRequestModeFullChunkPayload       1.21.40+
 * @param subRequestModeFullChunkPayloadLegacy 1.18.0-1.21.30
 */
public record ChunkPayloads(
        Map<StaticVersion, byte[]> fullChunkPayloads,
        byte[] subRequestModeFullChunkPayload,
        byte[] subRequestModeFullChunkPayloadLegacy,
        Map<StaticVersion, byte[][]> subChunkPayloads
) {
}
