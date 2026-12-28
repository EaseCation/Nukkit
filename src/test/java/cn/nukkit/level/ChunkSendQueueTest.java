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

    @Test
    void hotColumnRetriesOnceAndCollectsChangesOnlyDuringRetry() {
        ChunkSendQueue queue = new ChunkSendQueue();
        long key = Level.chunkHash(-1, 2);
        ChunkSendQueue.Column column = queue.enqueue(key);
        int change = Level.localBlockHash(1, -20, 4);
        assertSame(column, queue.start());
        queue.recordChange(key, change);
        assertNull(column.changes);
        assertTrue(queue.retry(column));
        assertFalse(queue.retry(column));
        assertEquals(1, queue.waitingCount());
        assertSame(column, queue.start());
        queue.recordChange(key, change);
        queue.recordChange(key, change);
        assertEquals(1, column.changes.size());
        assertTrue(column.changes.contains(change));
        assertFalse(queue.retry(column));
        assertSame(column, queue.finish(key));
        assertEquals(0, queue.size());
    }

    @Test
    void invalidationWinsOverRetry() {
        ChunkSendQueue queue = new ChunkSendQueue();
        ChunkSendQueue.Column old = queue.enqueue(3);
        queue.start();
        queue.invalidate();
        assertFalse(queue.retry(old));
        assertSame(old, queue.finish(3));
        ChunkSendQueue.Column next = queue.enqueue(3);
        assertFalse(queue.retry(old));
        assertSame(next, queue.start());
        assertFalse(next.discard);
    }
}
