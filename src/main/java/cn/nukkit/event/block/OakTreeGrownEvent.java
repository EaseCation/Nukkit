package cn.nukkit.event.block;

import cn.nukkit.block.Block;
import cn.nukkit.block.BlockSaplingOak;
import cn.nukkit.event.HandlerList;

import java.util.List;

/** 橡树苗完成成树后触发，包含本次写入原木和树叶前的方块状态。 */
public class OakTreeGrownEvent extends BlockEvent {
    private static final HandlerList handlers = new HandlerList();

    public static HandlerList getHandlers() {
        return handlers;
    }

    private final List<Block> replacedBlocks;

    public OakTreeGrownEvent(BlockSaplingOak sapling, List<Block> replacedBlocks) {
        super(sapling);
        this.replacedBlocks = List.copyOf(replacedBlocks);
    }

    public List<Block> getReplacedBlocks() {
        return replacedBlocks;
    }
}
