package com.meaq.androiddetect.domain.inference

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import kotlin.math.roundToInt

/**
 * 与 Ultralytics YOLO11 一致的 Letterbox 预处理：
 * 1. 保持纵横比缩放至最长边 = inputSize；
 * 2. 短边中心填充 RGB(114,114,114)；
 * 3. 保存缩放比例与填充量用于检测框坐标反向映射。
 */
object Letterbox {

    const val PAD_COLOR = 114

    data class Result(
        val bitmap: Bitmap,
        /** 缩放比例：原始坐标 -> 模型坐标 = 原始 * scale + pad */
        val scale: Float,
        /** 左侧填充量（模型坐标 -> 原始 x = (x - padX) / scale） */
        val padX: Float,
        /** 顶部填充量 */
        val padY: Float,
        /** 缩放后实际图像尺寸（不含填充） */
        val newWidth: Int,
        val newHeight: Int
    )

    fun letterbox(src: Bitmap, inputSize: Int): Result {
        val w = src.width
        val h = src.height
        require(w > 0 && h > 0) { "源图像尺寸非法: ${w}x$h" }
        val scale = minOf(
            inputSize.toFloat() / w,
            inputSize.toFloat() / h
        )
        // 与 Ultralytics 一致：round 而非 floor，避免累积取整偏差
        val newW = (w * scale).roundToInt().coerceIn(1, inputSize)
        val newH = (h * scale).roundToInt().coerceIn(1, inputSize)
        val padW = inputSize - newW
        val padH = inputSize - newH
        val padX = padW / 2f
        val padY = padH / 2f

        val out = Bitmap.createBitmap(inputSize, inputSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.rgb(PAD_COLOR, PAD_COLOR, PAD_COLOR))
        val scaled = Bitmap.createScaledBitmap(src, newW, newH, true)
        canvas.drawBitmap(scaled, padX, padY, Paint(Paint.FILTER_BITMAP_FLAG))
        if (scaled !== src) scaled.recycle()

        return Result(
            bitmap = out,
            scale = scale,
            padX = padX,
            padY = padY,
            newWidth = newW,
            newHeight = newH
        )
    }

    /** 模型坐标 -> 原始图像坐标，并裁剪至图像边界 */
    fun mapBoxToOriginal(
        x1: Float, y1: Float, x2: Float, y2: Float,
        letterbox: Result,
        imageWidth: Int,
        imageHeight: Int
    ): FloatArray {
        val ox1 = (x1 - letterbox.padX) / letterbox.scale
        val oy1 = (y1 - letterbox.padY) / letterbox.scale
        val ox2 = (x2 - letterbox.padX) / letterbox.scale
        val oy2 = (y2 - letterbox.padY) / letterbox.scale
        return floatArrayOf(
            ox1.coerceIn(0f, imageWidth.toFloat()),
            oy1.coerceIn(0f, imageHeight.toFloat()),
            ox2.coerceIn(0f, imageWidth.toFloat()),
            oy2.coerceIn(0f, imageHeight.toFloat())
        )
    }

    /**
     * Letterbox 后位图转 NCHW FloatArray（RGB 顺序、归一化 0~1、Float32）。
     */
    fun toNchwFloatArray(bitmap: Bitmap): FloatArray {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val plane = w * h
        val out = FloatArray(3 * plane)
        for (i in 0 until plane) {
            val p = pixels[i]
            out[i] = (p shr 16 and 0xFF) / 255f
            out[plane + i] = (p shr 8 and 0xFF) / 255f
            out[2 * plane + i] = (p and 0xFF) / 255f
        }
        return out
    }
}