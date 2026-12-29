package cn.nukkit.level;

import cn.nukkit.block.Block;
import cn.nukkit.block.Blocks;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2IntMap;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;

/**
 * 基于替换表的 {@link BlockView} 默认实现：按方块整体替换，或精确到某个方块状态替换。
 * 构建后不可修改；替换表需要更新时应构建新实例并重新分配给玩家。
 */
public final class MappedBlockView implements BlockView {
    private static final int UNMAPPED = -1;

    private final String name;
    /**
     * 精确到方块状态的替换：完整方块 ID 到目标完整方块 ID
     */
    private final Int2IntMap fullIdRemap;
    /**
     * 不区分状态的替换：方块 ID 到目标完整方块 ID，在精确替换未命中时使用
     */
    private final Int2IntMap blockIdRemap;

    private MappedBlockView(String name, Int2IntMap fullIdRemap, Int2IntMap blockIdRemap) {
        this.name = name;
        this.fullIdRemap = fullIdRemap;
        this.blockIdRemap = blockIdRemap;
    }

    public static Builder builder(String name) {
        return new Builder(name);
    }

    @Override
    public int remap(int fullId) {
        int target = fullIdRemap.get(fullId);
        if (target != UNMAPPED) {
            return target;
        }
        target = blockIdRemap.get(Block.getIdFromFullId(fullId));
        return target != UNMAPPED ? target : fullId;
    }

    @Override
    public String getName() {
        return name;
    }

    public int size() {
        return fullIdRemap.size() + blockIdRemap.size();
    }

    @Override
    public String toString() {
        return "MappedBlockView{" + name + ", fullIds=" + fullIdRemap.size() + ", blockIds=" + blockIdRemap.size() + "}";
    }

    public static final class Builder {
        private final String name;
        private final Int2IntMap blockTargets = new Int2IntOpenHashMap();
        private final Int2IntMap stateTargets = new Int2IntOpenHashMap();
        private final Int2ObjectMap<BlockRemapResult> targetChecks = new Int2ObjectOpenHashMap<>();

        private Builder(String name) {
            this.name = name;
        }

        /**
         * 把源方块的所有状态替换为同一个目标
         *
         * @param blockId      源方块 ID（不含数据值）
         * @param targetFullId 目标完整方块 ID
         */
        public BlockRemapResult remapBlock(int blockId, int targetFullId) {
            if (blockTargets.containsKey(blockId)) {
                return BlockRemapResult.DUPLICATE_SOURCE;
            }
            BlockRemapResult result = checkSource(blockId);
            if (result.isAdded()) {
                result = checkTarget(targetFullId);
            }
            if (result.isAdded()) {
                blockTargets.put(blockId, targetFullId);
            }
            return result;
        }

        /**
         * 只替换源方块的某个状态，优先于 {@link #remapBlock(int, int)}，用于保留朝向、连接等状态
         *
         * @param sourceFullId 源完整方块 ID
         * @param targetFullId 目标完整方块 ID
         */
        public BlockRemapResult remapState(int sourceFullId, int targetFullId) {
            if (stateTargets.containsKey(sourceFullId)) {
                return BlockRemapResult.DUPLICATE_SOURCE;
            }
            int blockId = Block.getIdFromFullId(sourceFullId);
            BlockRemapResult result = checkSource(blockId);
            if (result.isAdded() && !BlockView.isValidState(blockId, Block.getDamageFromFullId(sourceFullId))) {
                result = BlockRemapResult.UNKNOWN_SOURCE;
            }
            if (result.isAdded()) {
                result = checkTarget(targetFullId);
            }
            if (result.isAdded()) {
                stateTargets.put(sourceFullId, targetFullId);
            }
            return result;
        }

        public boolean hasBlock(int blockId) {
            return blockTargets.containsKey(blockId);
        }

        public MappedBlockView build() {
            Int2IntMap states = new Int2IntOpenHashMap(stateTargets);
            states.defaultReturnValue(UNMAPPED);
            Int2IntMap blocks = new Int2IntOpenHashMap(blockTargets);
            blocks.defaultReturnValue(UNMAPPED);
            return new MappedBlockView(name, states, blocks);
        }

        private static BlockRemapResult checkSource(int id) {
            if (id == Block.AIR) {
                return BlockRemapResult.SOURCE_AIR;
            }
            if (id < 0 || id >= Block.BLOCK_ID_COUNT || Blocks.getBlockNameById(id) == null) {
                return BlockRemapResult.UNKNOWN_SOURCE;
            }
            return BlockView.isSupportedSource(id) ? BlockRemapResult.ADDED : BlockRemapResult.SOURCE_HAS_BLOCK_ENTITY;
        }

        private BlockRemapResult checkTarget(int target) {
            return targetChecks.computeIfAbsent(target, Builder::probeTarget);
        }

        private static BlockRemapResult probeTarget(int target) {
            int id = Block.getIdFromFullId(target);
            int meta = Block.getDamageFromFullId(target);
            if (id < 0 || id >= Block.BLOCK_ID_COUNT || Blocks.getBlockNameById(id) == null || !BlockView.isValidState(id, meta)) {
                return BlockRemapResult.UNKNOWN_TARGET;
            }
            if (Block.get(id, meta).getBlockEntityType() != 0) {
                return BlockRemapResult.TARGET_HAS_BLOCK_ENTITY;
            }
            return BlockView.isSupportedTarget(target) ? BlockRemapResult.ADDED : BlockRemapResult.TARGET_UNSUPPORTED;
        }
    }
}
