package com.resourceloader;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.nio.ByteBuffer;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Deque;
import java.util.concurrent.ConcurrentLinkedDeque;

@Component
public class MemoryLoader {

    private static final Logger log = LoggerFactory.getLogger(MemoryLoader.class);
    static final int DEFAULT_BLOCK_SIZE = 64 * 1024 * 1024;
    static final double WARNING_MARGIN = 0.03;

    private final int blockSize;
    private final Object blockLock = new Object();
    private final Deque<ByteBuffer> blocks = new ConcurrentLinkedDeque<>();
    private volatile boolean enabled = true;

    public MemoryLoader() {
        this(DEFAULT_BLOCK_SIZE);
    }

    MemoryLoader(int blockSize) {
        this.blockSize = blockSize;
    }

    public void adjust(double current, double target, double hardLimit, long totalMemKb) {
        if (!enabled) return;
        double softLimit = softLimit(hardLimit);
        // 超过硬上限后立即释放多个块，以更快恢复安全余量。
        if (current >= hardLimit) {
            release(blocksNeeded(current - softLimit, totalMemKb, 3));
            return;
        }
        if (current >= softLimit) {
            release(blocksNeeded(current - softLimit, totalMemKb, 1));
            return;
        }
        double error = target - current;
        if (error > 0.005) {
            int count;
            if (error > 0.10) count = 5;
            else if (error > 0.05) count = 3;
            else if (error > 0.01) count = 2;
            else count = 1;
            int allowed = blocksThatFit(softLimit - current, totalMemKb);
            if (allowed > 0) {
                allocate(Math.min(count, allowed));
            }
        } else if (error < -0.005) {
            release(1);
        }
    }

    private void allocate(int n) {
        synchronized (blockLock) {
            if (!enabled) {
                return;
            }
            for (int i = 0; i < n; i++) {
                if (!enabled) {
                    break;
                }
                try {
                    // 使用堆外内存，避免把压力全部推到 Java 堆上，也更贴近真实原生内存占用。
                    ByteBuffer buf = ByteBuffer.allocateDirect(blockSize);
                    for (int j = 0; j < blockSize; j += 4096) {
                        buf.put(j, (byte) 0xAB);
                    }
                    blocks.addLast(buf);
                } catch (OutOfMemoryError e) {
                    log.warn("OOM at {} blocks, growth stopped", blocks.size());
                    break;
                }
            }
        }
    }

    private void release(int n) {
        synchronized (blockLock) {
            for (int i = 0; i < n; i++) {
                // pollLast/addLast 可以在无额外索引的情况下保持追加和释放操作原子化。
                ByteBuffer buf = blocks.pollLast();
                if (buf == null) break;
                cleanDirectBuffer(buf);
            }
        }
    }

    private void cleanDirectBuffer(ByteBuffer buf) {
        if (buf == null || !buf.isDirect()) {
            return;
        }
        if (invokeUnsafeCleaner(buf)) {
            return;
        }
        try {
            Method cleanerMethod = buf.getClass().getMethod("cleaner");
            cleanerMethod.setAccessible(true);
            Object cleaner = cleanerMethod.invoke(buf);
            if (cleaner != null) {
                Method cleanMethod = cleaner.getClass().getMethod("clean");
                cleanMethod.invoke(cleaner);
            }
        } catch (Exception ignored) {}
    }

    public int getBlockCount() { return blocks.size(); }
    public long getUsedBytes() { return (long) blocks.size() * blockSize; }
    public boolean isEnabled() { return enabled; }

    public void setEnabled(boolean v) {
        synchronized (blockLock) {
            this.enabled = v;
            if (!v) releaseAllLocked();
        }
    }

    public void releaseAll() {
        synchronized (blockLock) {
            releaseAllLocked();
        }
    }

    private void releaseAllLocked() {
        ByteBuffer buf;
        while ((buf = blocks.pollFirst()) != null) {
            cleanDirectBuffer(buf);
        }
    }

    private int blocksNeeded(double ratio, long totalMemKb, int minCount) {
        double unitRatio = blockRatio(totalMemKb);
        if (ratio <= 0 || unitRatio <= 0) {
            return minCount;
        }
        return Math.max(minCount, (int) Math.ceil(ratio / unitRatio));
    }

    private int blocksThatFit(double ratio, long totalMemKb) {
        double unitRatio = blockRatio(totalMemKb);
        if (ratio <= 0 || unitRatio <= 0) {
            return 0;
        }
        return Math.max(0, (int) Math.floor(ratio / unitRatio));
    }

    private double blockRatio(long totalMemKb) {
        if (totalMemKb <= 0) {
            return 0;
        }
        return (double) blockSize / (totalMemKb * 1024.0);
    }

    private double softLimit(double hardLimit) {
        return Math.max(0, hardLimit - WARNING_MARGIN);
    }

    private boolean invokeUnsafeCleaner(ByteBuffer buf) {
        try {
            Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
            Field theUnsafe = unsafeClass.getDeclaredField("theUnsafe");
            theUnsafe.setAccessible(true);
            Object unsafe = theUnsafe.get(null);
            Method invokeCleaner = unsafeClass.getMethod("invokeCleaner", ByteBuffer.class);
            invokeCleaner.invoke(unsafe, buf);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
