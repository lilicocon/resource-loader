package com.resourceloader;

import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SystemMonitorTest {

    @Test
    void prefersCgroupMemoryLimitWhenItIsLowerThanHost() {
        SystemMonitor monitor = new StubSystemMonitor(
                "MemTotal: 1000 kB\nMemAvailable: 400 kB\n",
                String.valueOf(500L * 1024),
                String.valueOf(450L * 1024));

        assertEquals(0.9, monitor.getMemUsage(), 0.0001);
        assertEquals(500, monitor.getTotalMemKb());
    }

    @Test
    void fallsBackToHostMemoryWhenCgroupIsUnlimited() {
        SystemMonitor monitor = new StubSystemMonitor(
                "MemTotal: 1000 kB\nMemAvailable: 400 kB\n",
                "max",
                null);

        assertEquals(0.6, monitor.getMemUsage(), 0.0001);
        assertEquals(1000, monitor.getTotalMemKb());
    }

    @Test
    void returnsLastValidMemoryUsageWhenProcReadFails() {
        StubSystemMonitor monitor = new StubSystemMonitor(
                "MemTotal: 1000 kB\nMemAvailable: 400 kB\n",
                "max",
                null);

        assertEquals(0.6, monitor.getMemUsage(), 0.0001);
        monitor.failProcMemInfo = true;

        assertEquals(0.6, monitor.getMemUsage(), 0.0001);
    }

    private static final class StubSystemMonitor extends SystemMonitor {
        private final String memInfo;
        private final String limitBytes;
        private final String usageBytes;
        private boolean failProcMemInfo;

        private StubSystemMonitor(String memInfo, String limitBytes, String usageBytes) {
            this.memInfo = memInfo;
            this.limitBytes = limitBytes;
            this.usageBytes = usageBytes;
        }

        @Override
        BufferedReader openReader(String path) throws IOException {
            if ("/proc/meminfo".equals(path)) {
                if (failProcMemInfo) {
                    throw new IOException("boom");
                }
                return new BufferedReader(new StringReader(memInfo));
            }
            throw new IOException("unexpected path " + path);
        }

        @Override
        String readFile(String path) throws IOException {
            if ("/sys/fs/cgroup/memory.max".equals(path)) {
                if (limitBytes == null) {
                    throw new IOException("missing limit");
                }
                return limitBytes;
            }
            if ("/sys/fs/cgroup/memory.current".equals(path)) {
                if (usageBytes == null) {
                    throw new IOException("missing usage");
                }
                return usageBytes;
            }
            throw new IOException("unexpected path " + path);
        }
    }
}
