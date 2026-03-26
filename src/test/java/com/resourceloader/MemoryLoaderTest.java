package com.resourceloader;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MemoryLoaderTest {

    @Test
    void doesNotAllocateBeyondWarningZone() {
        MemoryLoader loader = new MemoryLoader(1024 * 1024);

        loader.adjust(0.78, 0.90, 0.85, 10 * 1024);

        assertEquals(0, loader.getBlockCount());
    }

    @Test
    void disablingLoaderReleasesAllBlocks() {
        MemoryLoader loader = new MemoryLoader(1024 * 1024);

        loader.adjust(0.10, 0.40, 0.85, 20 * 1024);
        loader.setEnabled(false);

        assertEquals(0, loader.getBlockCount());
        assertEquals(0, loader.getUsedBytes());
    }
}
