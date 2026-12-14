package com.meaq.androiddetect.data.model

import kotlinx.serialization.Serializable

/** 模型输出解析方式 */
enum class OutputFormat {
    /** 自动识别（存在歧义时要求用户确认） */
    AUTO,
    /** Raw YOLO 输出：[1, 4+C, N] / [1, N, 4+C]，cx,cy,w,h + 各类别score（YOLO11 导出风格，已含 sigmoid） */
    RAW_YOLO,
    /** 带 Objectness 的 YOLO 输出：[1, 5+C, N]，cx,cy,w,h,obj_conf + 各类别conf（YOLOv5 风格） */
    RAW_YOLO_WITH_OBJECTNESS,
    /** 已包含 NMS 的输出：[1, N, 6] -> x1,y1,x2,y2,score,class_id，不再执行 NMS */
    NMS_DONE,
    /** 自定义解析（用户手动指定类别数与布局） */
    CUSTOM
}

/** 模型加载状态 */
enum class ModelStatus { NOT_LOADED, LOADING, LOADED, ERROR }

/** 标签状态 */
enum class LabelStatus { MATCHED, MISSING, EMPTY, INVALID }

/** GT 匹配状态 */
enum class MatchStatus { TP, FP, UNASSESSED }

/** 批量测试运行模式 */
enum class BenchmarkMode { ACCURACY, SPEED, FULL }

/** 图片测试顺序 */
enum class ImageOrder { FILENAME_ASC, RANDOM_SEED }

/** 计时统计口径 */
enum class TimingType { MODEL_ONLY, PIPELINE, FULL }

/** 已导入的 ONNX 模型元信息（持久化于 Room） */
@Serializable
data class ModelInfo(
    val id: Long = 0L,
    val displayName: String,
    val originalFileName: String,
    val localPath: String,
    val fileSizeBytes: Long = 0L,
    val sha256: String = "",
    val inputNodeName: String = "",
    val outputNodeName: String = "",
    val inputShape: String = "",
    val outputShape: String = "",
    val inputType: String = "",
    val outputType: String = "",
    val outputFormat: OutputFormat = OutputFormat.AUTO,
    /** 自动检测结果说明（含歧义提示） */
    val outputFormatHint: String = "",
    /** 模型固定输入尺寸（0 表示动态输入） */
    val fixedInputSize: Int = 0,
    val numClassesHint: Int = 1,
    val loadTimeMs: Double = 0.0,
    val backend: String = "",
    val threads: Int = 0,
    val status: ModelStatus = ModelStatus.NOT_LOADED,
    val lastError: String = "",
    val importedAt: Long = 0L
)

/** 检测框（原始图像像素坐标） */
@Serializable
data class DetectionBox(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val classId: Int,
    val confidence: Float
) {
    val width: Float get() = x2 - x1
    val height: Float get() = y2 - y1
    fun area(): Float = (x2 - x1).coerceAtLeast(0f) * (y2 - y1).coerceAtLeast(0f)
}

/** 真实标注框（原始图像像素坐标，由 YOLO 归一化坐标换算） */
data class GtBox(
    val id: Int,
    val classId: Int,
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float
) {
    fun area(): Float = (x2 - x1).coerceAtLeast(0f) * (y2 - y1).coerceAtLeast(0f)
}

/** 带匹配结果的检测框 */
data class MatchedDetection(
    val box: DetectionBox,
    val status: MatchStatus,
    val matchedGtId: Int = -1,
    val matchedIoU: Float = 0f
)

/** 单图评估统计 */
data class ImageEvalStats(
    val gtCount: Int,
    val detCount: Int,
    val tp: Int,
    val fp: Int,
    val fn: Int,
    val precision: Double?,   // 分母为 0 时为 null（显示 N/A）
    val recall: Double?,
    val f1: Double?,
    val meanMatchedIoU: Double?
)

/** 分段计时记录（毫秒，保留未舍入原始值） */
@Serializable
data class TimingRecord(
    val decodeMs: Double = 0.0,
    val preprocessMs: Double = 0.0,
    val inferenceMs: Double = 0.0,
    val postprocessMs: Double = 0.0,
    /** 预处理开始 -> 检测框生成完成（不含解码） */
    val pipelineMs: Double = 0.0,
    /** 解码 -> 检测框生成完成（完整单图处理） */
    val totalMs: Double = 0.0
)

/** 单次推理完整原始记录（latency_raw.csv 的一行） */
data class InferenceRecord(
    val experimentId: String,
    val modelId: Long,
    val modelName: String,
    val modelSha256: String,
    val runId: Int,            // 1..R；0 = 预热
    val imageId: String,
    val imageName: String,
    val imageOrder: Int,
    val isWarmup: Boolean,
    val timing: TimingRecord,
    val detectionCount: Int,
    val success: Boolean,
    val errorMessage: String = "",
    val timestamp: Long,
    val thermalStatus: String = ""
)

/** 数据集单张图片条目 */
@Serializable
data class DatasetImage(
    /** 唯一 ID：相对路径（保证不同子目录同名文件不冲突） */
    val imageId: String,
    val relativePath: String,
    val displayName: String,
    val imageUri: String,
    val labelUri: String?,
    val labelStatus: LabelStatus,
    // 扫描时保存标签快照，历史报告不再依赖可能已被移动或修改的标签。
    val labelText: String? = null,
    val gtCount: Int? = null
)

/** 数据集质量检查结果 */
data class DatasetCheckResult(
    val imageCount: Int,
    val labelFileCount: Int,
    val matchedCount: Int,
    val missingLabelCount: Int,
    val emptyLabelCount: Int,
    val invalidLabelCount: Int,
    val totalGtBoxes: Int,
    val decodeFailedCount: Int,
    val duplicateConflictCount: Int,
    val unsupportedFileCount: Int,
    val images: List<DatasetImage> = emptyList()
) {
    val hasIssues: Boolean
        get() = decodeFailedCount > 0 || invalidLabelCount > 0 || duplicateConflictCount > 0
}

/** 单图检测结果（含匹配与计时） */
data class SingleDetectResult(
    val modelName: String,
    val modelId: Long,
    val detections: List<DetectionBox>,
    val matched: List<MatchedDetection>,
    val unmatchedGtIds: List<Int>,
    val timing: TimingRecord,
    val eval: ImageEvalStats?,
    val imageWidth: Int,
    val imageHeight: Int,
    val gtBoxes: List<GtBox> = emptyList(),
    val hasGroundTruth: Boolean = false,
    val errorMessage: String = ""
)

/** 实验配置（experiment_config.json / 全局默认） */
@Serializable
data class BenchmarkConfig(
    val inputSize: Int = 640,
    val threads: Int = 4,
    val confThreshold: Double = 0.25,
    val nmsIouThreshold: Double = 0.45,
    val gtMatchIouThreshold: Double = 0.50,
    val maxDetections: Int = 300,
    val warmupIterations: Int = 20,
    val repeatRuns: Int = 3,
    val batchSize: Int = 1,
    val mode: BenchmarkMode = BenchmarkMode.FULL,
    val imageOrder: ImageOrder = ImageOrder.FILENAME_ASC,
    val randomSeed: Long = 42L,
    /** 轮次间交替模型测试顺序（A->B, B->A, ...） */
    val alternateModelOrder: Boolean = true,
    /** 模型测试间等待时间（毫秒），用于降温/公平性 */
    val interModelDelayMs: Long = 0L,
    /** 缺失标签图片是否经用户确认视为背景图（默认 false，仅速度测试不参与精度） */
    val missingLabelAsBackground: Boolean = false,
    val saveVisualizations: Boolean = false,
    val saveRawPredictions: Boolean = true,
    val recordThermalStatus: Boolean = true,
    val enableGtMatching: Boolean = true
)

/** 延迟统计摘要 */
data class LatencySummary(
    val modelName: String,
    val runId: Int?,             // null = 全部轮次汇总
    val timingType: TimingType,
    val validCount: Int,
    val meanMs: Double,
    val stdMs: Double,           // 样本标准差 n-1
    val medianMs: Double,
    val p90Ms: Double,
    val p95Ms: Double,
    val p99Ms: Double,
    val minMs: Double,
    val maxMs: Double,
    val fps: Double              // 1000 / mean
)

/** 逐图像配对记录 */
data class PairedImageRecord(
    val imageId: String,
    val imageName: String,
    val modelARunMs: List<Double>,
    val modelBRunMs: List<Double>,
    val meanAMs: Double,
    val meanBMs: Double,
    val deltaMs: Double,          // Mean_A - Mean_B；>0 表示 B 更快
    val relativeReductionPercent: Double,
    val fasterModel: Int          // 0=A快, 1=B快, 2=相同
)

/** 配对分析汇总 */
data class PairedSummary(
    val pairedImageCount: Int,
    val excludedImageCount: Int,
    val meanDeltaMs: Double,
    val stdDeltaMs: Double,
    val medianDeltaMs: Double,
    val ci95LowMs: Double,
    val ci95HighMs: Double,
    val modelAFasterCount: Int,
    val modelBFasterCount: Int,
    val equalCount: Int,
    val modelBFasterProportion: Double,
    val latencyReductionPercent: Double,     // (Mean_A - Mean_B)/Mean_A
    val throughputImprovementPercent: Double // (FPS_B - FPS_A)/FPS_A
)

/** 精度统计（累计全部图片 TP/FP/FN） */
data class AccuracyStats(
    val modelName: String,
    val gtCount: Int,
    val detCount: Int,
    val tp: Int,
    val fp: Int,
    val fn: Int,
    val precision: Double?,
    val recall: Double?,
    val f1: Double?,
    val meanMatchedIoU: Double?,
    val evaluatedImageCount: Int
)

/** 设备信息 */
@Serializable
data class DeviceInfo(
    val brand: String,
    val model: String,
    val soc: String,           // 无法可靠识别时为 "未知"
    val androidVersion: String,
    val apiLevel: Int,
    val cpuCores: Int,
    val totalRamBytes: Long,
    val availableRamBytes: Long,
    val ortVersion: String,
    val appVersion: String
)