package com.mekki.exynos2200.perf

import kotlin.math.abs
import kotlin.math.roundToInt

enum class EnergyZone {
    EFFICIENT,
    SWEET_SPOT,
    STEEP,
    CLIFF,
}

data class EnergyOppPoint(
    val freqKhz: Long,
    val capacity: Int,
    /** Dynamic per-core power in mW (null when kernel only exposes capacity/DPC without OPP voltages). */
    val powerMwPerCore: Int?,
    val allCoresPowerMw: Int?,
    val efficiencyMwPerCap: Double?,
    /** Marginal power elasticity vs previous step: (% power jump) / (% speed jump). */
    val elasticity: Double?,
    val speedGainPct: Double?,
    val powerJumpPct: Double?,
    val zone: EnergyZone,
)

data class ClusterEnergyCurve(
    val policyId: String,
    val label: String,
    val cores: String,
    val coreCount: Int,
    val activeMaxKhz: Long,
    val points: List<EnergyOppPoint>,
    val sweetSpotKhz: Long?,
    val cliffStartKhz: Long?,
    val maxCapacity: Int,
    val dynamicPowerCoeff: Int?,
) {
    val hasExactPower: Boolean get() = points.any { it.powerMwPerCore != null }

    fun pointAtOrBelow(freqKhz: Long): EnergyOppPoint? {
        if (points.isEmpty()) return null
        return points.lastOrNull { it.freqKhz <= freqKhz } ?: points.first()
    }

    fun pointNearest(freqKhz: Long): EnergyOppPoint? {
        if (points.isEmpty()) return null
        return points.minByOrNull { abs(it.freqKhz - freqKhz) }
    }
}

data class CrossClusterCrossover(
    val biggerClusterLabel: String,
    val biggerPolicyId: String,
    val smallerClusterLabel: String,
    val smallerPolicyId: String,
    val biggerMinKhz: Long,
    val biggerMaxKhz: Long,
    val biggerMinEff: Double,
    val biggerMaxEff: Double,
    val smallerMinKhz: Long,
    val smallerMaxKhz: Long,
    val smallerMinEff: Double,
    val smallerMaxEff: Double,
)

data class SharedRailNote(
    val clusterLabel: String,
    val coreCount: Int,
    val sweetKhz: Long,
    val cliffKhz: Long,
    val perCoreDeltaMw: Int,
    val allCoresDeltaMw: Int,
    val speedGainPct: Double,
    val powerJumpPct: Double,
)

data class LeakageHeatNote(
    val clusterLabel: String,
    val voltageMv: Int,
    val coolTempC: Int,
    val hotTempC: Int,
    val coolMwPerCore: Int,
    val hotMwPerCore: Int,
    val ratio: Double,
    val samples: List<Pair<Int, Int>>,
)

data class DsuEnergySummary(
    val points: List<Pair<Long, Int>>,
    val minKhz: Long,
    val minMw: Int,
    val maxKhz: Long,
    val maxMw: Int,
)

data class EnergyMapAnalysis(
    val source: EnergyModelSource,
    val clusters: List<ClusterEnergyCurve>,
    val crossovers: List<CrossClusterCrossover>,
    val sharedRailNotes: List<SharedRailNote>,
    val leakageNote: LeakageHeatNote?,
    val dsu: DsuEnergySummary?,
) {
    val hasExactPower: Boolean get() = clusters.any { it.hasExactPower }
    val hasAnyData: Boolean get() = clusters.isNotEmpty()
}

data class ClusterCompareRow(
    val policyId: String,
    val label: String,
    val coreCount: Int,
    val aKhz: Long,
    val bKhz: Long,
    val aCap: Int,
    val bCap: Int,
    val aPerCoreMw: Int,
    val bPerCoreMw: Int,
    val aAllCoresMw: Int,
    val bAllCoresMw: Int,
    val aEff: Double,
    val bEff: Double,
    val aZone: EnergyZone,
    val bZone: EnergyZone,
) {
    val allCoresDeltaMw: Int get() = bAllCoresMw - aAllCoresMw
    val speedDeltaPct: Double get() = if (aCap > 0) ((bCap - aCap) * 100.0 / aCap) else 0.0
    val powerDeltaPct: Double get() = if (aPerCoreMw > 0) ((bPerCoreMw - aPerCoreMw) * 100.0 / aPerCoreMw) else 0.0
}

enum class CompareWinner {
    A,
    B,
    TIE,
}

data class SetupComparison(
    val rows: List<ClusterCompareRow>,
    val aAllCoreMw: Int,
    val bAllCoreMw: Int,
    val aTotalCap: Int,
    val bTotalCap: Int,
    val aPeakSingleCap: Int,
    val bPeakSingleCap: Int,
    val aPeakSingleMw: Int,
    val bPeakSingleMw: Int,
    val aPeakSingleLabel: String,
    val bPeakSingleLabel: String,
    val dailyWinner: CompareWinner,
    val sustainedWinner: CompareWinner,
    val dailyWorkhorseDeltaMw: Int,
    val peakSingleSpeedDiffPct: Double,
    val peakSinglePowerDiffMw: Int,
)

object EnergyCurveAnalyzer {

    fun analyze(
        clusters: List<PerfCluster>,
        model: EmsEnergyModel?,
    ): EnergyMapAnalysis {
        if (clusters.isEmpty() || model == null || !model.hasAnyEnergyMetadata) {
            return EnergyMapAnalysis(
                source = model?.source ?: EnergyModelSource.NONE,
                clusters = emptyList(),
                crossovers = emptyList(),
                sharedRailNotes = emptyList(),
                leakageNote = null,
                dsu = null,
            )
        }

        val sorted = clusters.sortedBy { it.id.removePrefix("policy").toIntOrNull() ?: Int.MAX_VALUE }
        val curves = sorted.mapIndexedNotNull { idx, cluster ->
            buildClusterCurve(cluster, shortClusterLabel(cluster.id, idx, sorted.size), model)
        }

        val crossovers = detectCrossovers(curves)
        val sharedRailNotes = detectSharedRailNotes(curves)
        val leakageNote = buildLeakageNote(curves, model.staticTables)
        val dsu = model.dsuTable.takeIf { it.size >= 2 }?.let { pts ->
            DsuEnergySummary(
                points = pts,
                minKhz = pts.first().first,
                minMw = pts.first().second,
                maxKhz = pts.last().first,
                maxMw = pts.last().second,
            )
        }

        return EnergyMapAnalysis(
            source = model.source,
            clusters = curves,
            crossovers = crossovers,
            sharedRailNotes = sharedRailNotes,
            leakageNote = leakageNote,
            dsu = dsu,
        )
    }

    private fun buildClusterCurve(
        cluster: PerfCluster,
        label: String,
        model: EmsEnergyModel,
    ): ClusterEnergyCurve? {
        val freqs = cluster.frequenciesKhz.filter { it > 0L }.sorted()
        if (freqs.isEmpty()) return null
        val coreCount = parseCoreCount(cluster.cores)
        val dpc = model.dynamicPowerCoeff[cluster.id]
        val emsDyn = model.dynamicPowerMw[cluster.id]
        val emsCaps = model.capacities[cluster.id]
        val dbgOpps = model.debugfsOpps[cluster.id]
        val maxCap = emsCaps?.maxOrNull()
            ?: model.cpuCapacities[cluster.id]
            ?: inferFallbackMaxCap(cluster, freqs)

        val rawPoints: List<Triple<Long, Int, Int?>> = when {
            !emsDyn.isNullOrEmpty() -> {
                freqs.mapIndexed { idx, freq ->
                    val power = interpolateOrIndex(emsDyn, idx, freqs, freq)
                    val cap = if (!emsCaps.isNullOrEmpty() && emsCaps.size == emsDyn.size) {
                        interpolateOrIndex(emsCaps, idx, freqs, freq)
                    } else {
                        ((maxCap.toDouble() * freq) / freqs.last()).roundToInt().coerceAtLeast(1)
                    }
                    Triple(freq, cap.coerceAtLeast(1), power.coerceAtLeast(1))
                }
            }
            !dbgOpps.isNullOrEmpty() -> {
                dbgOpps.map { opp ->
                    val cap = ((maxCap.toDouble() * opp.freqKhz) / dbgOpps.last().freqKhz)
                        .roundToInt().coerceAtLeast(1)
                    Triple(opp.freqKhz, cap, opp.powerMw.coerceAtLeast(1))
                }
            }
            model.cpuCapacities[cluster.id] != null || dpc != null -> {
                freqs.map { freq ->
                    val cap = ((maxCap.toDouble() * freq) / freqs.last()).roundToInt().coerceAtLeast(1)
                    Triple(freq, cap, null)
                }
            }
            else -> return null
        }

        val hasPower = rawPoints.any { it.third != null }
        val built = mutableListOf<EnergyOppPoint>()
        var cliffStarted = false
        var sweetSpotKhz: Long? = null
        var cliffStartKhz: Long? = null

        for (i in rawPoints.indices) {
            val (freq, cap, mw) = rawPoints[i]
            val allMw = mw?.let { it * coreCount }
            val eff = mw?.let { it.toDouble() / cap }
            val prev = if (i > 0) rawPoints[i - 1] else null

            val speedGainPct = if (prev != null && prev.second > 0) {
                (cap - prev.second) * 100.0 / prev.second
            } else null

            val powerJumpPct = if (prev != null && mw != null && prev.third != null && prev.third!! > 0) {
                (mw - prev.third!!) * 100.0 / prev.third!!
            } else null

            val elasticity = if (speedGainPct != null && speedGainPct > 0.5 && powerJumpPct != null) {
                powerJumpPct / speedGainPct
            } else null

            val zone = if (!hasPower) {
                // Without OPP voltages, mark zones gently by clock percentile so UI stays consistent.
                val frac = i.toDouble() / (rawPoints.size - 1).coerceAtLeast(1)
                when {
                    frac <= 0.55 -> EnergyZone.EFFICIENT
                    frac <= 0.78 -> EnergyZone.SWEET_SPOT
                    else -> EnergyZone.STEEP
                }
            } else {
                // Only flag a voltage cliff in the upper half of the OPP table (avoids small-integer
                // rounding noise on low-mW idle steps like 21 -> 33 mW).
                val inUpperHalf = i >= (rawPoints.size / 2)
                if (!cliffStarted && inUpperHalf && elasticity != null && elasticity >= 2.95) {
                    cliffStarted = true
                    cliffStartKhz = freq
                }
                when {
                    cliffStarted -> EnergyZone.CLIFF
                    inUpperHalf && elasticity != null && elasticity >= 2.35 -> EnergyZone.STEEP
                    inUpperHalf && elasticity != null && elasticity >= 1.80 -> EnergyZone.SWEET_SPOT
                    else -> EnergyZone.EFFICIENT
                }
            }

            if (hasPower && !cliffStarted && (zone == EnergyZone.EFFICIENT || zone == EnergyZone.SWEET_SPOT)) {
                sweetSpotKhz = freq
            }

            built += EnergyOppPoint(
                freqKhz = freq,
                capacity = cap,
                powerMwPerCore = mw,
                allCoresPowerMw = allMw,
                efficiencyMwPerCap = eff,
                elasticity = elasticity,
                speedGainPct = speedGainPct,
                powerJumpPct = powerJumpPct,
                zone = zone,
            )
        }

        // If every step stayed below cliff/steep (very flat voltage curve), sweet spot is the ~80% OPP.
        if (hasPower && sweetSpotKhz == null && built.isNotEmpty()) {
            sweetSpotKhz = built[(built.lastIndex * 0.75).roundToInt().coerceIn(0, built.lastIndex)].freqKhz
        }

        return ClusterEnergyCurve(
            policyId = cluster.id,
            label = label,
            cores = cluster.cores,
            coreCount = coreCount,
            activeMaxKhz = cluster.maxKhz.takeIf { it > 0L } ?: freqs.last(),
            points = built,
            sweetSpotKhz = sweetSpotKhz,
            cliffStartKhz = cliffStartKhz,
            maxCapacity = maxCap,
            dynamicPowerCoeff = dpc,
        )
    }

    /**
     * Finds cases where a bigger cluster is MORE efficient (lower mW/cap) than a smaller cluster
     * at the same or higher compute capacity — e.g. Cortex-X2 @ 1.54-2.21 GHz vs A710 @ 1.92-2.21 GHz.
     */
    private fun detectCrossovers(curves: List<ClusterEnergyCurve>): List<CrossClusterCrossover> {
        val out = mutableListOf<CrossClusterCrossover>()
        for (i in 0 until curves.lastIndex) {
            val small = curves[i]
            val big = curves[i + 1]
            if (!small.hasExactPower || !big.hasExactPower) continue
            val smallTopPoints = small.points.filter {
                it.zone != EnergyZone.EFFICIENT && it.efficiencyMwPerCap != null
            }.ifEmpty { small.points.takeLast(4) }
            if (smallTopPoints.isEmpty()) continue
            val smallMinCap = smallTopPoints.minOf { it.capacity }
            val smallWorstEff = smallTopPoints.maxOf { it.efficiencyMwPerCap ?: 0.0 }
            val smallBestEff = smallTopPoints.minOf { it.efficiencyMwPerCap ?: Double.MAX_VALUE }

            val betterBig = big.points.filter { bp ->
                val eff = bp.efficiencyMwPerCap ?: return@filter false
                bp.capacity >= smallMinCap && eff < smallBestEff * 0.98
            }
            if (betterBig.size >= 2) {
                out += CrossClusterCrossover(
                    biggerClusterLabel = big.label,
                    biggerPolicyId = big.policyId,
                    smallerClusterLabel = small.label,
                    smallerPolicyId = small.policyId,
                    biggerMinKhz = betterBig.first().freqKhz,
                    biggerMaxKhz = betterBig.last().freqKhz,
                    biggerMinEff = betterBig.minOf { it.efficiencyMwPerCap!! },
                    biggerMaxEff = betterBig.maxOf { it.efficiencyMwPerCap!! },
                    smallerMinKhz = smallTopPoints.first().freqKhz,
                    smallerMaxKhz = smallTopPoints.last().freqKhz,
                    smallerMinEff = smallBestEff,
                    smallerMaxEff = smallWorstEff,
                )
            }
        }
        return out
    }

    private fun detectSharedRailNotes(curves: List<ClusterEnergyCurve>): List<SharedRailNote> {
        return curves.mapNotNull { c ->
            if (!c.hasExactPower || c.coreCount < 2) return@mapNotNull null
            val sweetKhz = c.sweetSpotKhz ?: return@mapNotNull null
            val cliffKhz = c.cliffStartKhz ?: return@mapNotNull null
            if (cliffKhz <= sweetKhz) return@mapNotNull null
            val sweetPt = c.pointAtOrBelow(sweetKhz) ?: return@mapNotNull null
            val cliffPt = c.pointAtOrBelow(cliffKhz) ?: return@mapNotNull null
            val sMw = sweetPt.powerMwPerCore ?: return@mapNotNull null
            val cMw = cliffPt.powerMwPerCore ?: return@mapNotNull null
            val delta = cMw - sMw
            if (delta < 80) return@mapNotNull null
            val speedGain = (cliffPt.capacity - sweetPt.capacity) * 100.0 / sweetPt.capacity.coerceAtLeast(1)
            val powerJump = delta * 100.0 / sMw.coerceAtLeast(1)
            SharedRailNote(
                clusterLabel = c.label,
                coreCount = c.coreCount,
                sweetKhz = sweetKhz,
                cliffKhz = cliffKhz,
                perCoreDeltaMw = delta,
                allCoresDeltaMw = delta * c.coreCount,
                speedGainPct = speedGain,
                powerJumpPct = powerJump,
            )
        }
    }

    private fun buildLeakageNote(
        curves: List<ClusterEnergyCurve>,
        staticTables: Map<String, EmsStaticTable>,
    ): LeakageHeatNote? {
        if (staticTables.isEmpty()) return null
        // Prefer the middle (workhorse multi-core) cluster, otherwise the largest cluster with a table.
        val preferred = curves.getOrNull(1)?.takeIf { it.policyId in staticTables }
            ?: curves.lastOrNull { it.policyId in staticTables }
            ?: return null
        val table = staticTables[preferred.policyId] ?: return null
        val nominalMv = 800
        val coolC = 40
        val hotC = 75
        val coolMw = table.lookupMw(nominalMv.toDouble(), coolC.toDouble()).roundToInt()
        val hotMw = table.lookupMw(nominalMv.toDouble(), hotC.toDouble()).roundToInt()
        if (coolMw <= 0 || hotMw <= coolMw) return null
        val sampleTemps = listOf(30, 45, 60, 75, 90)
        val samples = sampleTemps.map { t -> t to table.lookupMw(nominalMv.toDouble(), t.toDouble()).roundToInt() }
        return LeakageHeatNote(
            clusterLabel = preferred.label,
            voltageMv = nominalMv,
            coolTempC = coolC,
            hotTempC = hotC,
            coolMwPerCore = coolMw,
            hotMwPerCore = hotMw,
            ratio = hotMw.toDouble() / coolMw.toDouble(),
            samples = samples,
        )
    }

    fun compareSetups(
        analysis: EnergyMapAnalysis,
        setupAKhz: Map<String, Long>,
        setupBKhz: Map<String, Long>,
    ): SetupComparison? {
        val exactCurves = analysis.clusters.filter { it.hasExactPower }
        if (exactCurves.isEmpty()) return null

        val rows = exactCurves.mapNotNull { c ->
            val aFreq = setupAKhz[c.policyId] ?: c.activeMaxKhz
            val bFreq = setupBKhz[c.policyId] ?: c.sweetSpotKhz ?: c.activeMaxKhz
            val aPt = c.pointNearest(aFreq) ?: return@mapNotNull null
            val bPt = c.pointNearest(bFreq) ?: return@mapNotNull null
            val aMw = aPt.powerMwPerCore ?: return@mapNotNull null
            val bMw = bPt.powerMwPerCore ?: return@mapNotNull null
            ClusterCompareRow(
                policyId = c.policyId,
                label = c.label,
                coreCount = c.coreCount,
                aKhz = aPt.freqKhz,
                bKhz = bPt.freqKhz,
                aCap = aPt.capacity,
                bCap = bPt.capacity,
                aPerCoreMw = aMw,
                bPerCoreMw = bMw,
                aAllCoresMw = aMw * c.coreCount,
                bAllCoresMw = bMw * c.coreCount,
                aEff = aPt.efficiencyMwPerCap ?: (aMw.toDouble() / aPt.capacity),
                bEff = bPt.efficiencyMwPerCap ?: (bMw.toDouble() / bPt.capacity),
                aZone = aPt.zone,
                bZone = bPt.zone,
            )
        }
        if (rows.isEmpty()) return null

        val aAllCore = rows.sumOf { it.aAllCoresMw }
        val bAllCore = rows.sumOf { it.bAllCoresMw }
        val aTotalCap = rows.sumOf { it.aCap * it.coreCount }
        val bTotalCap = rows.sumOf { it.bCap * it.coreCount }

        val peakRow = rows.last()
        val aPeakCap = rows.maxOf { it.aCap }
        val bPeakCap = rows.maxOf { it.bCap }
        val aPeakRow = rows.maxBy { it.aCap }
        val bPeakRow = rows.maxBy { it.bCap }

        // Daily / bursty use: multi-core workhorse clusters (all clusters except single-core prime)
        // dominate continuous draw, while single-thread peak gives burst snappiness.
        val workhorseRows = rows.filter { it.coreCount > 1 }.ifEmpty { rows }
        val aWorkhorseMw = workhorseRows.sumOf { it.aAllCoresMw }
        val bWorkhorseMw = workhorseRows.sumOf { it.bAllCoresMw }
        val workhorseDelta = bWorkhorseMw - aWorkhorseMw // > 0 means B draws more on workhorse cores
        val peakSpeedDiffPct = if (aPeakCap > 0) (bPeakCap - aPeakCap) * 100.0 / aPeakCap else 0.0
        val peakPowerDiffMw = peakRow.bPerCoreMw - peakRow.aPerCoreMw

        val dailyScoreA = -aWorkhorseMw / 100.0 + (aPeakCap / 250.0)
        val dailyScoreB = -bWorkhorseMw / 100.0 + (bPeakCap / 250.0)
        val dailyWinner = when {
            abs(aWorkhorseMw - bWorkhorseMw) < 60 && abs(peakSpeedDiffPct) < 3.0 -> CompareWinner.TIE
            dailyScoreA > dailyScoreB + 0.35 -> CompareWinner.A
            dailyScoreB > dailyScoreA + 0.35 -> CompareWinner.B
            else -> CompareWinner.TIE
        }

        // Sustained / gaming load: lower single-core peak hotspot + lower all-core ceiling wins
        // thermal/battery endurance when threads pin the prime/mid rails.
        val sustainedCostA = peakRow.aPerCoreMw * 1.35 + aAllCore * 0.45
        val sustainedCostB = peakRow.bPerCoreMw * 1.35 + bAllCore * 0.45
        val sustainedWinner = when {
            abs(sustainedCostA - sustainedCostB) < 120.0 -> CompareWinner.TIE
            sustainedCostA < sustainedCostB -> CompareWinner.A
            else -> CompareWinner.B
        }

        return SetupComparison(
            rows = rows,
            aAllCoreMw = aAllCore,
            bAllCoreMw = bAllCore,
            aTotalCap = aTotalCap,
            bTotalCap = bTotalCap,
            aPeakSingleCap = aPeakCap,
            bPeakSingleCap = bPeakCap,
            aPeakSingleMw = aPeakRow.aPerCoreMw,
            bPeakSingleMw = bPeakRow.bPerCoreMw,
            aPeakSingleLabel = aPeakRow.label,
            bPeakSingleLabel = bPeakRow.label,
            dailyWinner = dailyWinner,
            sustainedWinner = sustainedWinner,
            dailyWorkhorseDeltaMw = workhorseDelta,
            peakSingleSpeedDiffPct = peakSpeedDiffPct,
            peakSinglePowerDiffMw = peakPowerDiffMw,
        )
    }

    private fun interpolateOrIndex(table: List<Int>, idx: Int, freqs: List<Long>, freq: Long): Int {
        if (table.size == freqs.size) return table[idx]
        val minF = freqs.first().toDouble()
        val maxF = freqs.last().toDouble()
        if (maxF <= minF) return table.last()
        val frac = ((freq - minF) / (maxF - minF)).coerceIn(0.0, 1.0)
        val pos = frac * table.lastIndex
        val i0 = pos.toInt().coerceIn(0, table.lastIndex)
        val i1 = (i0 + 1).coerceAtMost(table.lastIndex)
        val t = pos - i0
        return (table[i0] + (table[i1] - table[i0]) * t).roundToInt()
    }

    private fun parseCoreCount(cores: String): Int =
        cores.trim().split(Regex("""\s+""")).count { it.toIntOrNull() != null }.coerceAtLeast(1)

    private fun shortClusterLabel(policyId: String, index: Int, total: Int): String = when {
        total == 2 && index == 0 -> "Efficiency"
        total == 2 && index == 1 -> "Prime"
        total == 3 && index == 0 -> "LITTLE"
        total == 3 && index == 1 -> "MID"
        total == 3 && index == 2 -> "BIG"
        total == 4 && index == 0 -> "LITTLE"
        total == 4 && index == 1 -> "MID 1"
        total == 4 && index == 2 -> "MID 2"
        total == 4 && index == 3 -> "BIG"
        policyId == "policy0" -> "LITTLE"
        policyId == "policy7" -> "BIG"
        else -> policyId
    }

    private fun inferFallbackMaxCap(cluster: PerfCluster, freqs: List<Long>): Int =
        when (cluster.id) {
            "policy0" -> 355
            "policy7" -> 1024
            else -> if (freqs.last() >= 2_800_000L) 1024 else 715
        }
}
