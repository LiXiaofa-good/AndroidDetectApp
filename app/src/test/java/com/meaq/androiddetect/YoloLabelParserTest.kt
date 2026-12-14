package com.meaq.androiddetect

import com.meaq.androiddetect.domain.dataset.YoloLabelParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class YoloLabelParserTest {

    @Test
    fun `标准两行标签解析为像素坐标`() {
        val content = """
            0 0.531250 0.448437 0.126562 0.135938
            0 0.325000 0.678125 0.057812 0.068750
        """.trimIndent()
        val result = YoloLabelParser.parse(content, imageWidth = 640, imageHeight = 480)
        assertEquals(2, result.boxes.size)
        assertEquals(0, result.invalidLines.size)

        val b0 = result.boxes[0]
        // cx=0.53125*640=340, cy=0.448437*480≈215.25, w=0.126562*640≈81, h=0.135938*480≈65.25
        assertEquals(340f, (b0.x1 + b0.x2) / 2f, 0.5f)
        assertEquals(215.25f, (b0.y1 + b0.y2) / 2f, 0.5f)
        assertEquals(81f, b0.x2 - b0.x1, 0.5f)
        assertEquals(65.25f, b0.y2 - b0.y1, 1.5f)
        assertEquals(0, b0.classId)

        val b1 = result.boxes[1]
        assertEquals(1, b1.id)
        assertEquals(0, b1.classId)
    }

    @Test
    fun `空内容返回空列表`() {
        val result = YoloLabelParser.parse("", 640, 480)
        assertTrue(result.boxes.isEmpty())
        assertTrue(result.invalidLines.isEmpty())
    }

    @Test
    fun `空白行为空文件`() {
        assertTrue(YoloLabelParser.isEmpty("  \n  \n"))
        assertTrue(!YoloLabelParser.isEmpty("0 0.5 0.5 0.1 0.1\n"))
    }

    @Test
    fun `字段数不足判定非法`() {
        val result = YoloLabelParser.parse("0 0.5 0.5\n", 640, 480)
        assertEquals(0, result.boxes.size)
        assertEquals(1, result.invalidLines.size)
    }

    @Test
    fun `非数值字段判定非法`() {
        val result = YoloLabelParser.parse("0 abc 0.5 0.1 0.1\n", 640, 480)
        assertEquals(1, result.invalidLines.size)
    }

    @Test
    fun `非法classId判定非法`() {
        val result = YoloLabelParser.parse("-1 0.5 0.5 0.1 0.1\n", 640, 480)
        assertEquals(0, result.boxes.size)
        assertEquals(1, result.invalidLines.size)
    }

    @Test
    fun `轻微越界容差内可解析并裁剪`() {
        // cx=-0.01 在容差 -0.02 内
        val result = YoloLabelParser.parse("0 -0.01 0.5 0.1 0.1\n", 100, 100)
        assertEquals(1, result.boxes.size)
        // 裁剪到边界
        assertEquals(0f, result.boxes[0].x1, 1e-4f)
    }

    @Test
    fun `严重越界判定非法`() {
        val result = YoloLabelParser.parse("0 1.5 0.5 0.1 0.1\n", 640, 480)
        assertEquals(1, result.invalidLines.size)
    }

    @Test
    fun `负宽高判定非法`() {
        val result = YoloLabelParser.parse("0 0.5 0.5 -0.1 0.1\n", 640, 480)
        assertEquals(1, result.invalidLines.size)
    }

    @Test
    fun `非法行不阻止其他行解析`() {
        val content = "0 0.5 0.5 0.1 0.1\nbadline\n0 0.2 0.2 0.1 0.1\n"
        val result = YoloLabelParser.parse(content, 100, 100)
        assertEquals(2, result.boxes.size)
        assertEquals(1, result.invalidLines.size)
    }

    @Test
    fun `非法图像尺寸返回错误`() {
        val result = YoloLabelParser.parse("0 0.5 0.5 0.1 0.1\n", 0, 100)
        assertEquals(0, result.boxes.size)
        assertEquals(1, result.invalidLines.size)
    }
}