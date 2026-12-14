package com.meaq.androiddetect.domain.eval

import com.meaq.androiddetect.data.model.PairedImageRecord
import com.meaq.androiddetect.data.model.PairedSummary
import com.meaq.androiddetect.data.model.TimingType
import com.meaq.androiddetect.domain.benchmark.ImageResult
import java.util.Random
import kotlin.math.abs

/**
 * 逐图像配对延迟分析。
 * - 以图片相对路径（imageId）为配对依据，不依赖运行顺序或 CSV 行号；
 * - 仅使用两个模型均完成全部规定轮次的完整配对图片；
 * - 95% 置信区间：配对 Bootstrap，以独立图片为重采样单位，
 *   默认 10000 次重采样、随机种子 42；
 * - 严禁把同一图片的多次重复推理当作独立样本参与置信区间计算。
 */
object PairedAnalysis {

    data class BuildResult(
        val paired: List<PairedImageRecord>,
        val excludedIncomplete: Int,
        val excludedMissing: Int
    )

    /**
     * 构建逐图像配对记录。
     * @param recordsA 模型 A 全部正式（非预热）推理记录
     * @param recordsB 模型 B 全部正式（非预热）推理记录
     * @param repeatRuns 规定重复轮数
     * @param timingType 统计口径
     */
    fun buildPaired(
        recordsA: List<ImageResult>,
        recordsB: List<ImageResult>,
        repeatRuns: Int,
        timingType: TimingType = TimingType.MODEL_ONLY
    ): BuildResult {
        fun pick(records: List<ImageResult>): Map<String, List<Double>> {
            val map = HashMap<String, MutableList<Double>>()
            records.filter { !it.isWarmup && it.success }.forEach { r ->
                map.getOrPut(r.imageId) { ArrayList() }
                    .add(extract(r, timingType))
            }
            return map
        }

        val aMap = pick(recordsA)
        val bMap = pick(recordsB)
        val paired = ArrayList<PairedImageRecord>()
        var excludedIncomplete = 0
        var excludedMissing = 0

        val commonIds = aMap.keys.filter { bMap.containsKey(it) }
        commonIds.forEach { imageId ->
            val aRuns = aMap[imageId]!!
            val bRuns = bMap[imageId]!!
            if (aRuns.size < repeatRuns || bRuns.size < repeatRuns) {
                excludedIncomplete++
                return@forEach
            }
            val meanA = aRuns.take(repeatRuns).average()
            val meanB = bRuns.take(repeatRuns).average()
            val delta = meanA - meanB
            val faster = when {
                abs(delta) < 1e-9 -> 2
                delta > 0 -> 1   // A 比 B 慢 => B 更快
                else -> 0        // A 更快
            }
            paired.add(
                PairedImageRecord(
                    imageId = imageId,
                    imageName = imageId.substringAfterLast('/'),
                    modelARunMs = aRuns.take(repeatRuns),
                    modelBRunMs = bRuns.take(repeatRuns),
                    meanAMs = meanA,
                    meanBMs = meanB,
                    deltaMs = delta,
                    relativeReductionPercent = if (meanA > 0) delta / meanA * 100.0 else 0.0,
                    fasterModel = faster
                )
            )
        }
        // 仅在一侧出现的图片计入排除统计
        excludedMissing = (aMap.keys + bMap.keys).distinct().size - commonIds.size
        paired.sortBy { it.imageId }
        return BuildResult(paired, excludedIncomplete, excludedMissing)
    }

    private fun extract(r: ImageResult, type: TimingType): Double = when (type) {
        TimingType.MODEL_ONLY -> r.timing.inferenceMs
        TimingType.PIPELINE -> r.timing.pipelineMs
        TimingType.FULL -> r.timing.totalMs
    }

    /**
     * 配对 Bootstrap 95% 置信区间。
     * 以图片（配对差 Delta_i）为重采样单位，有放回抽样 n 个，计算均值；
     * 重复 iterations 次后取分布的 2.5% 与 97.5% 分位。
     */
    fun bootstrapCI(
        deltas: List<Double>,
        iterations: Int = 10_000,
        seed: Long = 42L,
        confidence: Double = 0.95
    ): Pair<Double, Double>? {
        if (deltas.isEmpty()) return null
        val n = deltas.size
        val rng = Random(seed)
        val means = DoubleArray(iterations)
        val sample = DoubleArray(n)
        for (it in 0 until iterations) {
            var sum = 0.0
            for (i in 0 until n) {
                sample[i] = deltas[rng.nextInt(n)]
                sum += sample[i]
            }
            means[it] = sum / n
        }
        val sorted = means.sorted()
        val alpha = (1.0 - confidence) / 2.0
        val low = LatencyStats.percentile(sorted, alpha * 100.0)
        val high = LatencyStats.percentile(sorted, (1.0 - alpha) * 100.0)
        return low to high
    }

    /**
     * 汇总配对统计。
     * @param overallMeanAMs 模型 A 全部正式推理的平均延迟（未舍入）
     * @param overallMeanBMs 模型 B 全部正式推理的平均延迟（未舍入）
     */
    fun summarize(
        buildResult: BuildResult,
        overallMeanAMs: Double,
        overallMeanBMs: Double
    ): PairedSummary {
        val paired = buildResult.paired
        val deltas = paired.map { it.deltaMs }
        val ci = bootstrapCI(deltas)
        val meanDelta = deltas.average()
        val stats = LatencyStats.summarize(deltas)
        val fpsA = LatencyStats.fps(overallMeanAMs)
        val fpsB = LatencyStats.fps(overallMeanBMs)
        return PairedSummary(
            pairedImageCount = paired.size,
            excludedImageCount = buildResult.excludedIncomplete + buildResult.excludedMissing,
            meanDeltaMs = meanDelta,
            stdDeltaMs = stats?.std ?: 0.0,
            medianDeltaMs = stats?.median ?: 0.0,
            ci95LowMs = ci?.first ?: Double.NaN,
            ci95HighMs = ci?.second ?: Double.NaN,
            modelAFasterCount = paired.count { it.fasterModel == 0 },
            modelBFasterCount = paired.count { it.fasterModel == 1 },
            equalCount = paired.count { it.fasterModel == 2 },
            modelBFasterProportion = if (paired.isNotEmpty()) {
                paired.count { it.fasterModel == 1 }.toDouble() / paired.size
            } else 0.0,
            latencyReductionPercent = if (overallMeanAMs > 0) {
                (overallMeanAMs - overallMeanBMs) / overallMeanAMs * 100.0
            } else 0.0,
            throughputImprovementPercent = if (fpsA > 0) {
                (fpsB - fpsA) / fpsA * 100.0
            } else 0.0
        )
    }
}