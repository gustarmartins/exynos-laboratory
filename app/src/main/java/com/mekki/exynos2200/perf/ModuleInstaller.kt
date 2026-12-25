package com.mekki.exynos2200.perf

import com.mekki.exynos2200.appString
import com.mekki.exynos2200.R
import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.core.content.FileProvider
import com.mekki.exynos2200.root.RootCommandRunner
import com.mekki.exynos2200.root.shellQuote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

object ModuleInstaller {
    private const val ASSET_ZIP = "tweak-exynos2200-module.zip"
    private const val ASSET_SHA = "tweak-exynos2200-module.zip.sha256"
    private const val EXPORT_FILENAME = "tweak-exynos2200-module.zip"

    data class ExportResult(val ok: Boolean, val path: String?, val sha256: String?, val message: String)

    suspend fun exportToDownloads(context: Context, runner: RootCommandRunner): ExportResult = withContext(Dispatchers.IO) {
        try {
            val expectedSha = context.assets.open(ASSET_SHA).bufferedReader().use { it.readText().trim() }
            val bytes = context.assets.open(ASSET_ZIP).use { it.readBytes() }
            val actualSha = sha256Hex(bytes)
            if (expectedSha.length == 64 && !expectedSha.equals(actualSha, ignoreCase = true)) {
                return@withContext ExportResult(false, null, actualSha, appString(R.string.module_bad_digest))
            }

            val staged = File(context.cacheDir, EXPORT_FILENAME)
            staged.writeBytes(bytes)

            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val target = File(downloadsDir, EXPORT_FILENAME)
            val directOk = runCatching {
                downloadsDir.mkdirs()
                target.writeBytes(bytes)
                target.isFile && target.length() == bytes.size.toLong()
            }.getOrDefault(false)

            if (directOk) {
                return@withContext ExportResult(
                    ok = true,
                    path = target.absolutePath,
                    sha256 = actualSha,
                    message = appString(R.string.module_export_path, target.absolutePath),
                )
            }

            val dst = "/sdcard/Download/$EXPORT_FILENAME"
            val copy = runner.run("cp -f ${shellQuote(staged.absolutePath)} ${shellQuote(dst)} && chmod 644 ${shellQuote(dst)}")
            if (copy.isSuccess) {
                ExportResult(
                    ok = true,
                    path = dst,
                    sha256 = actualSha,
                    message = appString(R.string.module_export_path, dst),
                )
            } else {
                ExportResult(
                    ok = true,
                    path = staged.absolutePath,
                    sha256 = actualSha,
                    message = appString(R.string.module_export_cache, staged.absolutePath, copy.stderr.ifBlank { appString(R.string.value_permission_denied) }),
                )
            }
        } catch (t: Throwable) {
            ExportResult(false, null, null, appString(R.string.module_export_failed, t.message ?: appString(R.string.value_unknown_error)))
        }
    }

    fun prepareShareUri(context: Context): Result<Uri> = runCatching {
        val dir = File(context.cacheDir, "shared").apply { mkdirs() }
        val file = File(dir, EXPORT_FILENAME)
        context.assets.open(ASSET_ZIP).use { input ->
            file.outputStream().use { output -> input.copyTo(output) }
        }
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }

    suspend fun installWithRootManager(context: Context, runner: RootCommandRunner): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val staged = File(context.cacheDir, EXPORT_FILENAME)
        try {
            val bytes = context.assets.open(ASSET_ZIP).use { it.readBytes() }
            staged.writeBytes(bytes)
        } catch (t: Throwable) {
            return@withContext false to appString(R.string.module_unpack_failed, t.message)
        }
        val quoted = shellQuote(staged.absolutePath)
        val cmd = """
            if command -v ksud >/dev/null 2>&1; then
                ksud module install $quoted
            elif [ -x /data/adb/ksud ]; then
                /data/adb/ksud module install $quoted
            elif command -v apd >/dev/null 2>&1; then
                apd module install $quoted
            elif command -v magisk >/dev/null 2>&1; then
                magisk --install-module $quoted
            else
                echo "NO_ROOT_MANAGER_CLI" >&2
                exit 127
            fi
        """.trimIndent()
        val res = runner.run(cmd)
        if (res.isSuccess) {
            true to appString(R.string.module_ready_to_activate)
        } else if ("NO_ROOT_MANAGER_CLI" in res.stderr) {
            false to appString(R.string.module_cli_missing)
        } else {
            val detail = (res.stderr.ifBlank { res.stdout }).lines().lastOrNull { it.isNotBlank() } ?: appString(R.string.command_exit, res.exitCode)
            false to appString(R.string.module_install_failed, detail)
        }
    }

    internal suspend fun activate(context: Context, runner: RootCommandRunner, backend: PerfBackend): ActionResult =
        withContext(Dispatchers.IO) {
            val digest = context.assets.open(ASSET_SHA).bufferedReader().use { it.readText().trim() }
            require(digest.matches(Regex("[a-f0-9]{64}")))
            val script = context.assets.open("activate-module.sh").bufferedReader().use { it.readText() }
            val command = "sh -c ${shellQuote(script)} activate ${shellQuote(context.applicationInfo.sourceDir)} " +
                "$digest ${shellQuote(context.packageName)}"
            val result = runner.run(command)
            if (!result.isSuccess) {
                val detail = result.stderr.lines().lastOrNull { it.isNotBlank() }?.let(::controllerMessage)
                return@withContext ActionResult.error(detail ?: appString(R.string.module_activation_failed))
            }
            val reply = result.stdout.trim().lines().last()
            if (reply.startsWith("RECOVERY=")) {
                val handoff = backend.awaitRecoveryReceipt(PerfBackend.MODULE_CTL, reply.substringAfter('='))
                if (!handoff.ok) return@withContext handoff
            } else if (reply != "LIVE") {
                return@withContext ActionResult.error(appString(R.string.module_activation_unknown))
            }
            val module = backend.readModuleStatusOrNull()
            if (module?.active != true || module.pendingReboot)
                return@withContext ActionResult.error(appString(R.string.module_activation_recheck))
            ActionResult.success(appString(R.string.module_active_now))
        }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
