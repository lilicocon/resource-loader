package com.resourceloader;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import java.util.ArrayList;
import java.util.List;

@Component
public class CpuLoader implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(CpuLoader.class);
    private static final int CYCLE_MS = 100;
    private static final double MAX_STEP = 0.025;
    private static final double WARNING_MARGIN = 0.03;
    private static volatile long sink;

    private volatile double dutyCycle = 0.0;
    private volatile boolean running = true;
    private volatile boolean enabled = true;
    private final List<Thread> threads = new ArrayList<>();

    @PostConstruct
    void init() {
        int n = Runtime.getRuntime().availableProcessors();
        for (int i = 0; i < n; i++) {
            Thread t = new Thread(this::worker, "cpu-loader-" + i);
            t.setDaemon(true);
            t.start();
            threads.add(t);
        }
        log.info("CPU loader: {} threads ready", n);
    }

    private void worker() {
        while (running) {
            if (!enabled || dutyCycle < 0.01) {
                sleep(CYCLE_MS);
                continue;
            }
            double duty = dutyCycle;
            long workEnd = System.nanoTime() + (long) (duty * CYCLE_MS * 1_000_000);
            long x = Thread.currentThread().getId();
            while (System.nanoTime() < workEnd) {
                x ^= (x << 13);
                x ^= (x >> 7);
                x ^= (x << 17);
            }
            sink = x;
            long sleepMs = (long) ((1 - duty) * CYCLE_MS);
            if (sleepMs > 0) sleep(sleepMs);
        }
    }

    public void adjust(double current, double target, double hardLimit) {
        if (!enabled) {
            dutyCycle = 0;
            return;
        }
        // 一旦达到硬上限，优先立即止增，而不是继续追目标值。
        if (current >= hardLimit) {
            dutyCycle = Math.max(0, dutyCycle * 0.5);
            return;
        }
        // 预警区提前收缩，避免继续漂移进入硬上限。
        if (current >= hardLimit - WARNING_MARGIN) {
            dutyCycle = Math.max(0, Math.min(dutyCycle * 0.8, dutyCycle - 0.05));
            return;
        }
        double error = target - current;
        double step = error * 0.15;
        step = Math.max(-MAX_STEP, Math.min(MAX_STEP, step));
        dutyCycle = Math.max(0, Math.min(1.0, dutyCycle + step));
    }

    public double getDutyCycle() { return dutyCycle; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean v) { this.enabled = v; if (!v) dutyCycle = 0; }

    @Override
    public void destroy() {
        running = false;
        threads.forEach(Thread::interrupt);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
