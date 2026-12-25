package com.mekki.exynos2200.worker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Entries from /vendor/etc/hyper on the S23 FE and S23 Ultra. */
class HyPerLimitPathTest {
    private val ultraChipset = """{ "Resources": [
        { "Name": "CPUMaxFreq",
          "FreqTablePath" : "/sys/devices/system/cpu/cpufreq_limit/cpufreq_table",
          "BoostPath" : "/sys/devices/system/cpu/cpufreq_limit/cpufreq_max_limit",
          "HighFreqLimitNum": "7" },
        { "Name": "CPULittleMaxFreq", "Handler": "qc", "BoostPath": "0x40804100", "DefaultValue": "100#" },
        { "Name": "CoreNumBigMin", "Values": [ "3","4" ] },
        { "Name": "GPUMinFreq", "DefaultValue": "220" } ],
        "Hints": [ { "Hint": "AMS_RESUME", "ResoureList": [ { "Resource" : "CPUMaxFreq", "Value" : "1" } ] } ] }"""
    private val feVendor = """{ "Resources": [
        { "Name": "CPUMaxFreq", "ID": "0x12001002", "Handler": "sysfs", "BoostPath": "/sys/power/cpufreq_max_limit" },
        { "Name": "GPUMaxFreq", "ID": "0x20001002", "Handler": "sysfs", "BoostPath": "/sys/kernel/gpu/gpu_max_clock" } ] }"""

    @Test fun samsungConfigNamesTheLimitFile() {
        assertEquals("/sys/devices/system/cpu/cpufreq_limit/cpufreq_max_limit",
            AndroidHyperFrequencyAccess.boostPath(ultraChipset, "CPUMaxFreq"))
        assertEquals("/sys/power/cpufreq_max_limit", AndroidHyperFrequencyAccess.boostPath(feVendor, "CPUMaxFreq"))
        assertEquals("/sys/kernel/gpu/gpu_max_clock", AndroidHyperFrequencyAccess.boostPath(feVendor, "GPUMaxFreq"))
    }

    @Test fun vendorOpcodesAndUnsafePathsAreNotFiles() {
        assertNull(AndroidHyperFrequencyAccess.boostPath(ultraChipset, "CPULittleMaxFreq"))
        assertNull(AndroidHyperFrequencyAccess.boostPath(ultraChipset, "GPUMinFreq"))
        assertNull(AndroidHyperFrequencyAccess.boostPath(ultraChipset, "Missing"))
        assertNull(AndroidHyperFrequencyAccess.boostPath("""{"Name":"X","BoostPath":"/sys/../data/x"}""", "X"))
        assertNull(AndroidHyperFrequencyAccess.boostPath("""{"Name":"X","BoostPath":"/data/x"}""", "X"))
    }
}
