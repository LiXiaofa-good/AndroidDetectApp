package com.meaq.androiddetect.domain.inference

import com.meaq.androiddetect.data.model.DetectionBox
import com.meaq.androiddetect.data.model.GtBox

/** IoU 计算（轴对齐矩形） */
object IoU {

    fun iou(
        ax1: Float, ay1: Float, ax2: Float, ay2: Float,
        bx1: Float, by1: Float, bx2: Float, by2: Float
    ): Float {
        val ix1 = maxOf(ax1, bx1)
        val iy1 = maxOf(ay1, by1)
        val ix2 = minOf(ax2, bx2)
        val iy2 = minOf(ay2, by2)
        val iw = (ix2 - ix1).coerceAtLeast(0f)
        val ih = (iy2 - iy1).coerceAtLeast(0f)
        val inter = iw * ih
        if (inter <= 0f) return 0f
        val areaA = (ax2 - ax1).coerceAtLeast(0f) * (ay2 - ay1).coerceAtLeast(0f)
        val areaB = (bx2 - bx1).coerceAtLeast(0f) * (by2 - by1).coerceAtLeast(0f)
        val union = areaA + areaB - inter
        if (union <= 0f) return 0f
        return inter / union
    }

    fun iou(a: DetectionBox, b: DetectionBox): Float =
        iou(a.x1, a.y1, a.x2, a.y2, b.x1, b.y1, b.x2, b.y2)

    fun iou(a: DetectionBox, b: GtBox): Float =
        iou(a.x1, a.y1, a.x2, a.y2, b.x1, b.y1, b.x2, b.y2)

    fun iou(a: GtBox, b: GtBox): Float =
        iou(a.x1, a.y1, a.x2, a.y2, b.x1, b.y1, b.x2, b.y2)
}