package com.resourceloader;

import org.springframework.web.bind.annotation.*;

import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.util.Collections;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class LoaderController {

    private final LoaderService service;
    private final LoaderProperties props;
    private final CpuLoader cpuLoader;
    private final MemoryLoader memLoader;
    private final DiskLoader diskLoader;

    public LoaderController(LoaderService service, LoaderProperties props,
                            CpuLoader cpuLoader, MemoryLoader memLoader, DiskLoader diskLoader) {
        this.service = service;
        this.props = props;
        this.cpuLoader = cpuLoader;
        this.memLoader = memLoader;
        this.diskLoader = diskLoader;
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        return service.getStatus();
    }

    @PostMapping("/config")
    public Map<String, Object> updateConfig(@RequestBody Map<String, Object> body,
                                            HttpServletRequest request) {
        checkLocalAccess(request);
        LoaderProperties.ResourceProperties cpu = props.getCpu().copy();
        LoaderProperties.ResourceProperties memory = props.getMemory().copy();
        LoaderProperties.ResourceProperties disk = props.getDisk().copy();

        // 兼容旧版平铺参数，随后再由分资源对象做更细粒度覆盖。
        applyGlobalTargetOverrides(body, cpu, memory, disk);
        applyResourceOverrides(readMap(body, "cpu"), cpu);
        applyResourceOverrides(readMap(body, "memory"), memory);
        applyResourceOverrides(readMap(body, "disk"), disk);

        long interval = body.containsKey("intervalMs")
                ? readLong(body.get("intervalMs"), "intervalMs")
                : (body.containsKey("interval")
                ? readLong(body.get("interval"), "interval")
                : props.getInterval());

        // 在修改运行中配置前，先校验完整快照，避免应用半合法状态。
        service.validateRuntimeConfig(interval, cpu, memory, disk);

        props.setInterval(interval);
        props.getCpu().apply(cpu);
        props.getMemory().apply(memory);
        props.getDisk().apply(disk);

        cpuLoader.setEnabled(props.getCpu().isEnabled());
        memLoader.setEnabled(props.getMemory().isEnabled());
        diskLoader.setEnabled(props.getDisk().isEnabled());
        return service.getStatus();
    }

    @PostMapping("/module/{name}")
    public Map<String, Object> toggleModule(@PathVariable String name,
                                            @RequestBody Map<String, Boolean> body,
                                            HttpServletRequest request) {
        checkLocalAccess(request);
        boolean enabled = body.getOrDefault("enabled", true);
        switch (name) {
            case "cpu":
                cpuLoader.setEnabled(enabled);
                props.getCpu().setEnabled(enabled);
                break;
            case "mem":
                memLoader.setEnabled(enabled);
                props.getMemory().setEnabled(enabled);
                break;
            case "disk":
                diskLoader.setEnabled(enabled);
                props.getDisk().setEnabled(enabled);
                break;
            default:
                throw new IllegalArgumentException("Unknown module: " + name);
        }
        return service.getStatus();
    }

    @PostMapping("/disk/clean")
    public Map<String, String> cleanDisk(HttpServletRequest request) {
        checkLocalAccess(request);
        diskLoader.cleanAll();
        return Collections.singletonMap("message", "Fill files cleaned");
    }

    private void checkLocalAccess(HttpServletRequest request) {
        String remote = request.getRemoteAddr();
        if (!isLoopbackAddress(remote)) {
            throw new SecurityException("Management API restricted to localhost, remote=" + remote);
        }
    }

    static boolean isLoopbackAddress(String remote) {
        try {
            return InetAddress.getByName(remote).isLoopbackAddress();
        } catch (Exception e) {
            return false;
        }
    }

    private void applyGlobalTargetOverrides(Map<String, Object> body,
                                            LoaderProperties.ResourceProperties cpu,
                                            LoaderProperties.ResourceProperties memory,
                                            LoaderProperties.ResourceProperties disk) {
        if (body.containsKey("targetMin")) {
            double value = readPercent(body.get("targetMin"), "targetMin");
            cpu.setTargetMin(value);
            memory.setTargetMin(value);
            disk.setTargetMin(value);
        }
        if (body.containsKey("targetMax")) {
            double value = readPercent(body.get("targetMax"), "targetMax");
            cpu.setTargetMax(value);
            memory.setTargetMax(value);
            disk.setTargetMax(value);
        }
        if (body.containsKey("hardLimit")) {
            double value = readPercent(body.get("hardLimit"), "hardLimit");
            cpu.setHardLimit(value);
            memory.setHardLimit(value);
            disk.setHardLimit(value);
        }
    }

    private void applyResourceOverrides(Map<String, Object> source, LoaderProperties.ResourceProperties target) {
        if (source.isEmpty()) {
            return;
        }
        // 嵌套资源对象中的值只作用于对应资源本身。
        if (source.containsKey("targetMin")) {
            target.setTargetMin(readPercent(source.get("targetMin"), "targetMin"));
        }
        if (source.containsKey("targetMax")) {
            target.setTargetMax(readPercent(source.get("targetMax"), "targetMax"));
        }
        if (source.containsKey("hardLimit")) {
            target.setHardLimit(readPercent(source.get("hardLimit"), "hardLimit"));
        }
        if (source.containsKey("enabled")) {
            target.setEnabled(readBoolean(source.get("enabled"), "enabled"));
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readMap(Map<String, Object> body, String key) {
        Object value = body.get(key);
        if (value == null) {
            return Collections.emptyMap();
        }
        if (!(value instanceof Map<?, ?>)) {
            throw new IllegalArgumentException(key + " must be an object");
        }
        return (Map<String, Object>) value;
    }

    private double readPercent(Object value, String field) {
        return readNumber(value, field) / 100.0;
    }

    private long readLong(Object value, String field) {
        return Math.round(readNumber(value, field));
    }

    private double readNumber(Object value, String field) {
        if (!(value instanceof Number)) {
            throw new IllegalArgumentException(field + " must be numeric");
        }
        return ((Number) value).doubleValue();
    }

    private boolean readBoolean(Object value, String field) {
        if (!(value instanceof Boolean)) {
            throw new IllegalArgumentException(field + " must be boolean");
        }
        return (Boolean) value;
    }
}
