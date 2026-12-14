package com.meaq.androiddetect.domain.inference

import com.meaq.androiddetect.data.model.DetectionBox
import com.meaq.androiddetect.data.model.OutputFormat

/**
 * YOLO ONNX 输出解析器。
 * 支持格式：
 * 1. Raw YOLO（YOLO11 导出风格）：[1, 4+C, N] / [1, N, 4+C]，cx,cy,w,h + 类别分数（已含 sigmoid，不再执行）
 * 2. 带 Objectness（YOLOv5 风格）：[1, 5+C, N]，score = obj_conf * cls_conf
 * 3. 已包含 NMS：[1, N, 6] -> x1,y1,x2,y2,score,class_id，不再执行 NMS
 *
 * 坐标自动检测：几何值最大值 <= 2.0 视为归一化坐标并乘以 inputSize。
 */
object OutputParser {

    data class ParseResult(
        /** 检测框（模型输入坐标系，需经 Letterbox 反映射） */
        val boxes: List<DetectionBox>,
        /** 是否需要执行 NMS */
        val needNms: Boolean,
        /** 解析说明（写入实验记录） */
        val note: String
    )

    data class FormatDetectResult(
        val format: OutputFormat,
        val hint: String,
        /** 推断的类别数（raw 格式） */
        val numClasses: Int,
        val ambiguous: Boolean
    )

    /**
     * 依据输出张量形状自动判断输出语义（不盲信形状，歧义时要求用户确认）。
     * 规则：
     * - [1, X, Y] 且 Y >= 1000：非转置 raw 输出（典型 N=8400）
     * - [1, X, Y] 且 X >= 1000 且 Y in 4..85：转置 raw 输出
     * - [1, X, Y] 且 X < 1000 且 Y in 4..7：疑似已含 NMS 的输出（存在歧义，默认 NMS_DONE 并提示确认）
     */
    fun detectFormat(
        outputShape: LongArray,
        numOutputNodes: Int,
        extraNote: String = ""
    ): FormatDetectResult {
        // 拼接多输出说明（主检测输出已由调用方选定，特征图输出不影响格式判断）
        fun hint(base: String): String =
            if (extraNote.isBlank()) base else "$extraNote；$base"

        if (outputShape.size != 3 || outputShape[0] != 1L) {
            return FormatDetectResult(
                format = OutputFormat.AUTO,
                hint = hint("不支持的输出形状 ${outputShape.contentToString()}（仅支持 3 维且 batch=1）"),
                numClasses = 1,
                ambiguous = true
            )
        }
        val x = outputShape[1]
        val y = outputShape[2]
        val bigDim = 1000L
        return when {
            y >= bigDim -> {
                // [1, C, N]：C = 4+C_cls（YOLO11）或 5+C_cls（YOLOv5）
                val classes = (x - 4).toInt()
                if (classes >= 1) {
                    if (x == 5L) {
                        FormatDetectResult(
                            OutputFormat.RAW_YOLO,
                            hint("单类别 Raw YOLO 输出 [1,5,$y]：cx,cy,w,h,class_score"),
                            1, ambiguous = false
                        )
                    } else {
                        FormatDetectResult(
                            OutputFormat.RAW_YOLO,
                            hint("Raw YOLO 输出 [1,$x,$y]，按 4+$classes 类别解析；" +
                                "若实际为带 Objectness 的 YOLOv5 导出请手动指定"),
                            classes, ambiguous = x >= 6L
                        )
                    }
                } else {
                    FormatDetectResult(
                        OutputFormat.AUTO,
                        hint("通道数 $x 不足（<5），无法按 YOLO raw 输出解析"),
                        1, ambiguous = true
                    )
                }
            }
            x >= bigDim && y in 4..85 -> {
                val classes = (y - 4).toInt()
                FormatDetectResult(
                    OutputFormat.RAW_YOLO,
                    hint("转置 Raw YOLO 输出 [1,$x,$y]，按 4+$classes 类别解析"),
                    maxOf(classes, 1), ambiguous = y >= 6L
                )
            }
            x < bigDim && y in 4..7 -> {
                val y6 = y == 6L
                FormatDetectResult(
                    if (y6) OutputFormat.NMS_DONE else OutputFormat.AUTO,
                    if (y6) {
                        hint("疑似已包含 NMS 的输出 [1,$x,6]：x1,y1,x2,y2,score,class_id，" +
                            "默认不再执行 NMS；若为转置 raw 输出请手动指定")
                    } else {
                        hint("输出形状 [1,$x,$y] 无法识别，请手动指定解析方式")
                    },
                    1, ambiguous = true
                )
            }
            else -> FormatDetectResult(
                OutputFormat.AUTO,
                hint("无法识别的输出形状 ${outputShape.contentToString()}，请手动指定解析方式"),
                1, ambiguous = true
            )
        }
    }

    /**
     * 解析输出张量数据。
     * @param data 展平的输出数据（floatBuffer 顺序）
     * @param shape 输出形状
     * @param format 指定的解析方式
     * @param numClasses 类别数（raw 格式）
     */
    fun parse(
        data: FloatArray,
        shape: LongArray,
        format: OutputFormat,
        numClasses: Int,
        confThreshold: Float,
        inputSize: Int
    ): ParseResult {
        require(shape.size == 3 && shape[0] == 1L && shape[1] * shape[2] == data.size.toLong()) {
            "不支持的检测输出形状：${shape.contentToString()}"
        }
        require(data.all { it.isFinite() }) { "模型输出包含 NaN 或 Infinity，请检查模型权重及输入" }
        return when (format) {
            OutputFormat.RAW_YOLO -> parseRaw(data, shape, numClasses, confThreshold, inputSize, withObjectness = false)
            OutputFormat.RAW_YOLO_WITH_OBJECTNESS ->
                parseRaw(data, shape, numClasses, confThreshold, inputSize, withObjectness = true)
            OutputFormat.NMS_DONE -> parseNmsDone(data, shape, confThreshold, inputSize)
            OutputFormat.AUTO, OutputFormat.CUSTOM -> error("输出格式未确定，无法解析。请在模型管理中手动指定输出解析方式")
        }
    }

    /**
     * Raw YOLO 输出解析。
     * 非转置 [1, C, N]：data[c*N + i]
     * 转置 [1, N, C]：data[i*C + c]
     */
    private fun parseRaw(
        data: FloatArray,
        shape: LongArray,
        numClasses: Int,
        confThreshold: Float,
        inputSize: Int,
        withObjectness: Boolean
    ): ParseResult {
        val x = shape[1]
        val y = shape[2]
        val channels: Int
        val n: Int
        val transposed: Boolean
        if (y >= 1000) {
            // [1, C, N]：C 小 N 大（典型 N=8400）——非转置
            channels = x.toInt(); n = y.toInt(); transposed = false
        } else if (x >= 1000) {
            // [1, N, C]：N 大 C 小 ——转置
            channels = y.toInt(); n = x.toInt(); transposed = true
        } else {
            // 两个维度都小（测试 / 自定义导出）：按通道数约束判断
            // 非转置 [1, C, N] 要求 C >= 5（4 几何 + 至少 1 类别）；否则按转置 [1, N, C]
            if (x >= 5) {
                channels = x.toInt(); n = y.toInt(); transposed = false
            } else {
                channels = y.toInt(); n = x.toInt(); transposed = true
            }
        }
        val geometryOffset = if (withObjectness) 5 else 4
        val classes = if (withObjectness) {
            maxOf(1, channels - 5)
        } else {
            if (numClasses > 0) minOf(numClasses, channels - 4) else channels - 4
        }
        require(channels >= geometryOffset + classes) {
            "通道数 $channels 与类别数 $classes 不匹配（withObjectness=$withObjectness）"
        }

        // 归一化坐标检测：扫描几何通道最大值
        var geoMax = 0f
        if (!transposed) {
            for (c in 0 until 4) {
                val base = c * n
                for (i in 0 until n) {
                    val v = kotlin.math.abs(data[base + i])
                    if (v > geoMax) geoMax = v
                }
            }
        } else {
            for (i in 0 until n) {
                for (c in 0 until 4) {
                    val v = kotlin.math.abs(data[i * channels + c])
                    if (v > geoMax) geoMax = v
                }
            }
        }
        val normalized = geoMax in 0f..2f
        val coordScale = if (normalized) inputSize.toFloat() else 1f

        val boxes = ArrayList<DetectionBox>(64)
        val clsStart = geometryOffset

        for (i in 0 until n) {
            // 读取几何
            val cx: Float
            val cy: Float
            val w: Float
            val h: Float
            var bestScore = 0f
            var bestCls = 0
            if (!transposed) {
                cx = data[i] * coordScale
                cy = data[n + i] * coordScale
                w = data[2 * n + i] * coordScale
                h = data[3 * n + i] * coordScale
                if (withObjectness) {
                    val obj = data[4 * n + i]
                    for (c in 0 until classes) {
                        val score = obj * data[(clsStart + c) * n + i]
                        if (score > bestScore) {
                            bestScore = score; bestCls = c
                        }
                    }
                } else {
                    for (c in 0 until classes) {
                        val score = data[(clsStart + c) * n + i]
                        if (score > bestScore) {
                            bestScore = score; bestCls = c
                        }
                    }
                }
            } else {
                val row = i * channels
                cx = data[row] * coordScale
                cy = data[row + 1] * coordScale
                w = data[row + 2] * coordScale
                h = data[row + 3] * coordScale
                if (withObjectness) {
                    val obj = data[row + 4]
                    for (c in 0 until classes) {
                        val score = obj * data[row + clsStart + c]
                        if (score > bestScore) {
                            bestScore = score; bestCls = c
                        }
                    }
                } else {
                    for (c in 0 until classes) {
                        val score = data[row + clsStart + c]
                        if (score > bestScore) {
                            bestScore = score; bestCls = c
                        }
                    }
                }
            }
            // 注：YOLO11 导出分数已含 sigmoid，此处不重复执行
            if (bestScore >= confThreshold && w > 0f && h > 0f) {
                boxes.add(
                    DetectionBox(
                        x1 = cx - w / 2f,
                        y1 = cy - h / 2f,
                        x2 = cx + w / 2f,
                        y2 = cy + h / 2f,
                        classId = bestCls,
                        confidence = bestScore
                    )
                )
            }
        }
        val note = buildString {
            append("Raw YOLO解析: shape=${shape.contentToString()}, ")
            append(if (transposed) "转置布局" else "标准布局")
            append(", channels=$channels, N=$n, classes=$classes")
            append(if (withObjectness) ", 含objectness" else "")
            append(if (normalized) ", 坐标已归一化->乘$inputSize" else "")
        }
        return ParseResult(boxes, needNms = true, note = note)
    }

    /** 已包含 NMS 的输出解析：[1, N, 6] -> x1,y1,x2,y2,score,class_id */
    private fun parseNmsDone(
        data: FloatArray,
        shape: LongArray,
        confThreshold: Float,
        inputSize: Int
    ): ParseResult {
        val n = shape[1].toInt()
        val row = shape[2].toInt()
        require(row >= 6) { "NMS 输出最后一维应为 6，实际 $row" }
        // 归一化检测（x2,y2 通道）
        var geoMax = 0f
        for (i in 0 until n) {
            for (c in intArrayOf(2, 3)) {
                val v = kotlin.math.abs(data[i * row + c])
                if (v > geoMax) geoMax = v
            }
        }
        val coordScale = if (geoMax in 0f..2f) inputSize.toFloat() else 1f
        val boxes = ArrayList<DetectionBox>(n)
        for (i in 0 until n) {
            val base = i * row
            val score = data[base + 4]
            if (score < confThreshold) continue
            val classId = data[base + 5].toInt()
            val x1 = data[base] * coordScale
            val y1 = data[base + 1] * coordScale
            val x2 = data[base + 2] * coordScale
            val y2 = data[base + 3] * coordScale
            if (x2 > x1 && y2 > y1) {
                boxes.add(DetectionBox(x1, y1, x2, y2, classId, score))
            }
        }
        return ParseResult(
            boxes,
            needNms = false,
            note = "NMS已内含输出解析: shape=${shape.contentToString()}, " +
                "coordScale=$coordScale, 通过阈值=${boxes.size}"
        )
    }
}