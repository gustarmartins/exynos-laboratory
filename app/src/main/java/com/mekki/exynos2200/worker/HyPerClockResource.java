package com.mekki.exynos2200.worker;

public enum HyPerClockResource {
    GPU(0x20001002,73,"GPUMaxFreq","/sys/class/devfreq/16e00000.sgpu/max_freq",
            "gpu","GPU_PRIORITY_","gpu-sessions","gpu_max",true),
    CPU_UFC(0x12001002,75,"CPUMaxFreq","/sys/devices/platform/exynos-ufcc/ufc/cpufreq_max_limit",
            "cpu_ufc","CPU_PRIORITY_","cpu-sessions","ufc_selector",true),
    LITTLE_HEADROOM(0x11001001,77,"CPULittleMinFreq","/sys/devices/system/cpu/cpufreq/policy0/scaling_max_freq",
            "little_headroom","LITTLE_HEADROOM_","little-sessions","little_max",false);

    final int resourceId,token;
    final String dumpName,effectivePath,wireKey,intentPrefix,sessionDirectory,effectiveKind;
    final boolean priority;
    HyPerClockResource(int resourceId,int token,String dumpName,String effectivePath,
                       String wireKey,String intentPrefix,String sessionDirectory,String effectiveKind,boolean priority) {
        this.resourceId=resourceId;
        this.token=token;
        this.dumpName=dumpName;
        this.effectivePath=effectivePath;
        this.wireKey=wireKey;
        this.intentPrefix=intentPrefix;
        this.sessionDirectory=sessionDirectory;
        this.effectiveKind=effectiveKind;
        this.priority=priority;
    }
    boolean validEffective(int value) {
        // UFC reports a selector, also when released. It is not a cluster clock.
        return this==CPU_UFC ? value>=-1 : value>0;
    }
}
