package com.meaq.androiddetect.domain.eval

import com.meaq.androiddetect.data.model.DetectionBox
import com.meaq.androiddetect.data.model.GtBox
import com.meaq.androiddetect.data.model.ImageEvalStats
import com.meaq.androiddetect.data.model.MatchStatus
import com.meaq.androiddetect.data.model.MatchedDetection
import com.meaq.androiddetect.domain.inference.IoU

/**
 * GT 匹配与精度指标计算（与论文协议一致）：
 * 1. 预测框按置信度降序排序（并列时确定性排序）；
 * 2. 每个预测框与同类别的未匹配 GT 计算 IoU，取最大者；
 * 3. IoU >= 阈值 -> TP（每框最多匹配一次），否则 FP；
 * 4. 未被匹配的 GT -> FN；
 * 5. Precision = TP/(TP+FP)，Recall = TP/(TP+FN)，F1 = 2TP/(2TP+FP+FN)；
 * 6. 分母为 0 时返回 null（显示 N/A），禁止 NaN/Infinity。
 * 不变量：GT = TP + FN，Det = TP + FP。
 */
object GtMatcher {

    data class MatchResult(
        val matched: List<MatchedDetection>,
        val unmatchedGtIds: List<Int>,
        val stats: ImageEvalStats
    )

    fun match(
        detections: List<DetectionBox>,
        gtBoxes: List<GtBox>,
        iouThreshold: Float
    ): MatchResult {
        // 确定性排序：置信度降序；并列按 (classId, x1, y1, x2, y2)
        val sortedDets = detections.sortedWith(
            compareByDescending<DetectionBox> { it.confidence }
                .thenBy { it.classId }
                .thenBy { it.x1 }
                .thenBy { it.y1 }
                .thenBy { it.x2 }
                .thenBy { it.y2 }
        )
        val gtMatched = BooleanArray(gtBoxes.size)
        val matched = ArrayList<MatchedDetection>(sortedDets.size)

        sortedDets.forEach { det ->
            var bestIdx = -1
            var bestIoU = 0f
            gtBoxes.forEachIndexed { idx, gt ->
                if (!gtMatched[idx] && gt.classId == det.classId) {
                    val iou = IoU.iou(det, gt)
                    if (iou > bestIoU) {
                        bestIoU = iou
                        bestIdx = idx
                    }
                }
            }
            if (bestIdx >= 0 && bestIoU >= iouThreshold) {
                gtMatched[bestIdx] = true
                matched.add(
                    MatchedDetection(det, MatchStatus.TP, bestIdx, bestIoU)
                )
            } else {
                matched.add(MatchedDetection(det, MatchStatus.FP, -1, 0f))
            }
        }

        val unmatchedGt = gtBoxes.mapIndexedNotNull { idx, gt ->
            if (gtMatched[idx]) null else gt.id
        }
        val tp = gtMatched.count { it }
        val fp = matched.size - tp
        val fn = unmatchedGt.size
        val detCount = sortedDets.size
        val gtCount = gtBoxes.size

        // 不变量校验（防御性，理论上恒成立）
        check(tp + fn == gtCount) { "不变量破坏: GT($gtCount) != TP($tp)+FN($fn)" }
        check(tp + fp == detCount) { "不变量破坏: Det($detCount) != TP($tp)+FP($fp)" }

        val precision = safeDiv(tp.toDouble(), (tp + fp).toDouble())
        val recall = safeDiv(tp.toDouble(), (tp + fn).toDouble())
        val f1 = safeDiv(2.0 * tp, (2.0 * tp + fp + fn))
        val matchedIous = matched.filter { it.status == MatchStatus.TP }.map { it.matchedIoU.toDouble() }
        val meanIou = if (matchedIous.isEmpty()) null else matchedIous.average()

        return MatchResult(
            matched = matched,
            unmatchedGtIds = unmatchedGt,
            stats = ImageEvalStats(
                gtCount = gtCount,
                detCount = detCount,
                tp = tp,
                fp = fp,
                fn = fn,
                precision = precision,
                recall = recall,
                f1 = f1,
                meanMatchedIoU = meanIou
            )
        )
    }

    /** 分母为 0 时返回 null（UI 显示 N/A），避免 NaN / Infinity */
    fun safeDiv(numerator: Double, denominator: Double): Double? =
        if (denominator == 0.0 || denominator.isNaN()) null else numerator / denominator

    /** 累计多图 TP/FP/FN 汇总（完整数据集精度统计） */
    fun aggregate(statsList: List<ImageEvalStats>): ImageEvalStats {
        val gt = statsList.sumOf { it.gtCount }
        val det = statsList.sumOf { it.detCount }
        val tp = statsList.sumOf { it.tp }
        val fp = statsList.sumOf { it.fp }
        val fn = statsList.sumOf { it.fn }
        val iouSum = statsList.mapNotNull { s ->
            s.meanMatchedIoU?.let { it * s.tp }
        }.sum()
        val meanIou = if (tp > 0) iouSum / tp else null
        return ImageEvalStats(
            gtCount = gt,
            detCount = det,
            tp = tp,
            fp = fp,
            fn = fn,
            precision = safeDiv(tp.toDouble(), (tp + fp).toDouble()),
            recall = safeDiv(tp.toDouble(), (tp + fn).toDouble()),
            f1 = safeDiv(2.0 * tp, (2.0 * tp + fp + fn)),
            meanMatchedIoU = meanIou
        )
    }
}