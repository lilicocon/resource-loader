package com.resourceloader;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "loader")
public class LoaderProperties {

    private volatile double targetMin = 0.60;
    private volatile double targetMax = 0.80;
    private volatile double hardLimit = 0.85;
    private long interval = 5000;
    private String fillDir = "/tmp/resource-loader-fill";
    private volatile boolean cpuEnabled = true;
    private volatile boolean memEnabled = true;
    private volatile boolean diskEnabled = true;
    private boolean cleanOnShutdown = true;

    public double getTargetMin() { return targetMin; }
    public void setTargetMin(double v) { this.targetMin = v; }

    public double getTargetMax() { return targetMax; }
    public void setTargetMax(double v) { this.targetMax = v; }

    public double getHardLimit() { return hardLimit; }
    public void setHardLimit(double v) { this.hardLimit = v; }

    public long getInterval() { return interval; }
    public void setInterval(long v) { this.interval = v; }

    public String getFillDir() { return fillDir; }
    public void setFillDir(String v) { this.fillDir = v; }

    public boolean isCpuEnabled() { return cpuEnabled; }
    public void setCpuEnabled(boolean v) { this.cpuEnabled = v; }

    public boolean isMemEnabled() { return memEnabled; }
    public void setMemEnabled(boolean v) { this.memEnabled = v; }

    public boolean isDiskEnabled() { return diskEnabled; }
    public void setDiskEnabled(boolean v) { this.diskEnabled = v; }

    public boolean isCleanOnShutdown() { return cleanOnShutdown; }
    public void setCleanOnShutdown(boolean v) { this.cleanOnShutdown = v; }
}
