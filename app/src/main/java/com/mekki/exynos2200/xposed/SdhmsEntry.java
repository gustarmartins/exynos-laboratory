package com.mekki.exynos2200.xposed;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public final class SdhmsEntry implements IXposedHookLoadPackage {
    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam != null && SdhmsHookContract.SDHMS_PACKAGE.equals(lpparam.packageName)) {
            SdhmsThermalHook.install(lpparam);
        }
    }
}
