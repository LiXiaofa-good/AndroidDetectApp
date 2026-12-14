package com.meaq.androiddetect.domain.eval

import com.meaq.androiddetect.data.model.LatencySummary
import com.meaq.androiddetect.data.model.TimingType
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * 推理延迟统计。
 * - 样本标准差（分母 n-1）；
 * - 百分位数采用 NumPy 默认 linear 插值：pos = (n-1)*q，两端线性插值，可与其结果对应；
 * - FPS = 1000 / Mean latency(ms)，不做逐图瞬时 FPS 平均。
 */
object LatencyStats {

    data class Stats(
        val count: Int,
        val mean: Double,
        /** 样本标准差（n-1）；样本数 < 2 时为 0.0 */
        val std: Double,
        val median: Double,
        val p90: Double,
        val p95: Double,
        val p99: Double,
        val min: Double,
        val max: Double
    )

    fun summarize(values: List<Double>): Stats? {
        if (values.isEmpty()) return null
        val n = values.size
        val mean = values.average()
        val std = if (n >= 2) {
            val variance = values.sumOf { (it - mean) * (it - mean) } / (n - 1)
            sqrt(variance)
        } else 0.0
        val sorted = values.sorted()
        return Stats(
            count = n,
            mean = mean,
            std = std,
            median = percentile(sorted, 50.0),
            p90 = percentile(sorted, 90.0),
            p95 = percentile(sorted, 95.0),
            p99 = percentile(sorted, 99.0),
            min = sorted.first(),
            max = sorted.last()
        )
    }

    /** 百分位数（NumPy linear 插值）。输入需已排序。q 取 0~100。 */
    fun percentile(sortedValues: List<Double>, q: Double): Double {
        val n = sortedValues.size
        if (n == 0) return Double.NaN
        if (n == 1) return sortedValues[0]
        val pos = (n - 1) * (q / 100.0)
        val lo = floor(pos).toInt()
        val hi = (lo + 1).coerceAtMost(n - 1)
        if (lo == hi) return sortedValues[lo]
        val frac = pos - lo
        return sortedValues[lo] * (1.0 - frac) + sortedValues[hi] * frac
    }

    /** FPS = 1000 / mean(ms)；mean <= 0 时返回 0 */
    fun fps(meanMs: Double): Double =
        if (meanMs > 0.0) 1000.0 / meanMs else 0.0

    fun toSummary(
        modelName: String,
        runId: Int?,
        timingType: TimingType,
        stats: Stats
    ): LatencySummary = LatencySummary(
        modelName = modelName,
        runId = runId,
        timingType = timingType,
        validCount = stats.count,
        meanMs = stats.mean,
        stdMs = stats.std,
        medianMs = stats.median,
        p90Ms = stats.p90,
        p95Ms = stats.p95,
        p99Ms = stats.p99,
        minMs = stats.min,
        maxMs = stats.max,
        fps = fps(stats.mean)
    )

    /** 变异系数 CV = std / mean（可选指标） */
    fun coefficientOfVariation(stats: Stats): Double? =
        if (stats.mean > 0) stats.std / stats.mean else null
}