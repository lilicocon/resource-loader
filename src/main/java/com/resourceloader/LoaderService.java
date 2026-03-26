package com.resourceloader;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class LoaderService {

    private static final Logger log = LoggerFactory.getLogger(LoaderService.class);
    private static final double GB = 1073741824.0;
    private static final double MAX_HARD_LIMIT = 0.90;

    private final LoaderProperties props;
    private final SystemMonitor monitor;
    private final CpuLoader cpuLoader;
    private final MemoryLoader memLoader;
    private final DiskLoader diskLoader;

    private ResourceTarget cpuTarget;
    private ResourceTarget memTarget;
    private ResourceTarget diskTarget;

    private volatile double lastCpu, lastMem, lastDisk;
    private volatile double lastCpuTgt, lastMemTgt, lastDiskTgt;

    public LoaderService(LoaderProperties props, SystemMonitor monitor,
                         CpuLoader cpuLoader, MemoryLoader memLoader, DiskLoader diskLoader) {
        this.props = props;
        this.monitor = monitor;
        this.cpuLoader = cpuLoader;
        this.memLoader = memLoader;
        this.diskLoader = diskLoader;
    }

    @PostConstruct
    void init() {
        validateConfig();
        diskLoader.init(props.getFillDir());
        cpuLoader.setEnabled(props.isCpuEnabled());
        memLoader.setEnabled(props.isMemEnabled());
        diskLoader.setEnabled(props.isDiskEnabled());

        double min = props.getTargetMin();
        double max = props.getTargetMax();

        // CPU: fast drift, re-target every 20~60s, max 3%/cycle
        cpuTarget = new ResourceTarget(min, max, 0.03, 20_000, 60_000);
        // Memory: moderate, re-target every 60~180s, max 1%/cycle
        memTarget = new ResourceTarget(min, max, 0.01, 60_000, 180_000);
        // Disk: slow, re-target every 120~300s, max 0.5%/cycle
        diskTarget = new ResourceTarget(min, max, 0.005, 120_000, 300_000);

        log.info("Started: target=[{}%~{}%] limit={}% | per-resource random targeting enabled",
                Math.round(min * 100), Math.round(max * 100),
                Math.round(props.getHardLimit() * 100));
    }

    @Scheduled(fixedDelayString = "${loader.interval:5000}")
    public void controlLoop() {
        lastCpu = monitor.getCpuUsage();
        lastMem = monitor.getMemUsage();
        lastDisk = monitor.getDiskUsage(props.getFillDir());

        double min = props.getTargetMin();
        double max = props.getTargetMax();
        double limit = props.getHardLimit();

        lastCpuTgt = cpuTarget.next(min, max);
        lastMemTgt = memTarget.next(min, max);
        lastDiskTgt = diskTarget.next(min, max);

        if (props.isCpuEnabled()) cpuLoader.adjust(lastCpu, lastCpuTgt, limit);
        if (props.isMemEnabled()) memLoader.adjust(lastMem, lastMemTgt, limit, monitor.getTotalMemKb());
        if (props.isDiskEnabled()) diskLoader.adjust(lastDisk, lastDiskTgt, limit);

        log.info(String.format(
                "CPU=%5.1f%%->%4.1f%% (d=%3.0f%%) | MEM=%5.1f%%->%4.1f%% (blk=%d,%.1fG) | DISK=%5.1f%%->%4.1f%% (fil=%d,%.1fG)",
                lastCpu * 100, lastCpuTgt * 100, cpuLoader.getDutyCycle() * 100,
                lastMem * 100, lastMemTgt * 100, memLoader.getBlockCount(), memLoader.getUsedBytes() / GB,
                lastDisk * 100, lastDiskTgt * 100, diskLoader.getFileCount(), diskLoader.getUsedBytes() / GB));
    }

    @PreDestroy
    void shutdown() {
        memLoader.releaseAll();
        diskLoader.shutdown(props.isCleanOnShutdown());
        log.info("ResourceLoader stopped");
    }

    private void validateConfig() {
        double min = props.getTargetMin();
        double max = props.getTargetMax();
        double limit = props.getHardLimit();
        if (min <= 0 || max <= 0 || limit <= 0 || min >= max || max >= limit || limit > MAX_HARD_LIMIT) {
            throw new IllegalArgumentException(String.format(
                    "Invalid config: 0 < targetMin(%.0f) < targetMax(%.0f) < hardLimit(%.0f) <= 90",
                    min * 100, max * 100, limit * 100));
        }
        if (props.getInterval() < 1000) {
            throw new IllegalArgumentException("Interval must be >= 1000ms");
        }
    }

    public Map<String, Object> getStatus() {
        Map<String, Object> result = new LinkedHashMap<>();

        Map<String, Object> cpu = new LinkedHashMap<>();
        cpu.put("usage", r(lastCpu * 100));
        cpu.put("target", r(lastCpuTgt * 100));
        cpu.put("goal", r(cpuTarget.getGoal() * 100));
        cpu.put("dutyCycle", r(cpuLoader.getDutyCycle() * 100));
        cpu.put("enabled", cpuLoader.isEnabled());
        result.put("cpu", cpu);

        Map<String, Object> mem = new LinkedHashMap<>();
        mem.put("usage", r(lastMem * 100));
        mem.put("target", r(lastMemTgt * 100));
        mem.put("goal", r(memTarget.getGoal() * 100));
        mem.put("blocks", memLoader.getBlockCount());
        mem.put("usedGB", r(memLoader.getUsedBytes() / GB));
        mem.put("enabled", memLoader.isEnabled());
        result.put("memory", mem);

        Map<String, Object> disk = new LinkedHashMap<>();
        disk.put("usage", r(lastDisk * 100));
        disk.put("target", r(lastDiskTgt * 100));
        disk.put("goal", r(diskTarget.getGoal() * 100));
        disk.put("files", diskLoader.getFileCount());
        disk.put("usedGB", r(diskLoader.getUsedBytes() / GB));
        disk.put("enabled", diskLoader.isEnabled());
        disk.put("writing", diskLoader.isBusy());
        result.put("disk", disk);

        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("targetMin", r(props.getTargetMin() * 100));
        cfg.put("targetMax", r(props.getTargetMax() * 100));
        cfg.put("hardLimit", r(props.getHardLimit() * 100));
        cfg.put("intervalMs", props.getInterval());
        cfg.put("fillDir", props.getFillDir());
        cfg.put("cleanOnShutdown", props.isCleanOnShutdown());
        result.put("config", cfg);

        return result;
    }

    private double r(double v) { return Math.round(v * 10) / 10.0; }
}
