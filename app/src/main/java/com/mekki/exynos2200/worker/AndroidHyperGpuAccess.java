package com.mekki.exynos2200.worker;

/** GPU entry point, scoped to token 73. */
final class AndroidHyperGpuAccess extends AndroidHyperFrequencyAccess implements HyPerGpuPriorityBackend.Access {
    AndroidHyperGpuAccess() throws Exception { super(HyPerClockResource.GPU); }
}
