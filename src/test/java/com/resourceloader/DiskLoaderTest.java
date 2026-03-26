package com.resourceloader;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiskLoaderTest {

    @TempDir
    Path tempDir;

    @Test
    void skipWriteWhenNextChunkWouldEnterWarningZone() {
        DiskLoader loader = new DiskLoader(Long.MAX_VALUE / 4);
        loader.init(tempDir.toString());

        loader.adjust(0.80, 0.81, 0.85);

        assertFalse(loader.isBusy());
        assertEquals(0, loader.getFileCount());
    }

    @Test
    void disableDuringWriteRemovesTemporaryFile() throws Exception {
        CountDownLatch wroteChunk = new CountDownLatch(1);
        CountDownLatch finishWrite = new CountDownLatch(1);
        DiskLoader loader = new DiskLoader(8 * 1024 * 1024L) {
            @Override
            void afterChunkWritten() {
                wroteChunk.countDown();
                try {
                    finishWrite.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        loader.init(tempDir.toString());

        loader.adjust(0.10, 0.30, 0.85);
        assertTrue(wroteChunk.await(5, TimeUnit.SECONDS));

        loader.setEnabled(false);
        finishWrite.countDown();
        waitUntilIdle(loader);

        assertEquals(0, loader.getFileCount());
        assertFalse(hasMatching(tempDir, "fill_*.dat"));
        assertFalse(hasMatching(tempDir, ".fill_*.tmp"));
    }

    @Test
    void stopWriteWhenLiveDiskUsageEntersWarningZone() throws Exception {
        CountDownLatch wroteChunk = new CountDownLatch(1);
        AtomicBoolean overLimit = new AtomicBoolean(false);
        DiskLoader loader = new DiskLoader(8 * 1024 * 1024L) {
            @Override
            double currentDiskUsage() {
                return overLimit.get() ? 0.83 : 0.10;
            }

            @Override
            void afterChunkWritten() {
                overLimit.set(true);
                wroteChunk.countDown();
            }
        };
        loader.init(tempDir.toString());

        loader.adjust(0.10, 0.30, 0.85);
        assertTrue(wroteChunk.await(5, TimeUnit.SECONDS));
        waitUntilIdle(loader);

        assertEquals(0, loader.getFileCount());
        assertFalse(hasMatching(tempDir, "fill_*.dat"));
        assertFalse(hasMatching(tempDir, ".fill_*.tmp"));
    }

    private void waitUntilIdle(DiskLoader loader) throws InterruptedException {
        for (int i = 0; i < 50; i++) {
            if (!loader.isBusy()) {
                return;
            }
            Thread.sleep(100);
        }
    }

    private boolean hasMatching(Path dir, String pattern) throws IOException {
        try (java.nio.file.DirectoryStream<Path> stream = Files.newDirectoryStream(dir, pattern)) {
            return stream.iterator().hasNext();
        }
    }
}
