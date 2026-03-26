package com.resourceloader;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "loader")
public class LoaderProperties {

    // 全局控制循环间隔，单位毫秒。
    private volatile long interval = 5000;
    // DiskLoader 使用的填充文件目录。
    private volatile String fillDir = "./resource-loader-fill";
    // 各资源的独立运行配置，支持分别调节。
    private final ResourceProperties cpu = new ResourceProperties(0.60, 0.80, 0.85, true);
    private final ResourceProperties memory = new ResourceProperties(0.60, 0.80, 0.85, true);
    private final ResourceProperties disk = new ResourceProperties(0.60, 0.80, 0.85, true);
    private boolean cleanOnShutdown = true;

    public ResourceProperties getCpu() { return cpu; }
    public ResourceProperties getMemory() { return memory; }
    public ResourceProperties getDisk() { return disk; }

    public long getInterval() { return interval; }
    public void setInterval(long v) { this.interval = v; }

    public String getFillDir() { return fillDir; }
    public void setFillDir(String v) { this.fillDir = v; }

    public boolean isCleanOnShutdown() { return cleanOnShutdown; }
    public void setCleanOnShutdown(boolean v) { this.cleanOnShutdown = v; }

    public static class ResourceProperties {
        // 目标使用率区间下限。
        private volatile double targetMin;
        // 目标使用率区间上限。
        private volatile double targetMax;
        // 主动增压逻辑不可突破的硬上限。
        private volatile double hardLimit;
        // 当前资源模块的运行开关。
        private volatile boolean enabled;

        public ResourceProperties() {
        }

        public ResourceProperties(double targetMin, double targetMax, double hardLimit, boolean enabled) {
            this.targetMin = targetMin;
            this.targetMax = targetMax;
            this.hardLimit = hardLimit;
            this.enabled = enabled;
        }

        public ResourceProperties copy() {
            return new ResourceProperties(targetMin, targetMax, hardLimit, enabled);
        }

        // 将一份已经校验过的配置快照原子化应用到当前对象。
        public void apply(ResourceProperties other) {
            this.targetMin = other.targetMin;
            this.targetMax = other.targetMax;
            this.hardLimit = other.hardLimit;
            this.enabled = other.enabled;
        }

        public double getTargetMin() { return targetMin; }
        public void setTargetMin(double v) { this.targetMin = v; }

        public double getTargetMax() { return targetMax; }
        public void setTargetMax(double v) { this.targetMax = v; }

        public double getHardLimit() { return hardLimit; }
        public void setHardLimit(double v) { this.hardLimit = v; }

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
    }
}
