package cn.nukkit.utils;

import cn.nukkit.entity.Entity;
import cn.nukkit.entity.data.EntityMetadata;
import cn.nukkit.entity.item.EntityBoat;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 核验 Binary.writeMetadata 免拷贝只读遍历不篡改调用方 EntityMetadata，且保持 BUOYANCY_DATA 置尾语义。
 */
public class BinaryWriteMetadataTest {

    @Test
    public void testWriteMetadataDoesNotMutateAndKeepsBuoyancyLast() {
        EntityMetadata meta = new EntityMetadata()
                .putLong(Entity.DATA_NUKKIT_FLAGS, 1L)
                .putString(Entity.DATA_NAMETAG, "Test")
                .putString(Entity.DATA_INTERACTIVE_TAG, EntityBoat.BUOYANCY_DATA)
                .putFloat(Entity.DATA_SCALE, 1.25f);

        byte[] bytesA = Binary.writeMetadata(meta);
        BinaryStream stream = new BinaryStream();
        Binary.writeMetadata(meta, stream);
        byte[] bytesB = stream.getBuffer();

        assertArrayEquals(bytesA, bytesB);
        assertTrue(meta.exists(Entity.DATA_NUKKIT_FLAGS), "writeMetadata must not mutate caller metadata");
        assertEquals(4, meta.getMapUnsafe().size());

        // 解码验证条数不含 DATA_NUKKIT_FLAGS（应为 3）且最后一条为 BUOYANCY_DATA
        BinaryStream reader = new BinaryStream(bytesA);
        int count = (int) reader.getUnsignedVarInt();
        assertEquals(3, count);
        int lastId = -1;
        String lastString = null;
        for (int i = 0; i < count; i++) {
            int id = (int) reader.getUnsignedVarInt();
            int type = (int) reader.getUnsignedVarInt();
            lastId = id;
            switch (type) {
                case Entity.DATA_TYPE_FLOAT -> reader.getLFloat();
                case Entity.DATA_TYPE_STRING -> lastString = reader.getString();
                default -> throw new AssertionError("Unexpected type: " + type);
            }
        }
        assertEquals(Entity.DATA_INTERACTIVE_TAG, lastId);
        assertEquals(EntityBoat.BUOYANCY_DATA, lastString);
    }
}
