package com.meaq.androiddetect.domain.benchmark

import com.meaq.androiddetect.data.model.BenchmarkConfig
import com.meaq.androiddetect.data.model.DatasetImage
import com.meaq.androiddetect.data.model.DetectionBox
import com.meaq.androiddetect.data.model.DeviceInfo
import com.meaq.androiddetect.data.model.ModelInfo
import com.meaq.androiddetect.data.model.TimingRecord
import kotlinx.serialization.Serializable

/** 单次（图 x 模型 x 轮次）完整推理结果 */
@Serializable
data class ImageResult(
    val modelId: Long,
    val modelName: String,
    val modelSha256: String,
    val runId: Int,               // 1..R；0 = 预热
    val imageId: String,
    val imageName: String,
    val imageOrder: Int,
    val isWarmup: Boolean,
    val timing: TimingRecord,
    val detections: List<DetectionBox>,
    val success: Boolean,
    val errorMessage: String,
    val timestamp: Long,
    val thermalStatus: String,
    val imageWidth: Int = 0,
    val imageHeight: Int = 0
)

/** 错误记录（errors.csv 的一行） */
@Serializable
data class ErrorEntry(
    val stage: String,            // MODEL_LOAD / IMAGE_DECODE / LABEL_PARSE / INFERENCE / MATCH
    val modelId: Long,
    val modelName: String,
    val imageId: String,
    val message: String,
    val timestamp: Long
)

/** 一次批量实验的完整数据集 */
@Serializable
data class BenchmarkExperiment(
    val experimentId: String,
    val config: BenchmarkConfig,
    val deviceInfo: DeviceInfo,
    val modelA: ModelInfo,
    val modelB: ModelInfo?,
    val images: List<DatasetImage>,
    val startedAt: Long,
    val records: MutableList<ImageResult> = ArrayList(),
    val errors: MutableList<ErrorEntry> = ArrayList(),
    var loadTimeAMs: Double = 0.0,
    var loadTimeBMs: Double = 0.0,
    var warmupADone: Int = 0,
    var warmupBDone: Int = 0,
    var backendA: String = "",
    var backendB: String = "",
    var finishedAt: Long = 0L,
    var status: String = "RUNNING"   // RUNNING / COMPLETED / CANCELLED / FAILED
)

/** 引擎对外状态（UI 实时显示） */
data class BenchmarkProgress(
    val phase: Phase = Phase.IDLE,
    val currentModel: String = "",
    val backend: String = "",
    val currentRun: Int = 0,
    val totalRuns: Int = 0,
    val currentImage: String = "",
    val processedCount: Int = 0,
    val totalCount: Int = 0,
    val elapsedMs: Long = 0L,
    val etaMs: Long = -1L,
    val currentMeanInferenceMs: Double = 0.0,
    val currentFps: Double = 0.0,
    val failedCount: Int = 0,
    val message: String = ""
) {
    enum class Phase {
        IDLE, LOADING, WARMUP, RUNNING, EVALUATING, SAVING, FINISHED, CANCELLED, FAILED
    }
}