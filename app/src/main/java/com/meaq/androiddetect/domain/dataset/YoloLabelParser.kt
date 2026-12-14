package com.meaq.androiddetect.domain.dataset

import com.meaq.androiddetect.data.model.GtBox

/**
 * YOLO 归一化标签解析。
 * 每行格式：class_id x_center y_center width height（坐标均为 0~1 归一化值）
 * 例：0 0.531250 0.448437 0.126562 0.135938
 */
object YoloLabelParser {

    data class ParseResult(
        /** 解析成功的标注框（已换算为像素坐标，并裁剪至图像边界） */
        val boxes: List<GtBox>,
        /** 非法行内容（用于统计与错误导出） */
        val invalidLines: List<String>
    )

    /** 允许的归一化坐标越界容差（YOLO 标注常见轻微越界，超出容差判定为非法行） */
    private const val COORD_TOLERANCE = 0.02f

    fun parse(content: String, imageWidth: Int, imageHeight: Int): ParseResult {
        val boxes = ArrayList<GtBox>()
        val invalid = ArrayList<String>()
        if (imageWidth <= 0 || imageHeight <= 0) {
            return ParseResult(emptyList(), listOf("图像尺寸非法: ${imageWidth}x$imageHeight"))
        }
        var id = 0
        content.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty()) return@forEach
            val parts = line.split(Regex("\\s+"))
            var ok = parts.size == 5
            var classId = -1
            var cx = 0f; var cy = 0f; var w = 0f; var h = 0f
            if (ok) {
                classId = parts[0].toIntOrNull() ?: -1
                cx = parts[1].toFloatOrNull() ?: Float.NaN
                cy = parts[2].toFloatOrNull() ?: Float.NaN
                w = parts[3].toFloatOrNull() ?: Float.NaN
                h = parts[4].toFloatOrNull() ?: Float.NaN
                ok = classId >= 0 &&
                    !cx.isNaN() && !cy.isNaN() && !w.isNaN() && !h.isNaN() &&
                    w >= 0f && h >= 0f
                // 坐标范围检查（带容差）
                if (ok) {
                    val lo = -COORD_TOLERANCE
                    val hi = 1f + COORD_TOLERANCE
                    ok = cx in lo..hi && cy in lo..hi && w in 0f..hi && h in 0f..hi
                }
            }
            if (ok) {
                // 归一化 -> 像素中心/宽高 -> x1y1x2y2，并裁剪至图像边界
                val pw = (w * imageWidth).coerceIn(0f, imageWidth.toFloat())
                val ph = (h * imageHeight).coerceIn(0f, imageHeight.toFloat())
                val pcx = cx.coerceIn(0f, 1f) * imageWidth
                val pcy = cy.coerceIn(0f, 1f) * imageHeight
                boxes.add(
                    GtBox(
                        id = id++,
                        classId = classId,
                        x1 = (pcx - pw / 2f).coerceIn(0f, imageWidth.toFloat()),
                        y1 = (pcy - ph / 2f).coerceIn(0f, imageHeight.toFloat()),
                        x2 = (pcx + pw / 2f).coerceIn(0f, imageWidth.toFloat()),
                        y2 = (pcy + ph / 2f).coerceIn(0f, imageHeight.toFloat())
                    )
                )
            } else {
                invalid.add(line)
            }
        }
        return ParseResult(boxes, invalid)
    }

    /** 判断标签文件是否为空（无有效内容行） */
    fun isEmpty(content: String): Boolean =
        content.lineSequence().none { it.isNotBlank() }
}