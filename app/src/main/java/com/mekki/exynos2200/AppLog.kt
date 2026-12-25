package com.mekki.exynos2200

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.temporal.ChronoUnit

/** Events only. Both files together hold about 64 KiB. */
internal object AppLog {
    private val disk = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + disk)
    private val whitespace = Regex("\\s+")

    fun write(context: Context, message: String): Job {
        val app = context.applicationContext
        val time = Instant.now().truncatedTo(ChronoUnit.SECONDS)
        val line = "$time  ${message.take(512).trim().replace(whitespace, " ").take(100)}\n"
        return scope.launch {
            try {
                val file = File(app.filesDir, "events.log")
                if (file.length() >= 32 * 1024 && !file.renameTo(File(app.filesDir, "events.previous.log"))) {
                    throw IOException("Log rotation failed")
                }
                file.appendText(line)
            } catch (e: IOException) {
                Log.w("ExynosLog", "Could not save an event.", e)
            }
        }
    }

    suspend fun read(context: Context): String = withContext(disk) {
        try {
            listOf("events.previous.log", "events.log").map { File(context.filesDir, it) }
                .filter { it.isFile }.joinToString("") { it.readText() }.trimEnd()
        } catch (e: IOException) {
            Log.w("ExynosLog", "Could not read the log.", e)
            ""
        }
    }
}
