package com.meaq.androiddetect

import com.meaq.androiddetect.data.model.TimingRecord
import com.meaq.androiddetect.data.model.TimingType
import com.meaq.androiddetect.domain.benchmark.ImageResult
import com.meaq.androiddetect.domain.eval.PairedAnalysis
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PairedAnalysisTest {

    private fun rec(
        modelId: Long,
        imageId: String,
        runId: Int,
        inferenceMs: Double
    ) = ImageResult(
        modelId = modelId,
        modelName = if (modelId == 1L) "A" else "B",
        modelSha256 = "",
        runId = runId,
        imageId = imageId,
        imageName = imageId,
        imageOrder = 0,
        isWarmup = false,
        timing = TimingRecord(inferenceMs = inferenceMs),
        detections = emptyList(),
        success = true,
        errorMessage = "",
        timestamp = 0L,
        thermalStatus = ""
    )

    @Test
    fun `配对以图片ID匹配且按轮次平均`() {
        val recordsA = listOf(
            rec(1, "img1", 1, 10.0), rec(1, "img1", 2, 12.0), rec(1, "img1", 3, 14.0),
            rec(1, "img2", 1, 20.0), rec(1, "img2", 2, 22.0), rec(1, "img2", 3, 24.0)
        )
        val recordsB = listOf(
            rec(2, "img1", 1, 6.0), rec(2, "img1", 2, 6.0), rec(2, "img1", 3, 6.0),
            rec(2, "img2", 1, 30.0), rec(2, "img2", 2, 30.0), rec(2, "img2", 3, 30.0)
        )
        val result = PairedAnalysis.buildPaired(recordsA, recordsB, repeatRuns = 3)
        assertEquals(2, result.paired.size)
        val p1 = result.paired.first { it.imageId == "img1" }
        assertEquals(12.0, p1.meanAMs, 1e-9)   // (10+12+14)/3
        assertEquals(6.0, p1.meanBMs, 1e-9)
        assertEquals(6.0, p1.deltaMs, 1e-9)    // B 更快
        assertEquals(1, p1.fasterModel)
        val p2 = result.paired.first { it.imageId == "img2" }
        assertEquals(-8.0, p2.deltaMs, 1e-9)   // A 更快
        assertEquals(0, p2.fasterModel)
    }

    @Test
    fun `不完整轮次的图片被排除`() {
        val recordsA = listOf(
            rec(1, "img1", 1, 10.0), rec(1, "img1", 2, 10.0), rec(1, "img1", 3, 10.0),
            rec(1, "img2", 1, 20.0)  // 只有1轮（不完整，且不在B侧 -> 计入排除）
        )
        val recordsB = listOf(
            rec(2, "img1", 1, 6.0), rec(2, "img1", 2, 6.0), rec(2, "img1", 3, 6.0)
        )
        val result = PairedAnalysis.buildPaired(recordsA, recordsB, repeatRuns = 3)
        assertEquals(1, result.paired.size)
        // img2 缺失完整轮次：不进入配对，计入排除统计
        assertEquals(1, result.excludedIncomplete + result.excludedMissing)
    }

    @Test
    fun `失败记录不参与配对`() {
        val a = listOf(
            rec(1, "img1", 1, 10.0), rec(1, "img1", 2, 10.0), rec(1, "img1", 3, 10.0)
        )
        val b = listOf(
            rec(2, "img1", 1, 6.0),
            rec(2, "img1", 2, 6.0).let { it.copy(success = false) },  // 失败轮
            rec(2, "img1", 3, 6.0)
        )
        val result = PairedAnalysis.buildPaired(a, b, repeatRuns = 3)
        assertEquals(0, result.paired.size)
        assertEquals(1, result.excludedIncomplete)
    }

    @Test
    fun `预热记录不参与配对`() {
        val a = listOf(rec(1, "img1", 0, 99.0).copy(isWarmup = true)) +
            (1..3).map { rec(1, "img1", it, 10.0) }
        val b = (1..3).map { rec(2, "img1", it, 6.0) }
        val result = PairedAnalysis.buildPaired(a, b, repeatRuns = 3)
        assertEquals(1, result.paired.size)
        assertEquals(10.0, result.paired[0].meanAMs, 1e-9)
    }

    @Test
    fun `Bootstrap置信区间确定性（固定种子42）`() {
        val deltas = listOf(1.0, -2.0, 3.0, 0.5, -0.5, 2.0, 1.5, -1.0)
        val ci1 = PairedAnalysis.bootstrapCI(deltas, iterations = 2000, seed = 42)
        val ci2 = PairedAnalysis.bootstrapCI(deltas, iterations = 2000, seed = 42)
        assertNotNull(ci1)
        assertEquals(ci1!!.first, ci2!!.first, 1e-12)   // 同种子结果完全一致
        assertEquals(ci1.second, ci2.second, 1e-12)
        // 均值 0.5625 应落在区间内（大样本）
        val mean = deltas.average()
        assertTrue(ci1.first <= mean + 1e-6)
        assertTrue(ci1.second >= mean - 1e-6)
        assertTrue(ci1.first < ci1.second)
    }

    @Test
    fun `Bootstrap不把同一图片的重复当独立样本`() {
        // 构造极端情况：两图配对差分别为 +10 和 -10
        val deltas = listOf(10.0, -10.0)
        val ci = PairedAnalysis.bootstrapCI(deltas, iterations = 5000, seed = 42)
        assertNotNull(ci)
        // 以图为单位重采样：每次均值是 {10, 0, -10} 三种取值之一
        // 95% CI 必然在 [-10, 10] 内且接近 [-10, 10]
        assertTrue(ci!!.first >= -10.0 - 1e-9)
        assertTrue(ci.second <= 10.0 + 1e-9)
    }

    @Test
    fun `汇总统计计算`() {
        val recordsA = (1..3).map { rec(1, "img1", it, 10.0) }
        val recordsB = (1..3).map { rec(2, "img1", it, 8.0) }
        val build = PairedAnalysis.buildPaired(recordsA, recordsB, 3)
        val summary = PairedAnalysis.summarize(build, overallMeanAMs = 10.0, overallMeanBMs = 8.0)
        assertEquals(1, summary.pairedImageCount)
        assertEquals(2.0, summary.meanDeltaMs, 1e-9)
        assertEquals(20.0, summary.latencyReductionPercent, 1e-9)   // (10-8)/10
        assertEquals(25.0, summary.throughputImprovementPercent, 1e-9)  // (125-100)/100
        assertEquals(1, summary.modelBFasterCount)
        assertEquals(1.0, summary.modelBFasterProportion, 1e-9)
    }

    @Test
    fun `相对降低比例与faster模型判定一致`() {
        val recordsA = (1..3).map { rec(1, "img1", it, 10.0) }
        val recordsB = (1..3).map { rec(2, "img1", it, 12.0) }  // B 更慢
        val build = PairedAnalysis.buildPaired(recordsA, recordsB, 3)
        val p = build.paired[0]
        assertEquals(0, p.fasterModel)  // A 更快
        assertTrue(abs(p.relativeReductionPercent + 20.0) < 1e-9)  // -20%
    }
}