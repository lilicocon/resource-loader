package com.resourceloader;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.OptionalLong;

@Component
public class SystemMonitor {

    private static final Logger log = LoggerFactory.getLogger(SystemMonitor.class);

    private long prevTotal = -1;
    private long prevIdle = -1;
    private double lastValidCpu = -1;
    private double lastValidMem = -1;

    public synchronized double getCpuUsage() {
        try (BufferedReader br = Files.newBufferedReader(Paths.get("/proc/stat"))) {
            String line = br.readLine();
            if (line == null) return failSafe(lastValidCpu);
            String[] p = line.split("\\s+");
            if (p.length < 6) return failSafe(lastValidCpu);

            long user = Long.parseLong(p[1]);
            long nice = Long.parseLong(p[2]);
            long system = Long.parseLong(p[3]);
            long idle = Long.parseLong(p[4]);
            long iowait = Long.parseLong(p[5]);
            long irq = p.length > 6 ? Long.parseLong(p[6]) : 0;
            long softirq = p.length > 7 ? Long.parseLong(p[7]) : 0;
            long steal = p.length > 8 ? Long.parseLong(p[8]) : 0;

            long total = user + nice + system + idle + iowait + irq + softirq + steal;
            long idleTotal = idle + iowait;
            long active = user + nice + system + irq + softirq + steal;

            if (prevTotal < 0) {
                prevTotal = total;
                prevIdle = idleTotal;
                return 0;
            }
            long dt = total - prevTotal;
            long da = active - (prevTotal - prevIdle - (idle + iowait - prevIdle) + (active));

            long activeDelta = (user + nice + system + irq + softirq + steal)
                    - (prevTotal - prevIdle);

            long totalDelta = total - prevTotal;
            long idleDelta = idleTotal - prevIdle;

            prevTotal = total;
            prevIdle = idleTotal;

            if (totalDelta == 0) return failSafe(lastValidCpu);
            double usage = 1.0 - (double) idleDelta / totalDelta;
            lastValidCpu = usage;
            return usage;
        } catch (Exception e) {
            log.warn("Failed to read /proc/stat: {}", e.getMessage());
            return failSafe(lastValidCpu);
        }
    }

    public double getMemUsage() {
        try {
            MemInfo memInfo = readProcMemInfo();
            OptionalLong cgroupLimit = detectCgroupLimitKb(memInfo.totalKb);
            OptionalLong cgroupUsage = detectCgroupUsageKb();

            long total = memInfo.totalKb;
            long used = memInfo.usedKb();
            // 存在 cgroup 限制时，优先使用受限视角，而不是宿主机总内存视角。
            if (cgroupLimit.isPresent() && cgroupUsage.isPresent()) {
                total = cgroupLimit.getAsLong();
                used = cgroupUsage.getAsLong();
            }
            if (total <= 0) return failSafe(lastValidMem);
            double usage = clamp((double) used / total);
            lastValidMem = usage;
            return usage;
        } catch (Exception e) {
            log.warn("Failed to read /proc/meminfo: {}", e.getMessage());
            return failSafe(lastValidMem);
        }
    }

    public long getTotalMemKb() {
        try {
            MemInfo memInfo = readProcMemInfo();
            return detectCgroupLimitKb(memInfo.totalKb).orElse(memInfo.totalKb);
        } catch (IOException ignored) {
            return Runtime.getRuntime().maxMemory() / 1024;
        }
    }

    public double getDiskUsage(String path) {
        File f = new File(path);
        long t = f.getTotalSpace();
        long u = f.getUsableSpace();
        return t == 0 ? 0 : 1.0 - (double) u / t;
    }

    private long parseKb(String line) {
        return Long.parseLong(line.split("\\s+")[1]);
    }

    private MemInfo readProcMemInfo() throws IOException {
        try (BufferedReader br = openReader("/proc/meminfo")) {
            long total = 0, avail = 0;
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("MemTotal:")) total = parseKb(line);
                else if (line.startsWith("MemAvailable:")) avail = parseKb(line);
                if (total > 0 && avail > 0) break;
            }
            return new MemInfo(total, avail);
        }
    }

    OptionalLong detectCgroupLimitKb(long hostTotalKb) {
        OptionalLong limitBytes = readPositiveLong("/sys/fs/cgroup/memory.max");
        if (!limitBytes.isPresent()) {
            limitBytes = readPositiveLong("/sys/fs/cgroup/memory/memory.limit_in_bytes");
        }
        if (!limitBytes.isPresent()) {
            return OptionalLong.empty();
        }

        long limitKb = limitBytes.getAsLong() / 1024;
        if (limitKb <= 0) {
            return OptionalLong.empty();
        }
        if (hostTotalKb > 0 && limitKb >= hostTotalKb) {
            return OptionalLong.empty();
        }
        return OptionalLong.of(limitKb);
    }

    OptionalLong detectCgroupUsageKb() {
        OptionalLong usageBytes = readPositiveLong("/sys/fs/cgroup/memory.current");
        if (!usageBytes.isPresent()) {
            usageBytes = readPositiveLong("/sys/fs/cgroup/memory/memory.usage_in_bytes");
        }
        return usageBytes.isPresent() ? OptionalLong.of(usageBytes.getAsLong() / 1024) : OptionalLong.empty();
    }

    BufferedReader openReader(String path) throws IOException {
        return Files.newBufferedReader(Paths.get(path));
    }

    String readFile(String path) throws IOException {
        return Files.readString(Paths.get(path)).trim();
    }

    private OptionalLong readPositiveLong(String path) {
        try {
            String text = readFile(path);
            if (text.isEmpty() || "max".equals(text)) {
                return OptionalLong.empty();
            }
            long value = Long.parseLong(text);
            return value > 0 ? OptionalLong.of(value) : OptionalLong.empty();
        } catch (Exception ignored) {
            return OptionalLong.empty();
        }
    }

    private double clamp(double value) {
        return Math.max(0.0, Math.min(1.0, value));
    }

    private double failSafe(double lastValid) {
        return lastValid >= 0 ? lastValid : 1.0;
    }

    static final class MemInfo {
        private final long totalKb;
        private final long availKb;

        private MemInfo(long totalKb, long availKb) {
            this.totalKb = totalKb;
            this.availKb = availKb;
        }

        private long usedKb() {
            long available = Math.max(availKb, 0);
            return Math.max(totalKb - available, 0);
        }
    }
}
