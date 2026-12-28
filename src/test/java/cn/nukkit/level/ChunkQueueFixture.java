package cn.nukkit.level;

public final class ChunkQueueFixture {
    private final ChunkSendQueue queue = new ChunkSendQueue();

    public Object queue() {
        return queue;
    }

    public boolean containsKey(long index) {
        return queue.get(index) != null;
    }

    public boolean hasSubChunks(long index) {
        return !queue.get(index).sub.isEmpty();
    }

    public boolean started(long index) {
        return containsKey(index) && queue.waitingCount() == 0;
    }

    public long start() {
        return queue.start().index;
    }

    public boolean isEmpty() {
        return queue.size() == 0 && queue.waitingCount() == 0;
    }
}
