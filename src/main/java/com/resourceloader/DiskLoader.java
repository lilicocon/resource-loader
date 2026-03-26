package com.resourceloader;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

@Component
public class DiskLoader {

    private static final Logger log = LoggerFactory.getLogger(DiskLoader.class);
    static final long DEFAULT_CHUNK_SIZE = 512L * 1024 * 1024;
    static final double WARNING_MARGIN = 0.03;

    private final long chunkSize;
    private final Deque<Path> fillFiles = new ConcurrentLinkedDeque<>();
    private final AtomicInteger seq = new AtomicInteger(0);
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final AtomicBoolean busy = new AtomicBoolean(false);
    private volatile boolean enabled = true;
    private volatile boolean running = true;
    private volatile double stopWriteUsage = Double.NaN;
    private Path fillDir;

    public DiskLoader() {
        this(DEFAULT_CHUNK_SIZE);
    }

    DiskLoader(long chunkSize) {
        this.chunkSize = chunkSize;
    }

    public void init(String path) {
        this.fillDir = Paths.get(path);
        try { Files.createDirectories(fillDir); } catch (IOException ignored) {}
        cleanOrphanFiles();
        scanExisting();
        log.info("Disk loader: dir={}, existing={} files", fillDir, fillFiles.size());
    }

    public void adjust(double current, double target, double hardLimit) {
        if (!enabled) return;
        double softLimit = softLimit(hardLimit);
        // 磁盘使用率已经过高时，优先删除最近写入的填充文件，快速回收空间。
        if (current >= hardLimit) {
            removeLast(filesNeeded(current - softLimit, 2));
            return;
        }
        if (current >= softLimit) {
            removeLast(filesNeeded(current - softLimit, 1));
            return;
        }
        if (target - current > 0.005 && canGrow(current, softLimit) && busy.compareAndSet(false, true)) {
            stopWriteUsage = softLimit;
            try {
                exec.submit(() -> {
                    try {
                        writeFill();
                    } catch (Exception e) {
                        log.error("Disk write failed: {}", e.getMessage());
                    } finally {
                        stopWriteUsage = Double.NaN;
                        busy.set(false);
                    }
                });
            } catch (RuntimeException e) {
                stopWriteUsage = Double.NaN;
                busy.set(false);
                throw e;
            }
        } else if (current - target > 0.005) {
            removeLast();
        }
    }

    private void writeFill() throws IOException {
        int s = seq.incrementAndGet();
        Path f = fillDir.resolve(String.format("fill_%08d.dat", s));
        Path tmp = fillDir.resolve(String.format(".fill_%08d.tmp", s));
        boolean completed = false;
        try {
            // 按 1MB 小块写入，便于长时间写盘过程中反复检查剩余空间。
            byte[] buf = new byte[(int) Math.min(1024 * 1024L, chunkSize)];
            Arrays.fill(buf, (byte) 0xCC);
            try (FileOutputStream out = new FileOutputStream(tmp.toFile())) {
                long left = chunkSize;
                while (left > 0) {
                    if (!shouldContinueWriting()) {
                        break;
                    }
                    int w = (int) Math.min(buf.length, left);
                    out.write(buf, 0, w);
                    left -= w;
                    afterChunkWritten();
                }
                out.getFD().sync();
                completed = left == 0 && shouldContinueWriting();
            }
            if (completed) {
                // 原子改名可以避免未写完整的文件被误认为有效填充文件。
                Files.move(tmp, f, StandardCopyOption.ATOMIC_MOVE);
                fillFiles.addLast(f);
            } else {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException e) {
            try { Files.deleteIfExists(tmp); } catch (IOException ignored) {}
            try { Files.deleteIfExists(f); } catch (IOException ignored) {}
            throw e;
        }
    }

    private void removeLast() {
        Path f = fillFiles.pollLast();
        if (f == null) return;
        try { Files.deleteIfExists(f); } catch (IOException ignored) {}
    }

    private void removeLast(int count) {
        for (int i = 0; i < count; i++) {
            removeLast();
        }
    }

    private void cleanOrphanFiles() {
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(fillDir, ".fill_*.tmp")) {
            for (Path p : ds) {
                Files.deleteIfExists(p);
                log.info("Cleaned orphan temp file: {}", p.getFileName());
            }
        } catch (IOException ignored) {}
    }

    private void scanExisting() {
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(fillDir, "fill_*.dat")) {
            List<Path> list = new ArrayList<>();
            for (Path p : ds) list.add(p);
            Collections.sort(list);
            fillFiles.addAll(list);
            if (!list.isEmpty()) {
                String name = list.get(list.size() - 1).getFileName().toString();
                String num = name.substring(5, name.length() - 4);
                seq.set(Integer.parseInt(num));
            }
        } catch (IOException e) {
            log.warn("Failed to scan fill dir: {}", e.getMessage());
        }
    }

    public void cleanAll() {
        Path f;
        while ((f = fillFiles.pollFirst()) != null) {
            try { Files.deleteIfExists(f); } catch (IOException ignored) {}
        }
        seq.set(0);
    }

    public void shutdown(boolean clean) {
        running = false;
        exec.shutdownNow();
        try {
            if (!exec.awaitTermination(15, TimeUnit.SECONDS)) {
                log.warn("Disk executor did not terminate in time");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        cleanOrphanFiles();
        if (clean) {
            cleanAll();
            log.info("Fill files cleaned");
        } else {
            log.info("Fill files retained: {} files", fillFiles.size());
        }
    }

    public int getFileCount() { return fillFiles.size(); }
    public long getUsedBytes() { return fillFiles.size() * chunkSize; }
    public boolean isEnabled() { return enabled; }
    public boolean isBusy() { return busy.get(); }
    public void setEnabled(boolean v) { this.enabled = v; }

    boolean shouldContinueWriting() {
        return running && enabled && !Thread.currentThread().isInterrupted() && hasWriteHeadroom();
    }

    void afterChunkWritten() {
    }

    private boolean canGrow(double current, double softLimit) {
        double chunkFraction = chunkFraction();
        return chunkFraction > 0 && current + chunkFraction <= softLimit;
    }

    private int filesNeeded(double ratio, int minCount) {
        double chunkFraction = chunkFraction();
        if (ratio <= 0 || chunkFraction <= 0) {
            return minCount;
        }
        return Math.max(minCount, (int) Math.ceil(ratio / chunkFraction));
    }

    private double chunkFraction() {
        if (fillDir == null) {
            return 0;
        }
        try {
            long total = Files.getFileStore(fillDir).getTotalSpace();
            if (total <= 0) {
                return 0;
            }
            return (double) chunkSize / total;
        } catch (IOException e) {
            log.warn("Failed to inspect disk capacity for {}: {}", fillDir, e.getMessage());
            return 0;
        }
    }

    double currentDiskUsage() {
        if (fillDir == null) {
            return 1.0;
        }
        try {
            FileStore store = Files.getFileStore(fillDir);
            long total = store.getTotalSpace();
            long usable = store.getUsableSpace();
            return total <= 0 ? 1.0 : 1.0 - (double) usable / total;
        } catch (IOException e) {
            log.warn("Failed to read live disk usage for {}: {}", fillDir, e.getMessage());
            return 1.0;
        }
    }

    private boolean hasWriteHeadroom() {
        double limit = stopWriteUsage;
        // 写盘循环中持续复检实时磁盘占用，外部压力升高时也能中途停写。
        return Double.isNaN(limit) || currentDiskUsage() < limit;
    }

    private double softLimit(double hardLimit) {
        return Math.max(0, hardLimit - WARNING_MARGIN);
    }
}
