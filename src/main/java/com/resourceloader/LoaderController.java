package com.resourceloader;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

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
        double newMin = body.containsKey("targetMin")
                ? ((Number) body.get("targetMin")).doubleValue() / 100
                : props.getTargetMin();
        double newMax = body.containsKey("targetMax")
                ? ((Number) body.get("targetMax")).doubleValue() / 100
                : props.getTargetMax();
        double newLimit = body.containsKey("hardLimit")
                ? ((Number) body.get("hardLimit")).doubleValue() / 100
                : props.getHardLimit();

        if (newMin <= 0 || newMin >= newMax || newMax >= newLimit || newLimit > 0.90) {
            throw new IllegalArgumentException(
                    "Must satisfy: 0 < targetMin < targetMax < hardLimit <= 90");
        }

        props.setTargetMin(newMin);
        props.setTargetMax(newMax);
        props.setHardLimit(newLimit);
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
                props.setCpuEnabled(enabled);
                break;
            case "mem":
                memLoader.setEnabled(enabled);
                props.setMemEnabled(enabled);
                break;
            case "disk":
                diskLoader.setEnabled(enabled);
                props.setDiskEnabled(enabled);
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
}
