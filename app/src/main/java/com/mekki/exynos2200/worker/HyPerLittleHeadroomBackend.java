package com.mekki.exynos2200.worker;

public final class HyPerLittleHeadroomBackend extends HyPerFrequencyPriorityBackend {
    public static HyPerLittleHeadroomBackend open(DesiredSource desired) throws Exception {
        Access io=new AndroidHyperFrequencyAccess(HyPerClockResource.LITTLE_HEADROOM);
        try { return new HyPerLittleHeadroomBackend(io,desired); }
        catch(Exception error) { io.close(); throw error; }
    }
    HyPerLittleHeadroomBackend(Access access,DesiredSource desired) throws Exception {
        super(access,desired,HyPerClockResource.LITTLE_HEADROOM);
    }
}
