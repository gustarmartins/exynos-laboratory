package com.mekki.exynos2200.perf

import com.mekki.exynos2200.appString
import com.mekki.exynos2200.R
import com.mekki.exynos2200.root.RootCommandRunner
import com.mekki.exynos2200.root.ShellLane
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile

/** Resolves ICustomFrequencyManager$Stub.TRANSACTION_release from framework.jar; it differs per One UI build. */
object SamsungHyperBinderCodeResolver {
    private const val STUB_CLASS = "android.os.ICustomFrequencyManager\$Stub"
    private const val INTERFACE_DESCRIPTOR = "Landroid/os/ICustomFrequencyManager;"
    private const val STUB_DESCRIPTOR = "Landroid/os/ICustomFrequencyManager\$Stub;"
    private const val FIELD_NAME = "TRANSACTION_release"
    private const val METHOD_NAME = "release"
    private const val DEFAULT_FRAMEWORK_JAR = "/system/framework/framework.jar"

    private val cache = ConcurrentHashMap<String, Int>()

    data class Resolution(val transactionCode: Int, val source: String)

    fun resolve(
        cacheKey: String = "",
        frameworkJarPath: String = DEFAULT_FRAMEWORK_JAR,
        allowReflection: Boolean = true,
    ): Resolution? {
        if (cacheKey.isNotEmpty()) {
            cache[cacheKey]?.let { return Resolution(it, "cached") }
        }
        val resolved = resolveFromFrameworkJar(File(frameworkJarPath))
            ?: if (allowReflection) resolveViaReflection() else null
        if (resolved != null && cacheKey.isNotEmpty()) {
            cache[cacheKey] = resolved.transactionCode
        }
        return resolved
    }

    internal fun resolveViaReflection(): Resolution? = try {
        val stub = Class.forName(STUB_CLASS)
        val iface = Class.forName("android.os.ICustomFrequencyManager")
        val method = iface.getDeclaredMethod(METHOD_NAME, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        if (method.returnType != Void.TYPE) null
        else {
            val field = stub.getDeclaredField(FIELD_NAME)
            field.isAccessible = true
            val code = field.getInt(null)
            if (code in 1..512) Resolution(code, "reflection") else null
        }
    } catch (_: Throwable) {
        null
    }

    internal fun resolveFromFrameworkJar(jarFile: File): Resolution? {
        if (!jarFile.isFile || !jarFile.canRead()) return null
        return try {
            var hasReleaseSignature = false
            var transactionCode: Int? = null
            ZipFile(jarFile).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory || !entry.name.endsWith(".dex")) continue
                    val bytes = zip.getInputStream(entry).use { it.readBytes() }
                    val scan = scanDex(bytes)
                    if (scan.hasReleaseSignature) hasReleaseSignature = true
                    if (scan.transactionRelease != null) transactionCode = scan.transactionRelease
                    if (hasReleaseSignature && transactionCode != null) break
                }
            }
            val code = transactionCode
            if (hasReleaseSignature && code != null && code in 1..512) {
                Resolution(code, "dex:${jarFile.name}")
            } else null
        } catch (_: Throwable) {
            null
        }
    }

    internal data class DexScanResult(val hasReleaseSignature: Boolean, val transactionRelease: Int?)

    internal fun scanDex(bytes: ByteArray): DexScanResult {
        if (bytes.size < 112) return DexScanResult(false, null)
        if (bytes[0] != 'd'.code.toByte() || bytes[1] != 'e'.code.toByte() ||
            bytes[2] != 'x'.code.toByte() || bytes[3] != '\n'.code.toByte()
        ) return DexScanResult(false, null)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val stringIdsSize = buf.getInt(56)
        val stringIdsOff = buf.getInt(60)
        val typeIdsSize = buf.getInt(64)
        val typeIdsOff = buf.getInt(68)
        val protoIdsSize = buf.getInt(72)
        val protoIdsOff = buf.getInt(76)
        val fieldIdsSize = buf.getInt(80)
        val fieldIdsOff = buf.getInt(84)
        val methodIdsSize = buf.getInt(88)
        val methodIdsOff = buf.getInt(92)
        val classDefsSize = buf.getInt(96)
        val classDefsOff = buf.getInt(100)

        fun readString(stringIdx: Int): String? {
            if (stringIdx !in 0 until stringIdsSize) return null
            val dataOff = buf.getInt(stringIdsOff + stringIdx * 4)
            if (dataOff !in 0 until bytes.size) return null
            val cursor = Cursor(bytes, dataOff)
            cursor.readUleb128()
            val start = cursor.pos
            var end = start
            while (end < bytes.size && bytes[end].toInt() != 0) end++
            return String(bytes, start, end - start, Charsets.UTF_8)
        }

        fun findStringIdx(target: String): Int {
            var lo = 0
            var hi = stringIdsSize - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val s = readString(mid) ?: return -1
                val cmp = s.compareTo(target)
                when {
                    cmp == 0 -> return mid
                    cmp < 0 -> lo = mid + 1
                    else -> hi = mid - 1
                }
            }
            return -1
        }

        fun findTypeIdx(descriptor: String): Int {
            val sIdx = findStringIdx(descriptor)
            if (sIdx < 0) return -1
            var lo = 0
            var hi = typeIdsSize - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val cur = buf.getInt(typeIdsOff + mid * 4)
                when {
                    cur == sIdx -> return mid
                    cur < sIdx -> lo = mid + 1
                    else -> hi = mid - 1
                }
            }
            return -1
        }

        val ifaceTypeIdx = findTypeIdx(INTERFACE_DESCRIPTOR)
        val stubTypeIdx = findTypeIdx(STUB_DESCRIPTOR)
        if (ifaceTypeIdx < 0 && stubTypeIdx < 0) return DexScanResult(false, null)

        var hasReleaseSignature = false
        val releaseNameIdx = findStringIdx(METHOD_NAME)
        val voidTypeIdx = findTypeIdx("V")
        val intTypeIdx = findTypeIdx("I")
        if (releaseNameIdx >= 0 && voidTypeIdx >= 0 && intTypeIdx >= 0) {
            for (mIdx in 0 until methodIdsSize) {
                val off = methodIdsOff + mIdx * 8
                val classIdx = buf.getShort(off).toInt() and 0xFFFF
                if (classIdx != ifaceTypeIdx && classIdx != stubTypeIdx) continue
                if (buf.getInt(off + 4) != releaseNameIdx) continue
                val protoIdx = buf.getShort(off + 2).toInt() and 0xFFFF
                if (protoIdx !in 0 until protoIdsSize) continue
                val pOff = protoIdsOff + protoIdx * 12
                val retTypeIdx = buf.getInt(pOff + 4)
                val paramsOff = buf.getInt(pOff + 8)
                if (retTypeIdx == voidTypeIdx && paramsOff > 0 && paramsOff + 8 <= bytes.size &&
                    buf.getInt(paramsOff) == 2
                ) {
                    val p0 = buf.getShort(paramsOff + 4).toInt() and 0xFFFF
                    val p1 = buf.getShort(paramsOff + 6).toInt() and 0xFFFF
                    if (p0 == intTypeIdx && p1 == intTypeIdx) {
                        hasReleaseSignature = true
                        break
                    }
                }
            }
        }

        var transactionRelease: Int? = null
        val fieldNameIdx = findStringIdx(FIELD_NAME)
        if (stubTypeIdx >= 0 && fieldNameIdx >= 0 && intTypeIdx >= 0) {
            for (cIdx in 0 until classDefsSize) {
                val cOff = classDefsOff + cIdx * 32
                if (buf.getInt(cOff) != stubTypeIdx) continue
                val classDataOff = buf.getInt(cOff + 24)
                val staticValuesOff = buf.getInt(cOff + 28)
                if (classDataOff <= 0 || staticValuesOff <= 0 ||
                    classDataOff >= bytes.size || staticValuesOff >= bytes.size
                ) break
                val dataCursor = Cursor(bytes, classDataOff)
                val staticFieldsSize = dataCursor.readUleb128()
                dataCursor.readUleb128(); dataCursor.readUleb128(); dataCursor.readUleb128()
                var targetOrdinal = -1
                var runningFieldIdx = 0
                for (i in 0 until staticFieldsSize) {
                    runningFieldIdx += dataCursor.readUleb128()
                    dataCursor.readUleb128()
                    if (runningFieldIdx in 0 until fieldIdsSize) {
                        val fOff = fieldIdsOff + runningFieldIdx * 8
                        val fClassIdx = buf.getShort(fOff).toInt() and 0xFFFF
                        val fTypeIdx = buf.getShort(fOff + 2).toInt() and 0xFFFF
                        val fNameIdx = buf.getInt(fOff + 4)
                        if (fClassIdx == stubTypeIdx && fTypeIdx == intTypeIdx && fNameIdx == fieldNameIdx) {
                            targetOrdinal = i
                            break
                        }
                    }
                }
                if (targetOrdinal >= 0) {
                    val valCursor = Cursor(bytes, staticValuesOff)
                    val arraySize = valCursor.readUleb128()
                    if (targetOrdinal < arraySize) {
                        repeat(targetOrdinal) { valCursor.skipEncodedValue() }
                        val value = valCursor.readEncodedInt()
                        if (value != null && value in 1..512) transactionRelease = value
                    }
                }
                break
            }
        }
        return DexScanResult(hasReleaseSignature, transactionRelease)
    }

    private class Cursor(private val bytes: ByteArray, var pos: Int) {
        fun readUleb128(): Int {
            var result = 0
            var shift = 0
            while (pos < bytes.size) {
                val b = bytes[pos++].toInt() and 0xFF
                result = result or ((b and 0x7F) shl shift)
                if ((b and 0x80) == 0) break
                shift += 7
                if (shift > 28) break
            }
            return result
        }

        fun readEncodedInt(): Int? {
            if (pos >= bytes.size) return null
            val header = bytes[pos++].toInt() and 0xFF
            val type = header and 0x1F
            val size = ((header ushr 5) and 0x07) + 1
            return when (type) {
                0x00 -> if (pos >= bytes.size) null else bytes[pos++].toInt()
                0x02, 0x04 -> {
                    if (size !in 1..4 || pos + size > bytes.size) return null
                    var v = 0
                    for (i in 0 until size) v = v or ((bytes[pos++].toInt() and 0xFF) shl (i * 8))
                    val shift = (4 - size) * 8
                    (v shl shift) shr shift
                }
                else -> null
            }
        }

        fun skipEncodedValue() {
            if (pos >= bytes.size) return
            val header = bytes[pos++].toInt() and 0xFF
            val type = header and 0x1F
            val arg = (header ushr 5) and 0x07
            when (type) {
                0x00 -> pos += 1
                0x02, 0x03, 0x04, 0x06, 0x10, 0x11, 0x15, 0x16, 0x17, 0x18, 0x19, 0x1A, 0x1B -> pos += (arg + 1)
                0x1C -> repeat(readUleb128()) { skipEncodedValue() }
                0x1D -> { readUleb128(); repeat(readUleb128()) { readUleb128(); skipEncodedValue() } }
                0x1E, 0x1F -> Unit
                else -> pos = bytes.size
            }
        }
    }
}

data class HyperOrphanScanResult(
    val totalActiveLocks: Int,
    val deadOrphans: List<SamsungHyperRequest>,
    val binderCode: Int?,
    val error: String? = null,
)

object SamsungHyperOrphanCleaner {
    private val activeRow = Regex(
        "(\\d{1,2}/\\d{1,2}\\s+\\d{2}:\\d{2}:\\d{2}\\.\\d{3})\\s*\\|\\s*(\\d+)\\s*\\|\\s*(\\d+)\\s*\\|\\s*(N/A|\\d+)\\(\\d+\\)\\s*=>\\s*(.+)",
    )
    private val entryPattern = Regex("\\[([A-Za-z0-9_]+)\\*? +(-?[0-9]+)]")
    private val softHintKeys = setOf("TABoost", "EMSTUNE_REQMODE", "LPMBias")

    /** Inverse of the Cantor pairing libhyper.so uses for keys, safe for signed 32-bit values. */
    fun token(pid: Int, id: Long): Int? {
        if (pid <= 0 || id < 0 || id > Int.MAX_VALUE) return null
        var sum = kotlin.math.sqrt(2.0 * id).toLong()
        while (sum * (sum + 1) / 2 > id) sum--
        while ((sum + 1) * (sum + 2) / 2 <= id) sum++
        val token = id - sum * (sum + 1) / 2
        return token.toInt().takeIf {
            token <= Int.MAX_VALUE && sum - token == pid.toLong() && sum * (sum + 1) <= Int.MAX_VALUE
        }
    }

    internal fun captureCommand(): String = """
        raw=${'$'}(timeout 3 dumpsys vendor.samsung.hardware.hyper.ISehHyPer/default 2>/dev/null)
        [ -n "${'$'}raw" ] || raw=${'$'}(timeout 3 dumpsys CustomFrequencyManagerService 2>/dev/null)
        [ -n "${'$'}raw" ] || exit 1
        # Samsung One UI wraps ISehHyPer/default dumps in a base64 block after ****HyPerDump****.
        if printf '%s\n' "${'$'}raw" | grep -q '\*\*\*\*HyPerDump\*\*\*\*'; then
            decoded=${'$'}(printf '%s\n' "${'$'}raw" | awk '/\*\*\*\*HyPerDump\*\*\*\*/ { b=1; next } b { print }' | tr -d '\r\n ' | base64 -d 2>/dev/null)
            [ -n "${'$'}decoded" ] && raw=${'$'}decoded
        fi
        active=${'$'}(printf '%s\n' "${'$'}raw" | awk '
            /^REQ TIME/ { show=1; hdr=NR; print; next }
            show && NR > hdr + 1 && (/^${'$'}/ || /^===/) { show=0 }
            show { print }
        ')
        printf 'HYPER_ACTIVE|%s\n' "${'$'}(printf '%s\n' "${'$'}active" | base64 | tr -d '\n')"
        pids=${'$'}(printf '%s\n' "${'$'}active" | awk -F'|' 'NR>2 && NF>=4 {gsub(/ /,"",${'$'}2); if (${'$'}2 ~ /^[0-9]+${'$'}/) print ${'$'}2}' | sort -u)
        for p in ${'$'}pids; do
            if [ -r "/proc/${'$'}p/stat" ]; then
                printf 'OWNER|%s|LIVE\n' "${'$'}p"
            else
                printf 'OWNER|%s|ABSENT\n' "${'$'}p"
            fi
        done
    """.trimIndent()

    internal fun parseCapture(stdout: String, binderCode: Int?): HyperOrphanScanResult {
        val lines = stdout.lines().filter { it.isNotBlank() }
        val activeB64 = lines.firstOrNull { it.startsWith("HYPER_ACTIVE|") }?.substringAfter("HYPER_ACTIVE|")
            ?: return HyperOrphanScanResult(0, emptyList(), binderCode, appString(R.string.hyper_dump_missing))
        val decoded = runCatching {
            Base64.getDecoder().decode(activeB64).toString(Charsets.UTF_8)
        }.getOrNull() ?: return HyperOrphanScanResult(0, emptyList(), binderCode, appString(R.string.hyper_decode_failed))

        val ownersAlive = mutableMapOf<Int, Boolean>()
        lines.filter { it.startsWith("OWNER|") }.forEach { line ->
            val parts = line.split('|')
            val pid = parts.getOrNull(1)?.toIntOrNull() ?: return@forEach
            ownersAlive[pid] = parts.getOrNull(2) == "LIVE"
        }

        val activeRows = decoded.lines().filter { it.isNotBlank() && !it.startsWith("REQ TIME") && !it.all { c -> c == '=' || c == '-' } }
        var totalActive = 0
        val deadOrphans = mutableListOf<SamsungHyperRequest>()
        for (row in activeRows) {
            val m = activeRow.matchEntire(row.trim()) ?: continue
            totalActive++
            val created = m.groupValues[1]
            val pid = m.groupValues[2].toIntOrNull() ?: continue
            val reqId = m.groupValues[3].toLongOrNull() ?: continue
            val timeoutStr = m.groupValues[4]
            val body = m.groupValues[5].trim()
            val indefinite = timeoutStr == "N/A"
            if (!indefinite) continue
            if (ownersAlive[pid] != false) continue
            val tok = token(pid, reqId) ?: continue
            val entries = entryPattern.findAll(body).map { it.groupValues[1] to it.groupValues[2] }.toList()
            val resource = when {
                entries.isEmpty() -> "HYPER_LOCK"
                entries.size == 1 -> entries[0].first
                else -> "HYPER_COMPOUND"
            }
            val value = entries.firstOrNull()?.second?.toIntOrNull() ?: 0
            val isSoftHint = entries.isNotEmpty() && entries.all { it.first in softHintKeys }
            deadOrphans += SamsungHyperRequest(
                pid = pid,
                requestId = reqId,
                token = tok,
                created = created,
                resource = resource,
                value = value,
                body = body,
                indefinite = true,
                isGeneric = true,
                isSoftHint = isSoftHint,
            )
        }
        return HyperOrphanScanResult(totalActive, deadOrphans, binderCode)
    }

    suspend fun scan(runner: RootCommandRunner, bootId: String): HyperOrphanScanResult {
        val resolved = SamsungHyperBinderCodeResolver.resolve(cacheKey = bootId)
        val res = runner.run(ShellLane.BACKGROUND, captureCommand())
        if (!res.isSuccess) {
            return HyperOrphanScanResult(
                totalActiveLocks = 0,
                deadOrphans = emptyList(),
                binderCode = resolved?.transactionCode,
                error = appString(R.string.hyper_service_missing),
            )
        }
        return parseCapture(res.stdout, resolved?.transactionCode)
    }

    suspend fun releaseOrphans(
        runner: RootCommandRunner,
        orphans: List<SamsungHyperRequest>,
        bootId: String,
    ): Pair<Int, String> {
        if (orphans.isEmpty()) return 0 to appString(R.string.hyper_none_to_release)
        val resolved = SamsungHyperBinderCodeResolver.resolve(cacheKey = bootId)
            ?: return 0 to appString(R.string.hyper_binder_missing)
        val tx = resolved.transactionCode
        var released = 0
        for (req in orphans) {
            val cmd = """
                if [ -d "/proc/${req.pid}" ]; then
                    echo "SKIP_LIVE"
                    exit 0
                fi
                timeout 3 service call CustomFrequencyManagerService $tx i32 ${req.pid} i32 ${req.token}
            """.trimIndent()
            val res = runner.run(cmd)
            if (res.isSuccess && "SKIP_LIVE" !in res.stdout) {
                released++
            }
        }
        return released to appString(R.string.hyper_released, released, orphans.size, tx, resolved.source)
    }
}
