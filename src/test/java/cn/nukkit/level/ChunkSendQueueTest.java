package cn.nukkit.level;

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
}
