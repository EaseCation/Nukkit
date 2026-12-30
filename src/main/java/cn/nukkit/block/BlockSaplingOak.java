package cn.nukkit.block;

import cn.nukkit.event.block.OakTreeGrownEvent;
import cn.nukkit.level.ChunkManager;
import cn.nukkit.level.generator.object.tree.ObjectOakTree;
import cn.nukkit.math.LocalRandom;

import java.util.ArrayList;
import java.util.List;

public class BlockSaplingOak extends BlockSapling {
    BlockSaplingOak() {

    }

    @Override
    public int getId() {
        return OAK_SAPLING;
    }

    @Override
    public String getName() {
        return "Oak Sapling";
    }

    @Override
    protected void grow() {
        var random = new LocalRandom();
        List<Block> replacedBlocks = new ArrayList<>();
        var tree = new ObjectOakTree() {
            @Override
            protected void setTreeBlock(ChunkManager world, int x, int y, int z, int id, int data) {
                Block previous = level.getBlock(x, y, z);
                super.setTreeBlock(world, x, y, z, id, data);
                if (level.getBlockFullIdAt(0, x, y, z) != previous.getFullId()) {
                    replacedBlocks.add(previous);
                }
            }
        };
        int x = getFloorX(), y = getFloorY(), z = getFloorZ();
        if (tree.canPlaceObject(level, x, y, z, random)) {
            tree.placeObject(level, x, y, z, random);
            if (!replacedBlocks.isEmpty()) {
                level.getServer().getPluginManager().callEvent(new OakTreeGrownEvent(this, replacedBlocks));
            }
        }
    }

    @Override
    public String getDescriptionId() {
        return "tile.sapling.oak.name";
    }
}
