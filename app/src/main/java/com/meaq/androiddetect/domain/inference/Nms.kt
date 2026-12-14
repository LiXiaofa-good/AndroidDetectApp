package com.meaq.androiddetect.domain.inference

import com.meaq.androiddetect.data.model.DetectionBox

/**
 * Class-aware 非极大值抑制（NMS）。
 * 规则：
 * 1. 按置信度降序排序；
 * 2. 依次取当前最高分框保留；
 * 3. 抑制与其 IoU >= iouThreshold 且类别相同的剩余框；
 * 4. 置信度与 IoU 相同时按 (classId, x1, y1) 确定性排序，保证结果可复现；
 * 5. 最多保留 maxDetections 个框。
 */
object Nms {

    fun nms(
        boxes: List<DetectionBox>,
        iouThreshold: Float,
        maxDetections: Int = 300
    ): List<DetectionBox> {
        if (boxes.isEmpty()) return emptyList()
        // 确定性排序：置信度降序；并列时按 classId、x1、y1 升序
        val sorted = boxes.sortedWith(
            compareByDescending<DetectionBox> { it.confidence }
                .thenBy { it.classId }
                .thenBy { it.x1 }
                .thenBy { it.y1 }
        )
        val kept = ArrayList<DetectionBox>()
        outer@ for (candidate in sorted) {
            for (keptBox in kept) {
                if (keptBox.classId == candidate.classId) {
                    val overlap = IoU.iou(keptBox, candidate)
                    if (overlap >= iouThreshold) continue@outer
                }
            }
            kept.add(candidate)
            if (kept.size >= maxDetections) break
        }
        return kept
    }
}