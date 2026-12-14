package com.meaq.androiddetect.domain.inference

import android.graphics.Bitmap
import android.os.SystemClock
import com.meaq.androiddetect.data.model.DetectionBox
import com.meaq.androiddetect.data.model.OutputFormat
import com.meaq.androiddetect.data.model.TimingRecord
import java.io.Closeable


/**
 * 完整检测管线（与 Ultralytics YOLO11 导出模型一致的预处理与后处理）：
 * 1. Letterbox 缩放（保持纵横比，RGB(114,114,114) 填充）；
 * 2. 归一化 0~1、NCHW、Float32；
 * 3. ONNX Runtime 前向推理；
 * 4. 输出解析（按模型输出格式）；
 * 5. 置信度过滤 + Class-aware NMS（对已含 NMS 的输出不重复执行）；
 * 6. 检测框坐标反向映射至原始图像并裁剪至边界。
 *
 * 计时边界（SystemClock.elapsedRealtimeNanos，纳秒原始记录，毫秒输出）：
 * - preprocessMs：Letterbox 开始 -> 输入张量构建完成；
 * - inferenceMs：session.run 调用开始 -> 返回（不含张量构建与输出复制）；
 * - postprocessMs：输出数据复制开始 -> 检测框生成完成（含输出复制、解析、NMS、坐标还原）；
 * - pipelineMs：预处理开始 -> 检测框生成完成（不含图片解码）；
 * - totalMs：decodeMs + pipelineMs（由调用者组装）。
 */
class Detector(
    private val engine: OnnxEngine,
    private val outputFormat: OutputFormat,
    private val numClasses: Int,
    private val params: DetectParams
) : Closeable {

    data class DetectParams(
        val inputSize: Int = 640,
        val confThreshold: Float = 0.25f,
        val nmsIouThreshold: Float = 0.45f,
        val maxDetections: Int = 300
    )

    data class DetectOutput(
        val boxes: List<DetectionBox>,
        val timing: TimingRecord,
        val parseNote: String
    )

    override fun close() = engine.close()

    /** 对已解码的原始位图执行检测（不含解码计时） */
    fun detect(src: Bitmap): DetectOutput {
        val inputSize = params.inputSize
        val t0 = SystemClock.elapsedRealtimeNanos()
        val lb = Letterbox.letterbox(src, inputSize)
        val t1: Long
        val t2: Long
        val output = try {
            val inputArray = Letterbox.toNchwFloatArray(lb.bitmap)
            engine.createInputTensor(inputArray, inputSize).use { tensor ->
                t1 = SystemClock.elapsedRealtimeNanos()
                val result = engine.runRaw(tensor)
                t2 = SystemClock.elapsedRealtimeNanos()
                engine.readOutput(result)
            }
        } finally {
            lb.bitmap.recycle()
        }
        val parsed = OutputParser.parse(
            data = output.data,
            shape = output.shape,
            format = outputFormat,
            numClasses = numClasses,
            confThreshold = params.confThreshold,
            inputSize = inputSize
        )
        val filtered = if (parsed.needNms) {
            Nms.nms(parsed.boxes, params.nmsIouThreshold, params.maxDetections)
        } else {
            parsed.boxes.sortedByDescending { it.confidence }.take(params.maxDetections)
        }
        // 坐标反向映射到原始图像并裁剪至边界
        val imageW = src.width
        val imageH = src.height
        val boxes = filtered.map { b ->
            val mapped = Letterbox.mapBoxToOriginal(
                b.x1, b.y1, b.x2, b.y2, lb, imageW, imageH
            )
            DetectionBox(
                x1 = mapped[0], y1 = mapped[1], x2 = mapped[2], y2 = mapped[3],
                classId = b.classId, confidence = b.confidence
            )
        }
        val t3 = SystemClock.elapsedRealtimeNanos()

        val nsToMs = 1_000_000.0
        val timing = TimingRecord(
            decodeMs = 0.0,
            preprocessMs = (t1 - t0) / nsToMs,
            inferenceMs = (t2 - t1) / nsToMs,
            postprocessMs = (t3 - t2) / nsToMs,
            pipelineMs = (t3 - t0) / nsToMs,
            totalMs = (t3 - t0) / nsToMs
        )
        return DetectOutput(boxes, timing, parsed.note)
    }

    /**
     * 预热推理：使用合成图片执行 warmup 次完整管线。
     * 预热记录不参与正式延迟统计。
     */
    suspend fun warmup(warmupCount: Int, beforeEach: suspend () -> Unit = {}) {
        if (warmupCount <= 0) return
        val fake = Bitmap.createBitmap(
            params.inputSize,
            params.inputSize,
            Bitmap.Config.ARGB_8888
        )
        fake.eraseColor(0x727272.toInt())
        try {
            repeat(warmupCount) { beforeEach(); detect(fake) }
        } finally {
            fake.recycle()
        }
    }

}