package cn.nukkit.level.format.generic;

import cn.nukkit.level.BlockView;
import cn.nukkit.level.ChunkView;
import cn.nukkit.level.HeightRange;
import cn.nukkit.level.Level;
import cn.nukkit.level.format.ChunkSection;

import javax.annotation.Nullable;
import java.util.Arrays;

import static cn.nukkit.level.format.leveldb.LevelDbConstants.SUB_CHUNK_2D_SIZE;

public final class ChunkHeightMap {
    private ChunkHeightMap() {
    }

    static void applyView(short[] heightmap, ChunkSection[] sections, HeightRange range, int topY, ChunkView view) {
        for (int y = topY; y >= range.getMinChunkY(); y--) {
            BlockView palette = view.paletteForSection(y);
            if (palette == null || !sections[Level.subChunkYtoIndex(y)].changesLightBlocking(palette)) {
                continue;
            }
            // 只更新任务副本。上层被移除时还需查找未映射的下层。
            int[] highest = highestLightBlockingY(sections, range, view);
            for (int i = 0; i < highest.length; i++) {
                heightmap[i] = highest[i] == Integer.MIN_VALUE ? 0
                        : (short) Level.yToIndex(highest[i] + 1, range.getYIndexOffset());
            }
            return;
        }
    }

    public static int[] highestLightBlockingY(ChunkSection[] sections, HeightRange range, @Nullable ChunkView view) {
        int[] highest = new int[SUB_CHUNK_2D_SIZE];
        Arrays.fill(highest, Integer.MIN_VALUE);
        int remaining = highest.length;
        for (int y = range.getMaxChunkY() - 1; y >= range.getMinChunkY() && remaining > 0; y--) {
            ChunkSection section = sections[Level.subChunkYtoIndex(y)];
            if (section != null) {
                remaining = section.fillHighestLightBlockingY(highest, remaining, y << 4,
                        view == null ? null : view.paletteForSection(y));
            }
        }
        return highest;
    }
}
