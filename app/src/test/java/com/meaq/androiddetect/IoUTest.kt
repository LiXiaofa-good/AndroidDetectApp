package com.meaq.androiddetect

import com.meaq.androiddetect.data.model.DetectionBox
import com.meaq.androiddetect.data.model.GtBox
import com.meaq.androiddetect.domain.inference.IoU
import org.junit.Assert.assertEquals
import org.junit.Test

class IoUTest {

    @Test
    fun `完全重叠时IoU为1`() {
        val iou = IoU.iou(0f, 0f, 10f, 10f, 0f, 0f, 10f, 10f)
        assertEquals(1f, iou, 1e-6f)
    }

    @Test
    fun `不相交时IoU为0`() {
        val iou = IoU.iou(0f, 0f, 10f, 10f, 20f, 20f, 30f, 30f)
        assertEquals(0f, iou, 1e-6f)
    }

    @Test
    fun `仅边接触时IoU为0`() {
        val iou = IoU.iou(0f, 0f, 10f, 10f, 10f, 0f, 20f, 10f)
        assertEquals(0f, iou, 1e-6f)
    }

    @Test
    fun `半重叠时IoU为三分之一`() {
        // A=[0,0,10,10] B=[5,0,15,10]，交叠 5x10=50，并集 100+100-50=150
        val iou = IoU.iou(0f, 0f, 10f, 10f, 5f, 0f, 15f, 10f)
        assertEquals(1f / 3f, iou, 1e-6f)
    }

    @Test
    fun `包含关系IoU为小框面积比大框面积`() {
        // A=[0,0,10,10] B=[2,2,8,8]，交叠 6x6=36，并集 100
        val iou = IoU.iou(0f, 0f, 10f, 10f, 2f, 2f, 8f, 8f)
        assertEquals(0.36f, iou, 1e-6f)
    }

    @Test
    fun `零面积框IoU为0`() {
        val iou = IoU.iou(0f, 0f, 0f, 0f, 0f, 0f, 10f, 10f)
        assertEquals(0f, iou, 1e-6f)
    }

    @Test
    fun `DetectionBox与GtBox重载一致`() {
        val det = DetectionBox(0f, 0f, 10f, 10f, 0, 0.9f)
        val gt = GtBox(0, 0, 0f, 0f, 10f, 10f)
        assertEquals(IoU.iou(det, det), IoU.iou(det, gt), 1e-6f)
        assertEquals(1f, IoU.iou(det, gt), 1e-6f)
    }

    @Test
    fun `对称性`() {
        val a = IoU.iou(0f, 0f, 10f, 10f, 4f, 4f, 14f, 14f)
        val b = IoU.iou(4f, 4f, 14f, 14f, 0f, 0f, 10f, 10f)
        assertEquals(a, b, 1e-6f)
    }
}