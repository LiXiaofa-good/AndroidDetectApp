package com.meaq.androiddetect

import com.meaq.androiddetect.data.model.DetectionBox
import com.meaq.androiddetect.data.model.GtBox
import com.meaq.androiddetect.data.model.MatchStatus
import com.meaq.androiddetect.domain.eval.GtMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GtMatcherTest {

    @Test
    fun `完美检测全部TP`() {
        val gts = listOf(
            GtBox(0, 0, 10f, 10f, 20f, 20f),
            GtBox(1, 0, 100f, 100f, 120f, 120f)
        )
        val dets = listOf(
            DetectionBox(10f, 10f, 20f, 20f, 0, 0.9f),
            DetectionBox(100f, 100f, 120f, 120f, 0, 0.8f)
        )
        val r = GtMatcher.match(dets, gts, 0.5f)
        assertEquals(2, r.stats.tp)
        assertEquals(0, r.stats.fp)
        assertEquals(0, r.stats.fn)
        // 不变量
        assertEquals(r.stats.gtCount, r.stats.tp + r.stats.fn)
        assertEquals(r.stats.detCount, r.stats.tp + r.stats.fp)
    }

    @Test
    fun `低于IoU阈值的预测为FP且GT为FN`() {
        val gts = listOf(GtBox(0, 0, 0f, 0f, 10f, 10f))
        val dets = listOf(DetectionBox(0f, 0f, 6f, 6f, 0, 0.9f))  // IoU=36/100=0.36 < 0.5
        val r = GtMatcher.match(dets, gts, 0.5f)
        assertEquals(0, r.stats.tp)
        assertEquals(1, r.stats.fp)
        assertEquals(1, r.stats.fn)
    }

    @Test
    fun `重复检测同一目标只计一次TP第二次为FP`() {
        val gts = listOf(GtBox(0, 0, 0f, 0f, 10f, 10f))
        val dets = listOf(
            DetectionBox(0f, 0f, 10f, 10f, 0, 0.9f),
            DetectionBox(1f, 1f, 11f, 11f, 0, 0.8f)  // 与GT IoU≈0.68>=0.5，但GT已被占用
        )
        val r = GtMatcher.match(dets, gts, 0.5f)
        assertEquals(1, r.stats.tp)
        assertEquals(1, r.stats.fp)
        assertEquals(0, r.stats.fn)
        // 高置信度优先匹配
        assertTrue(r.matched[0].status == MatchStatus.TP)
        assertTrue(r.matched[1].status == MatchStatus.FP)
    }

    @Test
    fun `类别不匹配不能TP`() {
        val gts = listOf(GtBox(0, 0, 0f, 0f, 10f, 10f))
        val dets = listOf(DetectionBox(0f, 0f, 10f, 10f, 1, 0.9f))  // 类别1 vs GT类别0
        val r = GtMatcher.match(dets, gts, 0.5f)
        assertEquals(0, r.stats.tp)
        assertEquals(1, r.stats.fp)
        assertEquals(1, r.stats.fn)
    }

    @Test
    fun `无预测时全部GT为FN且Precision为null`() {
        val gts = listOf(GtBox(0, 0, 0f, 0f, 10f, 10f))
        val r = GtMatcher.match(emptyList(), gts, 0.5f)
        assertEquals(1, r.stats.fn)
        assertNull(r.stats.precision)   // TP+FP=0 -> N/A
        // 有 GT（TP+FN=1>0）：Recall = 0/1 = 0.0（非 null）
        assertEquals(0.0, r.stats.recall!!, 1e-9)
        // F1 分母 2TP+FP+FN = 1 > 0：F1 = 0.0（非 null）
        assertEquals(0.0, r.stats.f1!!, 1e-9)
    }

    @Test
    fun `无GT背景图全部预测为FP`() {
        val dets = listOf(DetectionBox(0f, 0f, 10f, 10f, 0, 0.9f))
        val r = GtMatcher.match(dets, emptyList(), 0.5f)
        assertEquals(1, r.stats.fp)
        assertNull(r.stats.recall)
        assertEquals(0.0, r.stats.precision!!, 1e-9)
    }

    @Test
    fun `Precision Recall F1公式`() {
        // TP=3, FP=1, FN=2（5 个 GT 中 3 个被正确匹配，1 个误检，2 个漏检）
        val gts = (0 until 5).map { GtBox(it, it, it * 20f, 0f, it * 20f + 10f, 10f) }
        val dets = listOf(
            DetectionBox(0f, 0f, 10f, 10f, 0, 0.95f),
            DetectionBox(20f, 0f, 30f, 10f, 1, 0.9f),
            DetectionBox(40f, 0f, 50f, 10f, 2, 0.85f),
            DetectionBox(80f, 0f, 90f, 10f, 3, 0.8f)   // 与 gt3 同类但 IoU=0 -> FP
        )
        val r = GtMatcher.match(dets, gts, 0.5f)
        assertEquals(3, r.stats.tp)
        assertEquals(1, r.stats.fp)
        assertEquals(2, r.stats.fn)
        assertEquals(3.0 / 4.0, r.stats.precision!!, 1e-9)
        assertEquals(3.0 / 5.0, r.stats.recall!!, 1e-9)
        assertEquals(2.0 * 3 / (2.0 * 3 + 1 + 2), r.stats.f1!!, 1e-9)
    }

    @Test
    fun `高置信度优先选择最优GT匹配`() {
        // 两个GT，一个预测位于中间更接近GT2
        val gts = listOf(
            GtBox(0, 0, 0f, 0f, 10f, 10f),      // GT1
            GtBox(1, 0, 8f, 0f, 18f, 10f)       // GT2
        )
        // 预测与GT2完全重叠（IoU=1），与GT1 IoU=2/18≈0.11
        val dets = listOf(DetectionBox(8f, 0f, 18f, 10f, 0, 0.9f))
        val r = GtMatcher.match(dets, gts, 0.5f)
        assertEquals(1, r.stats.tp)
        assertEquals(1, r.matched[0].matchedGtId)  // 匹配到GT2（索引1）
        assertEquals(1f, r.matched[0].matchedIoU, 1e-6f)
    }

    @Test
    fun `均值匹配IoU只统计TP`() {
        val gts = listOf(
            GtBox(0, 0, 0f, 0f, 10f, 10f),
            GtBox(1, 0, 100f, 100f, 110f, 110f)
        )
        val dets = listOf(
            DetectionBox(0f, 0f, 10f, 10f, 0, 0.9f),      // TP IoU=1
            DetectionBox(100f, 100f, 104f, 104f, 0, 0.8f), // 与GT2 IoU=16/100=0.16 -> FP
            DetectionBox(200f, 200f, 210f, 210f, 0, 0.7f)  // FP
        )
        val r = GtMatcher.match(dets, gts, 0.5f)
        assertEquals(1, r.stats.tp)
        assertEquals(1.0, r.stats.meanMatchedIoU!!, 1e-6)
    }

    @Test
    fun `多图累计aggregate`() {
        val s1 = com.meaq.androiddetect.data.model.ImageEvalStats(2, 3, 2, 1, 0, null, null, null, null)
        val s2 = com.meaq.androiddetect.data.model.ImageEvalStats(3, 2, 1, 1, 2, null, null, null, null)
        val agg = GtMatcher.aggregate(listOf(s1, s2))
        assertEquals(5, agg.gtCount)
        assertEquals(5, agg.detCount)
        assertEquals(3, agg.tp)
        assertEquals(2, agg.fp)
        assertEquals(2, agg.fn)
        assertEquals(3.0 / 5.0, agg.precision!!, 1e-9)
        assertEquals(3.0 / 5.0, agg.recall!!, 1e-9)
    }
}