package com.meaq.androiddetect.domain.export

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import com.meaq.androiddetect.data.model.GtBox
import com.meaq.androiddetect.data.model.MatchedDetection
import com.meaq.androiddetect.data.model.MatchStatus

/**
 * 检测结果可视化绘制（论文插图规格）：
 * - Ground Truth：蓝色实线框
 * - True Positive：绿色实线框（含类别与置信度标签）
 * - False Positive：红色实线框
 * - False Negative：橙色虚线框（未匹配的真实标注）
 * 支持线宽 / 字号 / 显示开关调整；基于原始分辨率位图绘制，导出 PNG 不缩放。
 */
object DetectionDrawer {

    /** 检测框颜色规范 */
    val COLOR_GT = Color.rgb(21, 101, 192)      // 蓝 #1565C0
    val COLOR_TP = Color.rgb(46, 125, 50)       // 绿 #2E7D32
    val COLOR_FP = Color.rgb(198, 40, 40)       // 红 #C62828
    val COLOR_FN = Color.rgb(239, 108, 0)       // 橙 #EF6C00
    val LABEL_BG_ALPHA = 176

    data class Style(
        val lineWidthPx: Float = 3f,
        val textSizePx: Float = 26f,
        /** 用户档位缩放：细 0.7 / 中 1.0 / 粗 1.6（默认"粗"，论文截图场景优先） */
        val sizeScale: Float = 1.6f,
        val showClassName: Boolean = true,
        val showConfidence: Boolean = true,
        val showBoxes: Boolean = true,
        val showCounts: Boolean = true,
        val classNameMap: Map<Int, String> = mapOf(0 to "apple")
    ) {
        /**
         * 按图像尺寸自适应换算实际绘制参数：
         * 基准为图像短边 / 500（3060px 原始分辨率导出时线宽与字号等比放大，
         * 保证缩放后截图中框与标签清晰可辨，审稿人可见）。
         */
        fun effective(imageWidth: Int, imageHeight: Int): Style {
            val base = minOf(imageWidth, imageHeight).coerceAtLeast(1)
            val ratio = base / 500f
            val lw = (lineWidthPx * sizeScale * ratio).coerceAtLeast(lineWidthPx * sizeScale)
            val ts = (textSizePx * sizeScale * ratio).coerceAtLeast(textSizePx * sizeScale)
            return copy(lineWidthPx = lw, textSizePx = ts)
        }
    }

    private fun boxPaint(color: Int, width: Float, dashed: Boolean = false): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            this.style = Paint.Style.STROKE
            this.strokeWidth = width
            if (dashed) {
                pathEffect = DashPathEffect(floatArrayOf(width * 4, width * 2.5f), 0f)
            }
        }

    /** 检测框双层绘制：黑色描边底层（2.2 倍宽）+ 彩色框面层，任何背景上都清晰可辨 */
    private fun drawBox(
        canvas: Canvas,
        x1: Float, y1: Float, x2: Float, y2: Float,
        color: Int, lineWidth: Float, dashed: Boolean = false
    ) {
        if (dashed) {
            // 虚线框直接用彩色加宽（黑色底层会破坏虚线视觉）
            val w = (lineWidth * 1.35f)
            canvas.drawRect(x1, y1, x2, y2, boxPaint(Color.BLACK, w, dashed = false))
            canvas.drawRect(x1, y1, x2, y2, boxPaint(color, lineWidth, dashed = true))
        } else {
            canvas.drawRect(x1, y1, x2, y2, boxPaint(Color.BLACK, lineWidth * 2.2f))
            canvas.drawRect(x1, y1, x2, y2, boxPaint(color, lineWidth))
        }
    }

    private fun textPaint(size: Float): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        this.textSize = size
        isFakeBoldText = true
    }

    /** 标签文字：黑色描边底层 + 白字面层（亮/暗背景均清晰） */
    private fun drawLabel(
        canvas: Canvas,
        textPaint: Paint,
        label: String,
        x: Float,
        y: Float,
        accentColor: Int
    ) {
        val textSize = textPaint.textSize
        val baseline = (y - textSize * 0.25f).coerceAtLeast(textSize)
        val textWidth = textPaint.measureText(label)
        val bg = Paint().apply {
            color = accentColor
            alpha = LABEL_BG_ALPHA
        }
        canvas.drawRect(
            x, baseline - textSize, x + textWidth + textSize * 0.3f, baseline + textSize * 0.25f, bg
        )
        // 黑色描边底层（提高文字与彩色标签底的对比度）
        val stroke = Paint(textPaint).apply {
            style = Paint.Style.STROKE
            strokeWidth = textSize / 8f
            color = Color.BLACK
        }
        canvas.drawText(label, x + textSize * 0.15f, baseline, stroke)
        canvas.drawText(label, x + textSize * 0.15f, baseline, textPaint)
    }

    /** 绘制 Ground Truth 标注图（蓝色框） */
    fun drawGt(src: Bitmap, gtBoxes: List<GtBox>, style: Style): Bitmap {
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(out)
        val s = style.effective(src.width, src.height)
        val text = textPaint(s.textSizePx)
        gtBoxes.forEach { gt ->
            if (s.showBoxes) {
                drawBox(canvas, gt.x1, gt.y1, gt.x2, gt.y2, COLOR_GT, s.lineWidthPx)
            }
            if (s.showClassName) {
                drawLabel(canvas, text, className(s, gt.classId), gt.x1, gt.y1, COLOR_GT)
            }
        }
        if (s.showCounts) {
            drawBadge(canvas, "GT: ${gtBoxes.size}", s.textSizePx)
        }
        return out
    }

    /**
     * 绘制预测结果图：
     * TP/FP 绘制对应预测框；FN 绘制未匹配的真实标注框（橙色虚线）。
     */
    fun drawPredictions(
        src: Bitmap,
        matched: List<MatchedDetection>,
        unmatchedGt: List<GtBox>,
        style: Style,
        title: String = ""
    ): Bitmap {
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(out)
        val s = style.effective(src.width, src.height)
        val text = textPaint(s.textSizePx)

        matched.forEach { m ->
            val b = m.box
            if (s.showBoxes) {
                val color = when (m.status) {
                    MatchStatus.TP -> COLOR_TP
                    MatchStatus.FP -> COLOR_FP
                    MatchStatus.UNASSESSED -> Color.CYAN
                }
                drawBox(canvas, b.x1, b.y1, b.x2, b.y2, color, s.lineWidthPx)
            }
            if (s.showClassName || s.showConfidence) {
                var label = className(s, b.classId)
                if (s.showConfidence) {
                    label = if (label.isEmpty()) "%.2f".format(b.confidence)
                    else "$label %.2f".format(b.confidence)
                }
                val color = when (m.status) {
                    MatchStatus.TP -> COLOR_TP
                    MatchStatus.FP -> COLOR_FP
                    MatchStatus.UNASSESSED -> Color.CYAN
                }
                drawLabel(canvas, text, label, b.x1, b.y1, color)
            }
        }
        // FN：未匹配的真实标注（橙色虚线）
        unmatchedGt.forEach { gt ->
            if (s.showBoxes) {
                drawBox(canvas, gt.x1, gt.y1, gt.x2, gt.y2, COLOR_FN, s.lineWidthPx, dashed = true)
            }
            drawLabel(canvas, text, "FN", gt.x1, gt.y1, COLOR_FN)
        }
        if (s.showCounts) {
            val tp = matched.count { it.status == MatchStatus.TP }
            val fp = matched.size - tp
            drawBadge(
                canvas,
                if (matched.any { it.status == MatchStatus.UNASSESSED }) "$title Det:${matched.size}" else "$title Det:${matched.size} TP:$tp FP:$fp FN:${unmatchedGt.size}",
                s.textSizePx
            )
        }
        return out
    }

    /** 双模型对比图：左右并排（等高拼接） */
    fun drawComparison(
        src: Bitmap,
        matchedA: List<MatchedDetection>,
        unmatchedGtA: List<GtBox>,
        matchedB: List<MatchedDetection>,
        unmatchedGtB: List<GtBox>,
        style: Style,
        labelA: String,
        labelB: String
    ): Bitmap {
        val s = style.effective(src.width, src.height)
        val imgA = drawPredictions(src, matchedA, unmatchedGtA, style.copy(showCounts = false), labelA)
        val imgB = drawPredictions(src, matchedB, unmatchedGtB, style.copy(showCounts = false), labelB)
        val h = maxOf(imgA.height, imgB.height)
        val w = imgA.width + imgB.width
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(imgA, 0f, 0f, null)
        canvas.drawBitmap(imgB, imgA.width.toFloat(), 0f, null)
        // 中缝分割线
        canvas.drawLine(
            imgA.width.toFloat(), 0f, imgA.width.toFloat(), h.toFloat(),
            boxPaint(Color.DKGRAY, s.lineWidthPx)
        )
        val text = textPaint(s.textSizePx * 1.4f)
        canvas.drawText(labelA, 16f, s.textSizePx * 1.8f, text)
        canvas.drawText(labelB, imgA.width + 16f, s.textSizePx * 1.8f, text)
        if (imgA !== src) imgA.recycle()
        if (imgB !== src) imgB.recycle()
        return out
    }

    private fun className(style: Style, classId: Int): String =
        style.classNameMap[classId] ?: "cls$classId"


    private fun drawBadge(canvas: Canvas, text: String, textSizePx: Float) {
        val paint = textPaint(textSizePx * 0.9f)
        paint.setShadowLayer(4f, 0f, 0f, Color.BLACK)
        canvas.drawText(text, 16f, canvas.height - 24f, paint)
        paint.clearShadowLayer()
    }
}