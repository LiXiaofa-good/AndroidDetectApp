package com.meaq.androiddetect

import com.meaq.androiddetect.domain.eval.LatencyStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

class LatencyStatsTest {

    @Test
    fun `均值计算`() {
        val s = LatencyStats.summarize(listOf(10.0, 20.0, 30.0, 40.0))!!
        assertEquals(25.0, s.mean, 1e-9)
    }

    @Test
    fun `样本标准差分母为n-1`() {
        // 数据 [10,20,30,40]，mean=25，样本方差 = (225+25+25+225)/3 = 500/3
        val s = LatencyStats.summarize(listOf(10.0, 20.0, 30.0, 40.0))!!
        assertEquals(sqrt(500.0 / 3.0), s.std, 1e-9)
    }

    @Test
    fun `单样本标准差为0`() {
        val s = LatencyStats.summarize(listOf(5.0))!!
        assertEquals(0.0, s.std, 1e-9)
    }

    @Test
    fun `中位数奇数个`() {
        val s = LatencyStats.summarize(listOf(3.0, 1.0, 2.0))!!
        assertEquals(2.0, s.median, 1e-9)
    }

    @Test
    fun `中位数偶数个取平均`() {
        val s = LatencyStats.summarize(listOf(4.0, 1.0, 3.0, 2.0))!!
        assertEquals(2.5, s.median, 1e-9)
    }

    @Test
    fun `百分位数NumPy linear插值对应`() {
        // NumPy: np.percentile([1,2,3,4], 90) = 3.7 （pos=(4-1)*0.9=2.7 -> 3+0.7*(4-3)=3.7）
        val sorted = listOf(1.0, 2.0, 3.0, 4.0)
        assertEquals(3.7, LatencyStats.percentile(sorted, 90.0), 1e-9)
        // np.percentile([1,2,3,4], 50) = 2.5
        assertEquals(2.5, LatencyStats.percentile(sorted, 50.0), 1e-9)
        // np.percentile([1,2,3,4], 0) = 1
        assertEquals(1.0, LatencyStats.percentile(sorted, 0.0), 1e-9)
        // np.percentile([1,2,3,4], 100) = 4
        assertEquals(4.0, LatencyStats.percentile(sorted, 100.0), 1e-9)
    }

    @Test
    fun `百分位数整数位置不插值`() {
        // [1,2,3,4] p25: pos=0.75 -> 1+0.75*(2-1)=1.75
        val sorted = listOf(1.0, 2.0, 3.0, 4.0)
        assertEquals(1.75, LatencyStats.percentile(sorted, 25.0), 1e-9)
    }

    @Test
    fun `P90 P95 P99单调不减`() {
        val values = List(100) { it * 1.3 + 5.0 }
        val s = LatencyStats.summarize(values)!!
        assertTrue(s.p90 <= s.p95)
        assertTrue(s.p95 <= s.p99)
        assertTrue(s.min <= s.median)
        assertTrue(s.median <= s.max)
    }

    @Test
    fun `FPS等于1000除以均值`() {
        assertEquals(40.0, LatencyStats.fps(25.0), 1e-9)
        assertEquals(0.0, LatencyStats.fps(0.0), 1e-9)
    }

    @Test
    fun `空数据返回null`() {
        assertNull(LatencyStats.summarize(emptyList()))
    }
}