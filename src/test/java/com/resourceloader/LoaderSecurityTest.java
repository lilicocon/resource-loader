package com.resourceloader;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.LinkedHashMap;
import java.util.Map;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
        props.getCpu().setHardLimit(0.91);

        LoaderService service = new LoaderService(
                props,
                new SystemMonitor(),
                new CpuLoader(),
                new MemoryLoader(1024),
                new DiskLoader(1024));

        assertThrows(IllegalArgumentException.class, service::init);
    }

    @Test
    void updatesPerResourceTargetsAndIntervalIndependently() {
        LoaderProperties props = new LoaderProperties();
        props.setFillDir(tempDir.toString());

        LoaderService service = new LoaderService(
                props,
                new SystemMonitor(),
                new CpuLoader(),
                new MemoryLoader(1024),
                new DiskLoader(1024));
        service.init();

        try {
            LoaderController controller = new LoaderController(
                    service,
                    props,
                    new CpuLoader(),
                    new MemoryLoader(1024),
                    new DiskLoader(1024));

            MockHttpServletRequest request = new MockHttpServletRequest();
            request.setRemoteAddr("127.0.0.1");

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("intervalMs", 2000);
            body.put("cpu", Map.of("targetMin", 55, "targetMax", 70, "hardLimit", 82));
            body.put("memory", Map.of("targetMin", 50, "targetMax", 68, "hardLimit", 80));
            body.put("disk", Map.of("targetMin", 65, "targetMax", 78, "hardLimit", 84));

            controller.updateConfig(body, request);

            assertEquals(2000, props.getInterval());
            assertEquals(0.55, props.getCpu().getTargetMin(), 0.0001);
            assertEquals(0.70, props.getCpu().getTargetMax(), 0.0001);
            assertEquals(0.82, props.getCpu().getHardLimit(), 0.0001);
            assertEquals(0.50, props.getMemory().getTargetMin(), 0.0001);
            assertEquals(0.68, props.getMemory().getTargetMax(), 0.0001);
            assertEquals(0.80, props.getMemory().getHardLimit(), 0.0001);
            assertEquals(0.65, props.getDisk().getTargetMin(), 0.0001);
            assertEquals(0.78, props.getDisk().getTargetMax(), 0.0001);
            assertEquals(0.84, props.getDisk().getHardLimit(), 0.0001);
        } finally {
            service.shutdown();
        }
    }
}
