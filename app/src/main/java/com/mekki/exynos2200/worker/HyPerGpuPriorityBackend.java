package com.mekki.exynos2200.worker;

public final class HyPerGpuPriorityBackend extends HyPerFrequencyPriorityBackend {
    interface Access extends HyPerFrequencyPriorityBackend.Access { }
    public static HyPerGpuPriorityBackend open(DesiredSource desired) throws Exception {
        AndroidHyperGpuAccess io=new AndroidHyperGpuAccess();
        try { return new HyPerGpuPriorityBackend(io,desired); }
        catch(Exception error) { io.close();throw error; }
    }
    HyPerGpuPriorityBackend(Access access,DesiredSource desired) throws Exception {
        super(access,desired,HyPerClockResource.GPU);
    }
}
