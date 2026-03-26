package com.resourceloader;

import java.util.Random;

public class ResourceTarget {

    private final double maxDriftPerCycle;
    private final long minHoldMs;
    private final long maxHoldMs;
    private final Random rng = new Random();

    private volatile double current;
    private volatile double goal;
    private volatile long nextChangeTime;

    ResourceTarget(double initMin, double initMax,
                   double maxDriftPerCycle, long minHoldMs, long maxHoldMs) {
        this.maxDriftPerCycle = maxDriftPerCycle;
        this.minHoldMs = minHoldMs;
        this.maxHoldMs = maxHoldMs;
        this.current = initMin + rng.nextDouble() * (initMax - initMin);
        this.goal = current;
        this.nextChangeTime = System.currentTimeMillis() + holdDuration();
    }

    public double next(double min, double max) {
        long now = System.currentTimeMillis();

        if (now >= nextChangeTime) {
            goal = min + rng.nextDouble() * (max - min);
            nextChangeTime = now + holdDuration();
        }

        goal = Math.max(min, Math.min(max, goal));

        double diff = goal - current;
        if (Math.abs(diff) <= maxDriftPerCycle) {
            current = goal;
        } else {
            current += Math.signum(diff) * maxDriftPerCycle;
        }

        double noise = rng.nextGaussian() * 0.003;
        return Math.max(min, Math.min(max, current + noise));
    }

    public double getCurrent() { return current; }
    public double getGoal() { return goal; }

    private long holdDuration() {
        return minHoldMs + (long) (rng.nextDouble() * (maxHoldMs - minHoldMs));
    }
}
