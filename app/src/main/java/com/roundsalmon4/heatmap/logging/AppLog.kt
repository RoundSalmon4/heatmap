package com.roundsalmon4.heatmap.logging

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.FileProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object AppLog {
    private const val MAX_MEMORY_LINES = 500
    private const val MAX_FILE_BYTES = 1_000_000L

    private val lock = Any()
    private val recent = ArrayDeque<String>()
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    @Volatile
    private var logDir: File? = null

    @Volatile
    private var initialized = false

    fun initialize(context: Context) {
        if (initialized) return
        val appContext = context.applicationContext
        val dir = File(appContext.filesDir, "logs")
        if (!dir.exists()) dir.mkdirs()
        logDir = dir
        val file = File(dir, "heatmap-debug.log")
        synchronized(lock) {
            try {
                if (file.isFile) {
                    val existing = file.readLines().takeLast(MAX_MEMORY_LINES)
                    recent.clear()
                    recent.addAll(existing)
                    _lines.value = recent.toList()
                    if (file.length() > MAX_FILE_BYTES) {
                        file.writeText(existing.joinToString("\n") + "\n")
                    }
                }
            } catch (t: Throwable) {
                Log.println(Log.ERROR, "AppLog", "Could not load previous log: ${t.message}")
            }
        }
        initialized = true
        i("AppLog", "Logger initialized in ${dir.absolutePath}")
    }

    fun logFile(context: Context): File {
        val dir = logDir ?: File(context.applicationContext.filesDir, "logs").also {
            if (!it.exists()) it.mkdirs()
            logDir = it
        }
        return File(dir, "heatmap-debug.log")
    }

    fun i(tag: String, message: String) = write("I", tag, message, null)

    fun w(tag: String, message: String, throwable: Throwable? = null) =
        write("W", tag, message, throwable)

    fun e(tag: String, message: String, throwable: Throwable? = null) =
        write("E", tag, message, throwable)

    private fun write(level: String, tag: String, message: String, throwable: Throwable?) {
        val priority = when (level) {
            "E" -> Log.ERROR
            "W" -> Log.WARN
            else -> Log.INFO
        }
        Log.println(priority, tag, message)
        if (throwable != null) {
            Log.println(Log.ERROR, tag, Log.getStackTraceString(throwable))
        }

        synchronized(lock) {
            val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
            val base = "$timestamp $level/[${Thread.currentThread().name}] $tag: $message"
            val entry = if (throwable != null) {
                base + "\n" + throwable.stackTraceToString().trimEnd()
            } else {
                base
            }
            recent.addLast(entry)
            while (recent.size > MAX_MEMORY_LINES) recent.removeFirst()
            _lines.value = recent.toList()

            val dir = logDir
            if (dir != null) {
                try {
                    if (!dir.exists()) dir.mkdirs()
                    File(dir, "heatmap-debug.log").appendText(entry + "\n")
                } catch (t: Throwable) {
                    Log.println(Log.ERROR, "AppLog", "Could not append log file: ${t.message}")
                }
            }
        }
    }

    fun shareLog(context: Context) {
        val appContext = context.applicationContext
        val file = logFile(appContext)
        i("AppLog", "Sharing debug log, bytes=${file.length()}")
        try {
            if (!file.exists()) {
                file.parentFile?.mkdirs()
                file.createNewFile()
            }
            val uri = FileProvider.getUriForFile(
                appContext,
                "${appContext.packageName}.fileprovider",
                file
            )
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "Wi-Fi Heatmap debug log")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(send, "Share Wi-Fi Heatmap debug log").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            appContext.startActivity(chooser)
        } catch (t: Throwable) {
            e("AppLog", "Could not share debug log", t)
        }
    }

    fun clearLog(context: Context) {
        val appContext = context.applicationContext
        val file = logFile(appContext)
        synchronized(lock) {
            try {
                file.writeText("")
            } catch (t: Throwable) {
                Log.println(Log.ERROR, "AppLog", "Could not clear log file: ${t.message}")
            }
            recent.clear()
            _lines.value = emptyList()
        }
        i("AppLog", "Debug log cleared")
    }
}
