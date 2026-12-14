package com.meaq.androiddetect

import android.app.Application
import android.os.Build
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 应用入口：持有全局仓库单例 + 全局崩溃日志收集 */
class AndroidDetectApp : Application() {

    lateinit var appContainer: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        appContainer = AppContainer(this)
        installCrashLogger()
    }

    /**
     * 全局未捕获异常日志收集：
     * 崩溃堆栈完整写入 filesDir/crash_logs/，保留最近 10 个文件。
     * 写入后交还系统默认处理器（保持正常崩溃流程，不影响系统统计）。
     * 诊断方式：adb pull /data/data/com.meaq.androiddetect/files/crash_logs/
     * 或 adb shell run-as com.meaq.androiddetect ls files/crash_logs（Debug 构建）。
     */
    private fun installCrashLogger() {
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val dir = File(filesDir, "crash_logs").apply { mkdirs() }
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val content = buildString {
                    appendLine("time: ${Date()}")
                    appendLine("thread: ${thread.name}")
                    appendLine("device: ${Build.BRAND} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})")
                    appendLine()
                    appendLine(sw.toString())
                }
                File(dir, "crash_$stamp.log").writeText(content)
                // 清理超出上限的旧日志
                dir.listFiles()?.sortedByDescending { it.name }?.drop(10)?.forEach { old ->
                    runCatching { old.delete() }
                }
            }
            // 继续默认崩溃流程
            defaultHandler?.uncaughtException(thread, throwable)
        }
    }

    companion object {
        private const val TAG = "AndroidDetectApp"
    }
}