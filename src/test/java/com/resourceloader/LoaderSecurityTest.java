package com.resourceloader;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoaderSecurityTest {

    @TempDir
    Path tempDir;

    @Test
    void acceptsIpv4AndIpv6LoopbackOnly() {
        assertTrue(LoaderController.isLoopbackAddress("127.0.0.1"));
        assertTrue(LoaderController.isLoopbackAddress("::1"));
        assertTrue(LoaderController.isLoopbackAddress("0:0:0:0:0:0:0:1"));
        assertFalse(LoaderController.isLoopbackAddress("192.168.1.10"));
    }

    @Test
    void rejectsHardLimitAboveNinetyPercentAtStartup() {
        LoaderProperties props = new LoaderProperties();
        props.setFillDir(tempDir.toString());
        props.setHardLimit(0.91);

        LoaderService service = new LoaderService(
                props,
                new SystemMonitor(),
                new CpuLoader(),
                new MemoryLoader(1024),
                new DiskLoader(1024));

        assertThrows(IllegalArgumentException.class, service::init);
    }
}
