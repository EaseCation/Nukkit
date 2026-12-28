package cn.nukkit.level;

import cn.nukkit.block.Block;
import cn.nukkit.network.protocol.UpdateSubChunkBlocksPacket;
import cn.nukkit.network.protocol.types.BlockChangeEntry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ChunkSendQueueTest {
    @Test
    void keepsOneOwnerFromEnqueueUntilCompletion() {
        ChunkSendQueue queue = new ChunkSendQueue();
        long key = Level.chunkHash(-3, 7);
        ChunkSendQueue.Column column = queue.enqueue(key);
        assertSame(column, queue.enqueue(key));
        assertNull(queue.finish(key));
        assertEquals(1, queue.waitingCount());
        assertSame(column, queue.start());
        assertSame(column, queue.enqueue(key));
        assertEquals(0, queue.waitingCount());
        assertSame(column, queue.finish(key));
        assertNull(queue.finish(key));
        assertEquals(0, queue.size());
    }

    @Test
    void invalidationCoversQueuedAndRunningColumnsButNotTheirReplacements() {
        ChunkSendQueue queue = new ChunkSendQueue();
        ChunkSendQueue.Column running = queue.enqueue(1);
        ChunkSendQueue.Column waiting = queue.enqueue(2);
        assertSame(running, queue.start());
        queue.invalidate();
        assertTrue(queue.finish(1).discard);
        ChunkSendQueue.Column next = queue.enqueue(1);
        assertNotSame(running, next);
        assertSame(waiting, queue.start());
        assertTrue(queue.finish(2).discard);
        assertSame(next, queue.start());
        assertFalse(queue.finish(1).discard);
        assertEquals(0, queue.size());
    }

    @Test
    void versionAndFailureHaveIndependentFiniteBudgets() {
        ChunkSendQueue queue = new ChunkSendQueue();
        long key = Level.chunkHash(-1, 2);
        ChunkSendQueue.Column column = queue.enqueue(key);
        for (ChunkSendQueue.Retry cause : ChunkSendQueue.Retry.values()) {
            assertSame(column, queue.start());
            assertTrue(queue.retry(column, cause));
            assertFalse(queue.retry(column, cause));
            assertEquals(1, queue.waitingCount());
        }
        assertSame(column, queue.start());
        for (ChunkSendQueue.Retry cause : ChunkSendQueue.Retry.values()) {
            assertFalse(queue.retry(column, cause));
        }
        assertSame(column, queue.finish(key));
    }

    @Test
    void replayKeepsOnlyTheLastValueOnTheSpecifiedLayer() {
        ChunkSendQueue.SectionChanges changes = new ChunkSendQueue.SectionChanges();
        changes.put(1, BlockChangeEntry.create(-1, -20, 34, Block.getFullId(Block.WATER, 0)));
        changes.put(1, BlockChangeEntry.create(-1, -20, 34, Block.getFullId(Block.AIR, 0)));
        UpdateSubChunkBlocksPacket packet = changes.packet(Level.chunkHash(-1, 2), -2);
        assertEquals(0, packet.layer0.length);
        assertEquals(1, packet.layer1.length);
        assertEquals(Block.getFullId(Block.AIR, 0), packet.layer1[0].block());
        assertEquals(-32, packet.subChunkBlockY);
    }

    @Test
    void invalidationWinsOverRetry() {
        ChunkSendQueue queue = new ChunkSendQueue();
        ChunkSendQueue.Column old = queue.enqueue(3);
        queue.start();
        queue.invalidate();
        assertFalse(queue.retry(old, ChunkSendQueue.Retry.REVISION));
        assertSame(old, queue.finish(3));
        ChunkSendQueue.Column next = queue.enqueue(3);
        assertFalse(queue.retry(old, ChunkSendQueue.Retry.REVISION));
        assertSame(next, queue.start());
        assertFalse(next.discard);
    }
}
