package com.meaq.androiddetect.domain.export

import com.meaq.androiddetect.data.model.BenchmarkConfig
import com.meaq.androiddetect.data.model.BenchmarkMode
import com.meaq.androiddetect.data.model.DeviceInfo
import com.meaq.androiddetect.data.model.GtBox
import com.meaq.androiddetect.data.model.LabelStatus
import com.meaq.androiddetect.data.model.PairedSummary
import com.meaq.androiddetect.data.model.TimingType
import com.meaq.androiddetect.domain.benchmark.BenchmarkExperiment
import com.meaq.androiddetect.domain.benchmark.ImageResult
import com.meaq.androiddetect.domain.dataset.YoloLabelParser
import com.meaq.androiddetect.data.model.MatchedDetection
import com.meaq.androiddetect.data.model.MatchStatus
import com.meaq.androiddetect.domain.eval.GtMatcher
import com.meaq.androiddetect.domain.eval.LatencyStats
import com.meaq.androiddetect.domain.eval.PairedAnalysis
import kotlinx.serialization.Serializable

/**
 * 实验报告构建器：
 * - 延迟统计：每模型 x 计时口径（Model-only / Pipeline / Full），总体 + 每轮；
 * - 精度统计：以第一轮（run_id=1）有效结果为主统计（避免重复计数 GT），
 *   累计全部图片 TP/FP/FN 后计算 Precision / Recall / F1（固定置信度阈值下的检测指标，
 *   非 Ultralytics PR 曲线 mAP）；
 * - 配对分析：逐图像（以 imageId 匹配），Bootstrap 95% CI（10000 次、种子 42）；
 * - 缺失标签图片仅参与速度统计，不参与精度评估（除非用户确认按背景图处理）。
 */
object ReportBuilder {

    @Serializable
    data class ReportData(
        val experimentId: String,
        val status: String,
        val startedAt: Long,
        val finishedAt: Long,
        val device: DeviceDto,
        val config: BenchmarkConfig,
        val modelA: ModelDto?,
        val modelB: ModelDto?,
        val datasetInfo: DatasetDto,
        val latencySummaries: List<LatencySummaryDto>,
        val perRunMeanLatency: List<PerRunLatencyDto>,
        val accuracyStats: List<AccuracyStatsDto>,
        val pairedSummary: PairedSummaryDto?,
        val overallComparison: OverallComparisonDto?,
        val errorCount: Int,
        val failedImageCount: Int,
        val notes: List<String>
    )

    @Serializable
    data class DeviceDto(
        val brand: String, val model: String, val soc: String,
        val androidVersion: String, val ortVersion: String, val appVersion: String
    )

    @Serializable
    data class ModelDto(
        val id: Long, val name: String, val sha256: String, val fileSizeBytes: Long,
        val backend: String, val loadTimeMs: Double, val warmupDone: Int,
        val inputShape: String, val outputShape: String, val outputFormat: String
    )

    @Serializable
    data class DatasetDto(
        val imageCount: Int, val matchedLabelCount: Int, val missingLabelCount: Int,
        val emptyLabelCount: Int, val totalGtBoxes: Int
    )

    @Serializable
    data class LatencySummaryDto(
        val modelName: String, val runId: Int?, val timingType: String,
        val validCount: Int, val meanMs: Double, val stdMs: Double,
        val medianMs: Double, val p90Ms: Double, val p95Ms: Double, val p99Ms: Double,
        val minMs: Double, val maxMs: Double, val fps: Double
    )

    @Serializable
    data class PerRunLatencyDto(
        val modelName: String, val runId: Int, val validCount: Int,
        val meanInferenceMs: Double, val fps: Double
    )

    @Serializable
    data class AccuracyStatsDto(
        val modelName: String, val runId: Int, val evaluatedImages: Int,
        val gt: Int, val detections: Int, val tp: Int, val fp: Int, val fn: Int,
        val precision: Double?, val recall: Double?, val f1: Double?,
        val meanMatchedIoU: Double?
    )

    @Serializable
    data class PairedSummaryDto(
        val pairedImageCount: Int, val excludedImageCount: Int,
        val meanDeltaMs: Double, val stdDeltaMs: Double, val medianDeltaMs: Double,
        val ci95LowMs: Double, val ci95HighMs: Double,
        val modelAFasterCount: Int, val modelBFasterCount: Int, val equalCount: Int,
        val modelBFasterProportion: Double,
        val latencyReductionPercent: Double, val throughputImprovementPercent: Double
    )

    @Serializable
    data class OverallComparisonDto(
        val meanAMs: Double, val meanBMs: Double, val fpsA: Double, val fpsB: Double,
        val latencyReductionPercent: Double, val throughputImprovementPercent: Double
    )

    /** 每图精度评估明细（detection_results.csv 与 predictions.csv 数据源） */
    data class PerImageEval(
        val modelId: Long,
        val modelName: String,
        val runId: Int,
        val imageId: String,
        val imageName: String,
        val labelStatus: LabelStatus,
        val gtBoxes: List<GtBox>,
        val result: ImageResult,
        val matched: List<com.meaq.androiddetect.data.model.MatchedDetection>,
        val unmatchedGtIds: List<Int>,
        val stats: com.meaq.androiddetect.data.model.ImageEvalStats?
    )

    fun build(experiment: BenchmarkExperiment): ReportData {
        val config = experiment.config
        val formal = experiment.records.filter { !it.isWarmup }

        // ---------- 延迟统计 ----------
        val latencySummaries = ArrayList<LatencySummaryDto>()
        val modelNames = formal.map { it.modelName }.distinct()
        for (modelName in modelNames) {
            val modelRecords = formal.filter { it.modelName == modelName && it.success }
            val runs = modelRecords.map { it.runId }.distinct().sorted()
            for (type in TimingType.entries) {
                // 总体（全部轮次汇总）
                summarizeLatency(modelName, null, type, modelRecords)?.let {
                    latencySummaries.add(it)
                }
                // 每轮
                for (run in runs) {
                    summarizeLatency(modelName, run, type, modelRecords.filter { it.runId == run })
                        ?.let { latencySummaries.add(it) }
                }
            }
        }
        val perRun = ArrayList<PerRunLatencyDto>()
        for (modelName in modelNames) {
            formal.filter { it.modelName == modelName && it.success }
                .groupBy { it.runId }
                .forEach { (run, list) ->
                    val mean = list.map { it.timing.inferenceMs }.average()
                    perRun.add(PerRunLatencyDto(modelName, run, list.size, mean, LatencyStats.fps(mean)))
                }
        }

        // ---------- 精度评估（run1 主统计；纯性能模式跳过） ----------
        val accuracyStats = ArrayList<AccuracyStatsDto>()
        var pairedBuild: PairedAnalysis.BuildResult? = null
        var pairedSummaryData: PairedSummaryDto? = null
        var overall: OverallComparisonDto? = null

        val doAccuracy = config.enableGtMatching && config.mode != BenchmarkMode.SPEED
        if (doAccuracy) {
            for (model in listOfNotNull(experiment.modelA, experiment.modelB)) {
                accuracyStats.addAll(evalsToDto(evaluateRunOne(experiment, model.id)))
            }
        }

        // 配对不依赖标签。取消、全失败或轮次不完整时不生成虚假的对比值。
        if (experiment.modelB != null) {
            val recA = formal.filter { it.modelId == experiment.modelA.id }
            val recB = formal.filter { it.modelId == experiment.modelB.id }
            val meanA = recA.filter { it.success }.map { it.timing.inferenceMs }.average()
            val meanB = recB.filter { it.success }.map { it.timing.inferenceMs }.average()
            if (meanA > 0 && meanB > 0 && meanA.isFinite() && meanB.isFinite()) {
                val pairs = PairedAnalysis.buildPaired(recA, recB, config.repeatRuns)
                if (pairs.paired.isNotEmpty()) {
                    pairedBuild = pairs
                    pairedSummaryData = PairedAnalysis.summarize(pairs, meanA, meanB).toDto()
                }
                overall = OverallComparisonDto(
                    meanA, meanB, LatencyStats.fps(meanA), LatencyStats.fps(meanB),
                    (meanA - meanB) / meanA * 100.0, (meanA / meanB - 1) * 100.0
                )
            }
        }

        // ---------- 数据集信息 ----------
        val images = experiment.images
        val datasetInfo = DatasetDto(
            imageCount = images.size,
            matchedLabelCount = images.count {
                it.labelStatus == LabelStatus.MATCHED
            },
            missingLabelCount = images.count { it.labelStatus == LabelStatus.MISSING },
            emptyLabelCount = images.count { it.labelStatus == LabelStatus.EMPTY },
            totalGtBoxes = images.sumOf { it.gtCount ?: 0 }
        )

        val device = experiment.deviceInfo
        val notes = buildList {
            add("计时口径 Model-only inference：ONNX Runtime session.run 纯前向耗时（不含张量构建/输出复制）")
            add("计时口径 Pipeline：预处理开始 -> 检测框生成完成（Letterbox+归一化+推理+解析+NMS+坐标还原，不含图片解码）")
            add("计时口径 Full：图片解码开始 -> 检测框生成完成")
            add("FPS = 1000 / Mean latency(ms)，非摄像头实时处理帧率")
            add("预热不计入正式延迟统计，实际次数见各模型 warmupDone")
            if (!doAccuracy) add("未启用精度评估，预测框未进行 GT 匹配。")
            else if (accuracyStats.isEmpty()) add("没有可评估的标签与成功推理记录，请检查标签目录和错误记录。")
            else add("精度指标为固定置信度阈值 ${config.confThreshold} 下的检测统计，非 PR 曲线积分 mAP")
            add("样本标准差分母为 n-1；百分位数采用 NumPy linear 插值")
            if (pairedBuild != null) {
                add("配对 Bootstrap 95% CI：10000 次重采样，随机种子 42，以独立图片为重采样单位")
            }
        }

        return ReportData(
            experimentId = experiment.experimentId,
            status = experiment.status,
            startedAt = experiment.startedAt,
            finishedAt = experiment.finishedAt,
            device = DeviceDto(
                brand = device.brand, model = device.model, soc = device.soc,
                androidVersion = device.androidVersion,
                ortVersion = device.ortVersion, appVersion = device.appVersion
            ),
            config = config,
            modelA = experiment.modelA.toDto(experiment, isA = true),
            modelB = experiment.modelB?.toDto(experiment, isA = false),
            datasetInfo = datasetInfo,
            latencySummaries = latencySummaries,
            perRunMeanLatency = perRun,
            accuracyStats = accuracyStats,
            pairedSummary = pairedSummaryData,
            overallComparison = overall,
            errorCount = experiment.errors.size,
            failedImageCount = formal.count { !it.success },
            notes = notes
        )
    }

    /** 供导出用的逐图精度评估明细 */
    fun evaluateRunOne(
        experiment: BenchmarkExperiment,
        modelId: Long
    ): List<PerImageEval> {
        val config = experiment.config
        val formalRun1 = experiment.records.filter {
            it.modelId == modelId && it.runId == 1 && !it.isWarmup
        }
        val imageMap = experiment.images.associateBy { it.imageId }
        val out = ArrayList<PerImageEval>(formalRun1.size)
        for (record in formalRun1.sortedBy { it.imageId }) {
            val image = imageMap[record.imageId]
            var gtBoxes: List<GtBox> = emptyList()
            var matched = emptyList<com.meaq.androiddetect.data.model.MatchedDetection>()
            var unmatchedGt = emptyList<Int>()
            var stats: com.meaq.androiddetect.data.model.ImageEvalStats? = null
            val labelStatus = image?.labelStatus ?: LabelStatus.MISSING
            val evaluable = when (labelStatus) {
                LabelStatus.MATCHED -> true
                LabelStatus.EMPTY -> true               // 空标签 = 背景图，参与评估（GT=0）
                LabelStatus.INVALID -> false             // 非法标签不参与精度统计
                LabelStatus.MISSING -> config.missingLabelAsBackground
            }
            if (record.success && config.enableGtMatching && config.mode != BenchmarkMode.SPEED &&
                evaluable && record.imageWidth > 0 && record.imageHeight > 0 &&
                (labelStatus != LabelStatus.MATCHED || image?.labelText != null)
            ) {
                gtBoxes = YoloLabelParser.parse(
                    image?.labelText.orEmpty(), record.imageWidth, record.imageHeight
                ).boxes
                val matchResult = GtMatcher.match(
                    record.detections, gtBoxes,
                    config.gtMatchIouThreshold.toFloat()
                )
                matched = matchResult.matched
                unmatchedGt = matchResult.unmatchedGtIds
                stats = matchResult.stats
            } else if (record.success) {
                matched = record.detections.map { MatchedDetection(it, MatchStatus.UNASSESSED) }
            }
            out.add(
                PerImageEval(
                    modelId = modelId,
                    modelName = record.modelName,
                    runId = record.runId,
                    imageId = record.imageId,
                    imageName = record.imageName,
                    labelStatus = labelStatus,
                    gtBoxes = gtBoxes,
                    result = record,
                    matched = matched,
                    unmatchedGtIds = unmatchedGt,
                    stats = stats
                )
            )
        }
        return out
    }

    private fun evalsToDto(evals: List<PerImageEval>): List<AccuracyStatsDto> {
        val valid = evals.filter { it.stats != null }
        if (valid.isEmpty()) return emptyList()
        val gt = valid.sumOf { it.stats!!.gtCount }
        val det = valid.sumOf { it.stats!!.detCount }
        val tp = valid.sumOf { it.stats!!.tp }
        val fp = valid.sumOf { it.stats!!.fp }
        val fn = valid.sumOf { it.stats!!.fn }
        val iouSum = valid.mapNotNull { e ->
            e.stats!!.meanMatchedIoU?.let { it * e.stats!!.tp }
        }.sum()
        return listOf(
            AccuracyStatsDto(
                modelName = valid.first().modelName,
                runId = 1,
                evaluatedImages = valid.size,
                gt = gt, detections = det, tp = tp, fp = fp, fn = fn,
                precision = GtMatcher.safeDiv(tp.toDouble(), (tp + fp).toDouble()),
                recall = GtMatcher.safeDiv(tp.toDouble(), (tp + fn).toDouble()),
                f1 = GtMatcher.safeDiv(2.0 * tp, (2.0 * tp + fp + fn)),
                meanMatchedIoU = if (tp > 0) iouSum / tp else null
            )
        )
    }

    private fun summarizeLatency(
        modelName: String,
        runId: Int?,
        type: TimingType,
        records: List<ImageResult>
    ): LatencySummaryDto? {
        if (records.isEmpty()) return null
        val values = records.map {
            when (type) {
                TimingType.MODEL_ONLY -> it.timing.inferenceMs
                TimingType.PIPELINE -> it.timing.pipelineMs
                TimingType.FULL -> it.timing.totalMs
            }
        }
        val stats = LatencyStats.summarize(values) ?: return null
        return LatencySummaryDto(
            modelName = modelName,
            runId = runId,
            timingType = type.name,
            validCount = stats.count,
            meanMs = stats.mean, stdMs = stats.std,
            medianMs = stats.median, p90Ms = stats.p90, p95Ms = stats.p95, p99Ms = stats.p99,
            minMs = stats.min, maxMs = stats.max,
            fps = LatencyStats.fps(stats.mean)
        )
    }

    private fun com.meaq.androiddetect.data.model.ModelInfo.toDto(
        experiment: BenchmarkExperiment,
        isA: Boolean
    ) = ModelDto(
        id = id,
        name = displayName,
        sha256 = sha256,
        fileSizeBytes = fileSizeBytes,
        backend = if (isA) experiment.backendA else experiment.backendB,
        loadTimeMs = if (isA) experiment.loadTimeAMs else experiment.loadTimeBMs,
        warmupDone = if (isA) experiment.warmupADone else experiment.warmupBDone,
        inputShape = inputShape,
        outputShape = outputShape,
        outputFormat = outputFormat.name
    )

    private fun PairedSummary.toDto() = PairedSummaryDto(
        pairedImageCount = pairedImageCount,
        excludedImageCount = excludedImageCount,
        meanDeltaMs = meanDeltaMs,
        stdDeltaMs = stdDeltaMs,
        medianDeltaMs = medianDeltaMs,
        ci95LowMs = ci95LowMs,
        ci95HighMs = ci95HighMs,
        modelAFasterCount = modelAFasterCount,
        modelBFasterCount = modelBFasterCount,
        equalCount = equalCount,
        modelBFasterProportion = modelBFasterProportion,
        latencyReductionPercent = latencyReductionPercent,
        throughputImprovementPercent = throughputImprovementPercent
    )
}