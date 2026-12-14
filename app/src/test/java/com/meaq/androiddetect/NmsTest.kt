package com.meaq.androiddetect

import com.meaq.androiddetect.data.model.DetectionBox
import com.meaq.androiddetect.domain.inference.Nms
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NmsTest {

    private fun box(x1: Float, y1: Float, conf: Float, cls: Int = 0) =
        DetectionBox(x1, y1, x1 + 10f, y1 + 10f, cls, conf)

    @Test
    fun `高置信度框保留并抑制高IoU低分框`() {
        val boxes = listOf(box(0f, 0f, 0.9f), box(1f, 1f, 0.5f), box(50f, 50f, 0.6f))
        val kept = Nms.nms(boxes, iouThreshold = 0.45f)
        // 框2与框1 IoU≈0.68>0.45 被抑制；框3不相交保留
        assertEquals(2, kept.size)
        assertEquals(0.9f, kept[0].confidence, 1e-6f)
        assertEquals(0.6f, kept[1].confidence, 1e-6f)
    }

    @Test
    fun `IoU低于阈值不抑制`() {
        // [0,0,10,10] vs [3,3,13,13]：交叠 7x7=49，并集 100+100-49=151，IoU≈0.324 < 0.45
        val boxes = listOf(box(0f, 0f, 0.9f), box(3f, 3f, 0.5f))
        val kept = Nms.nms(boxes, iouThreshold = 0.45f)
        assertEquals(2, kept.size)
    }

    @Test
    fun `不同类别不互相抑制（class-aware）`() {
        val boxes = listOf(box(0f, 0f, 0.9f, cls = 0), box(0f, 0f, 0.5f, cls = 1))
        val kept = Nms.nms(boxes, iouThreshold = 0.45f)
        assertEquals(2, kept.size)
    }

    @Test
    fun `同类别完全重叠只保留最高分`() {
        val boxes = listOf(box(0f, 0f, 0.9f), box(0f, 0f, 0.5f), box(0f, 0f, 0.7f))
        val kept = Nms.nms(boxes, iouThreshold = 0.45f)
        assertEquals(1, kept.size)
        assertEquals(0.9f, kept[0].confidence, 1e-6f)
    }

    @Test
    fun `maxDetections限制保留数量`() {
        val boxes = (0 until 10).map { box(it * 100f, 0f, 0.9f - it * 0.01f) }
        val kept = Nms.nms(boxes, iouThreshold = 0.45f, maxDetections = 5)
        assertEquals(5, kept.size)
    }

    @Test
    fun `置信度并列时确定性排序（按classId和坐标）`() {
        val b1 = box(30f, 0f, 0.8f, cls = 1)
        val b2 = box(10f, 0f, 0.8f, cls = 1)
        val b3 = box(10f, 0f, 0.8f, cls = 0)
        val kept = Nms.nms(listOf(b1, b2, b3), iouThreshold = 0.45f)
        // 并列置信度：classId小的在前；同class按x1升序
        assertTrue(kept.indexOf(b3) < kept.indexOf(b2))
        assertTrue(kept.indexOf(b2) < kept.indexOf(b1))
    }

    @Test
    fun `空输入返回空`() {
        assertTrue(Nms.nms(emptyList(), 0.45f).isEmpty())
    }
}