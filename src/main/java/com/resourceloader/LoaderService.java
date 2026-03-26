package com.resourceloader;


import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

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
    // 单线程控制执行器可以避免控制循环重叠，保证调节顺序稳定。
    private final ScheduledExecutorService controlExecutor = Executors.newSingleThreadScheduledExecutor(new ControlThreadFactory());

    private ResourceTarget cpuTarget;
    private ResourceTarget memTarget;
    private ResourceTarget diskTarget;

    private volatile double lastCpu, lastMem, lastDisk;
    private volatile double lastCpuTgt, lastMemTgt, lastDiskTgt;
    private volatile boolean running = true;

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
        cpuLoader.setEnabled(props.getCpu().isEnabled());
        memLoader.setEnabled(props.getMemory().isEnabled());
        diskLoader.setEnabled(props.getDisk().isEnabled());

        // 每类资源维护独立目标生成器，避免三条曲线同步变化过于机械。
        cpuTarget = new ResourceTarget(props.getCpu().getTargetMin(), props.getCpu().getTargetMax(), 0.03, 20_000, 60_000);
        memTarget = new ResourceTarget(props.getMemory().getTargetMin(), props.getMemory().getTargetMax(), 0.01, 60_000, 180_000);
        diskTarget = new ResourceTarget(props.getDisk().getTargetMin(), props.getDisk().getTargetMax(), 0.005, 120_000, 300_000);

        log.info(
                "Started: interval={}ms | CPU=[{}%~{}%<= {}%] MEM=[{}%~{}%<= {}%] DISK=[{}%~{}%<= {}%]",
                props.getInterval(),
                pct(props.getCpu().getTargetMin()), pct(props.getCpu().getTargetMax()), pct(props.getCpu().getHardLimit()),
                pct(props.getMemory().getTargetMin()), pct(props.getMemory().getTargetMax()), pct(props.getMemory().getHardLimit()),
                pct(props.getDisk().getTargetMin()), pct(props.getDisk().getTargetMax()), pct(props.getDisk().getHardLimit()));
        scheduleNext(0);
    }

    public void controlLoop() {
        lastCpu = monitor.getCpuUsage();
        lastMem = monitor.getMemUsage();
        lastDisk = monitor.getDiskUsage(props.getFillDir());

        LoaderProperties.ResourceProperties cpu = props.getCpu();
        LoaderProperties.ResourceProperties memory = props.getMemory();
        LoaderProperties.ResourceProperties disk = props.getDisk();

        // 每轮目标值都基于各自的边界和漂移模型单独计算。
        lastCpuTgt = cpuTarget.next(cpu.getTargetMin(), cpu.getTargetMax());
        lastMemTgt = memTarget.next(memory.getTargetMin(), memory.getTargetMax());
        lastDiskTgt = diskTarget.next(disk.getTargetMin(), disk.getTargetMax());

        cpuLoader.setEnabled(cpu.isEnabled());
        memLoader.setEnabled(memory.isEnabled());
        diskLoader.setEnabled(disk.isEnabled());

        if (cpu.isEnabled())
            cpuLoader.adjust(lastCpu, lastCpuTgt, cpu.getHardLimit());
        if (memory.isEnabled())
            memLoader.adjust(lastMem, lastMemTgt, memory.getHardLimit(), monitor.getTotalMemKb());
        if (disk.isEnabled())
            diskLoader.adjust(lastDisk, lastDiskTgt, disk.getHardLimit());

        log.info(String.format(
                "CPU=%5.1f%%->%4.1f%% (d=%3.0f%%) | MEM=%5.1f%%->%4.1f%% (blk=%d,%.1fG) | DISK=%5.1f%%->%4.1f%% (fil=%d,%.1fG)",
                lastCpu * 100, lastCpuTgt * 100, cpuLoader.getDutyCycle() * 100,
                lastMem * 100, lastMemTgt * 100, memLoader.getBlockCount(), memLoader.getUsedBytes() / GB,
                lastDisk * 100, lastDiskTgt * 100, diskLoader.getFileCount(), diskLoader.getUsedBytes() / GB));
    }

    @PreDestroy
    void shutdown() {
        running = false;
        controlExecutor.shutdownNow();
        try {
            if (!controlExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                log.warn("Control executor did not terminate in time");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        memLoader.releaseAll();
        diskLoader.shutdown(props.isCleanOnShutdown());
        log.info("ResourceLoader stopped");
    }

    void validateConfig() {
        validateRuntimeConfig(props.getInterval(), props.getCpu(), props.getMemory(), props.getDisk());
    }

    void validateRuntimeConfig(long interval, LoaderProperties.ResourceProperties cpu,
                               LoaderProperties.ResourceProperties memory,
                               LoaderProperties.ResourceProperties disk) {
        if (interval < 1000) {
            throw new IllegalArgumentException("Interval must be >= 1000ms");
        }
        validateResourceConfig("CPU", cpu);
        validateResourceConfig("MEMORY", memory);
        validateResourceConfig("DISK", disk);
    }

    public Map<String, Object> getStatus() {
        Map<String, Object> result = new LinkedHashMap<>();

        LoaderProperties.ResourceProperties cpuProps = props.getCpu();
        Map<String, Object> cpu = new LinkedHashMap<>();
        cpu.put("usage", r(lastCpu * 100));
        cpu.put("target", r(lastCpuTgt * 100));
        cpu.put("goal", r(cpuTarget.getGoal() * 100));
        cpu.put("dutyCycle", r(cpuLoader.getDutyCycle() * 100));
        cpu.put("enabled", cpuLoader.isEnabled());
        cpu.put("targetMin", r(cpuProps.getTargetMin() * 100));
        cpu.put("targetMax", r(cpuProps.getTargetMax() * 100));
        cpu.put("hardLimit", r(cpuProps.getHardLimit() * 100));
        result.put("cpu", cpu);

        LoaderProperties.ResourceProperties memoryProps = props.getMemory();
        Map<String, Object> mem = new LinkedHashMap<>();
        mem.put("usage", r(lastMem * 100));
        mem.put("target", r(lastMemTgt * 100));
        mem.put("goal", r(memTarget.getGoal() * 100));
        mem.put("blocks", memLoader.getBlockCount());
        mem.put("usedGB", r(memLoader.getUsedBytes() / GB));
        mem.put("enabled", memLoader.isEnabled());
        mem.put("targetMin", r(memoryProps.getTargetMin() * 100));
        mem.put("targetMax", r(memoryProps.getTargetMax() * 100));
        mem.put("hardLimit", r(memoryProps.getHardLimit() * 100));
        result.put("memory", mem);

        LoaderProperties.ResourceProperties diskProps = props.getDisk();
        Map<String, Object> disk = new LinkedHashMap<>();
        disk.put("usage", r(lastDisk * 100));
        disk.put("target", r(lastDiskTgt * 100));
        disk.put("goal", r(diskTarget.getGoal() * 100));
        disk.put("files", diskLoader.getFileCount());
        disk.put("usedGB", r(diskLoader.getUsedBytes() / GB));
        disk.put("enabled", diskLoader.isEnabled());
        disk.put("writing", diskLoader.isBusy());
        disk.put("targetMin", r(diskProps.getTargetMin() * 100));
        disk.put("targetMax", r(diskProps.getTargetMax() * 100));
        disk.put("hardLimit", r(diskProps.getHardLimit() * 100));
        result.put("disk", disk);

        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("intervalMs", props.getInterval());
        cfg.put("fillDir", props.getFillDir());
        cfg.put("cleanOnShutdown", props.isCleanOnShutdown());
        result.put("config", cfg);

        return result;
    }

    private double r(double v) {
        return Math.round(v * 10) / 10.0;
    }

    private void scheduleNext(long delayMs) {
        if (!running) {
            return;
        }
        // 下一轮延迟直接读取当前配置，因此 interval 的运行时修改无需重启即可生效。
        controlExecutor.schedule(this::runControlLoop, Math.max(0, delayMs), TimeUnit.MILLISECONDS);
    }

    private void runControlLoop() {
        try {
            controlLoop();
        } catch (Throwable t) {
            log.error("Control loop failed: {}", t.getMessage(), t);
        } finally {
            if (running && !controlExecutor.isShutdown()) {
                scheduleNext(props.getInterval());
            }
        }
    }

    private void validateResourceConfig(String name, LoaderProperties.ResourceProperties resource) {
        double min = resource.getTargetMin();
        double max = resource.getTargetMax();
        double limit = resource.getHardLimit();
        if (min <= 0 || max <= 0 || limit <= 0 || min >= max || max >= limit || limit > MAX_HARD_LIMIT) {
            throw new IllegalArgumentException(String.format(
                    "Invalid %s config: 0 < targetMin(%.0f) < targetMax(%.0f) < hardLimit(%.0f) <= 90",
                    name, min * 100, max * 100, limit * 100));
        }
    }

    private long pct(double value) {
        return Math.round(value * 100);
    }

    private static final class ControlThreadFactory implements ThreadFactory {
        @Override
        public Thread newThread(Runnable r) {
            Thread thread = new Thread(r, "loader-control-loop");
            thread.setDaemon(true);
            return thread;
        }
    }
}
