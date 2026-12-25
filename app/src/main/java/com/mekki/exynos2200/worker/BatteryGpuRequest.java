package com.mekki.exynos2200.worker;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** SGPU request values, separate from the effective devfreq range. */
final class BatteryGpuRequest {
    static final String BINDING_PREFIX = "sgpu-ski-bound-v1:";
    private static final String NOTE_SHA256 = "f9eb97d54598d74635263f22bb5cc08c7c49d1b61971ada4f79f38310f5f0e17";
    private BatteryGpuRequest() {}

    static boolean supported(String noteSha256, String topology) {
        return NOTE_SHA256.equals(noteSha256) && "sgpu:1000".equals(topology);
    }
    static boolean ownsBinding(String binding) {
        return binding != null && binding.matches(BINDING_PREFIX + "[0-9a-f]{64}");
    }
    static Path discover(String key, String noteSha256, String topology,
                         Path gpu, Path moduleRoot, Path requestRoot) throws IOException {
        if ((!"gpu.min".equals(key) && !"gpu.max".equals(key)) || !supported(noteSha256, topology)) return null;
        Path module = gpu.resolve("device/driver/module");
        Path request = requestRoot.resolve("gpu_" + key.substring(4) + "_clock");
        if (!Files.isReadable(module) || !module.toRealPath().equals(moduleRoot.toRealPath()) ||
                !Files.isReadable(request) || !Files.isWritable(request)) return null;
        return request;
    }
    static String requestValue(String value) {
        if (value == null || !value.matches("[0-9]{1,15}"))
            throw new IllegalArgumentException("GPU request encoding unsupported");
        long number = Long.parseLong(value);
        if (number > Integer.MAX_VALUE)
            throw new IllegalArgumentException("GPU request encoding unsupported");
        return Long.toString(number);
    }
    static String target(String key, String value) {
        if (!"gpu.min".equals(key) && !"gpu.max".equals(key))
            throw new IllegalArgumentException("GPU request field unsupported");
        String requested = requestValue(value);
        return "gpu.max".equals(key) && "0".equals(requested) ?
                Integer.toString(Integer.MAX_VALUE) : requested;
    }
}
