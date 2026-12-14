package com.meaq.androiddetect.benchmark

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.meaq.androiddetect.AndroidDetectApp
import com.meaq.androiddetect.R
import com.meaq.androiddetect.domain.benchmark.BenchmarkProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 批量测试前台服务：
 * - 持有 PARTIAL_WAKE_LOCK，避免长时间实验期间设备休眠；
 * - 前台通知实时显示测试进度（当前模型 / 轮次 / 进度 / 速度）；
 * - 实验结束（FINISHED / CANCELLED / FAILED）自动停止。
 */
class BenchmarkService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var wakeLock: PowerManager.WakeLock? = null
    private var collectJob: kotlinx.coroutines.Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            startForegroundCompat()
            acquireWakeLock()
        } catch (e: RuntimeException) {
            android.util.Log.w("BenchmarkService", "无法启用后台保护", e)
            stopSelf()
            return START_NOT_STICKY
        }
        // 防重复订阅：服务已运行时多次 start 只保留一个进度监听
        if (collectJob?.isActive == true) return START_NOT_STICKY
        val app = application as? AndroidDetectApp
        val engine = app?.appContainer?.benchmarkEngine
        if (engine == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        collectJob = scope.launch {
            var lastUpdate = 0L
            engine.state.collect { progress ->
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastUpdate >= 500) {
                    runCatching { updateNotification(progress) }
                    lastUpdate = now
                }
                when (progress.phase) {
                    BenchmarkProgress.Phase.FINISHED,
                    BenchmarkProgress.Phase.CANCELLED,
                    BenchmarkProgress.Phase.FAILED -> {
                        releaseWakeLock()
                        stopSelf()
                    }
                    else -> Unit
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        releaseWakeLock()
        super.onDestroy()
    }

    private fun startForegroundCompat() {
        val notification = buildNotification("准备批量测试...")
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(progress: BenchmarkProgress) {
        val text = buildString {
            append("${phaseText(progress.phase)}")
            if (progress.currentModel.isNotBlank()) append(" · ${progress.currentModel}")
            if (progress.totalCount > 0) {
                append(" · ${progress.processedCount}/${progress.totalCount}")
            }
            if (progress.currentMeanInferenceMs > 0) {
                append(" · %.1f ms".format(progress.currentMeanInferenceMs))
            }
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager?.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            NotificationCompat.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            NotificationCompat.Builder(this)
        }
        return builder
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("苹果检测 · 批量测试进行中")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                CHANNEL_ID, "批量测试", NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "显示批量测试进度"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)
                ?.createNotificationChannel(channel)
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AndroidDetect:benchmark").apply {
            setReferenceCounted(false)
            acquire(WAKELOCK_TIMEOUT_MS)
        }
    }

    private fun releaseWakeLock() {
        runCatching { wakeLock?.release() }
        wakeLock = null
    }

    private fun phaseText(phase: BenchmarkProgress.Phase): String = when (phase) {
        BenchmarkProgress.Phase.LOADING -> "加载模型"
        BenchmarkProgress.Phase.WARMUP -> "预热推理"
        BenchmarkProgress.Phase.RUNNING -> "正式推理"
        BenchmarkProgress.Phase.EVALUATING -> "精度评估"
        BenchmarkProgress.Phase.SAVING -> "保存数据"
        BenchmarkProgress.Phase.FINISHED -> "已完成"
        BenchmarkProgress.Phase.CANCELLED -> "已取消"
        BenchmarkProgress.Phase.FAILED -> "失败"
        BenchmarkProgress.Phase.IDLE -> "空闲"
    }

    companion object {
        private const val CHANNEL_ID = "benchmark_channel"
        private const val NOTIFICATION_ID = 1001
        private const val WAKELOCK_TIMEOUT_MS = 10 * 60 * 60 * 1000L  // 10 小时上限

        fun start(context: Context) {
            val intent = Intent(context, BenchmarkService::class.java)
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, BenchmarkService::class.java))
        }
    }
}