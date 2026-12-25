package com.mekki.exynos2200.worker;

/** CPU UFC request on token 75, independent of this process's GPU token 73. */
public final class HyPerCpuPriorityBackend extends HyPerFrequencyPriorityBackend {
    public static HyPerCpuPriorityBackend open(DesiredSource desired) throws Exception {
        AndroidHyperFrequencyAccess io=new AndroidHyperFrequencyAccess(HyPerClockResource.CPU_UFC);
        try { return new HyPerCpuPriorityBackend(io,desired); }
        catch(Exception error) { io.close();throw error; }
    }
    HyPerCpuPriorityBackend(Access access,DesiredSource desired) throws Exception {
        super(access,desired,HyPerClockResource.CPU_UFC);
    }
}
