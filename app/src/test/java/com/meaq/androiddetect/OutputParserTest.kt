package com.meaq.androiddetect

import com.meaq.androiddetect.data.model.OutputFormat
import com.meaq.androiddetect.domain.inference.OutputParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OutputParserTest {

    // ================= 格式自动检测 =================

    @Test
    fun `单类别raw输出1_5_8400自动识别`() {
        val r = OutputParser.detectFormat(longArrayOf(1, 5, 8400), numOutputNodes = 1)
        assertEquals(OutputFormat.RAW_YOLO, r.format)
        assertFalse(r.ambiguous)
        assertEquals(1, r.numClasses)
    }

    @Test
    fun `转置raw输出1_8400_5自动识别`() {
        val r = OutputParser.detectFormat(longArrayOf(1, 8400, 5), numOutputNodes = 1)
        assertEquals(OutputFormat.RAW_YOLO, r.format)
        assertEquals(1, r.numClasses)
    }

    @Test
    fun `疑似NMS输出1_N_6标记歧义`() {
        // N=100 < 1000，最后一维6 -> 疑似 NMS_DONE
        val r = OutputParser.detectFormat(longArrayOf(1, 100, 6), numOutputNodes = 1)
        assertEquals(OutputFormat.NMS_DONE, r.format)
        assertTrue(r.ambiguous)  // 提示用户确认
    }

    @Test
    fun `多输出节点时按主检测输出正常识别`() {
        // 多输出模型（主检测输出 + 特征图输出）已由调用方选定主输出，
        // 格式判断基于主输出形状正常进行（不再因节点数判歧义）
        val r = OutputParser.detectFormat(
            longArrayOf(1, 5, 8400), numOutputNodes = 4,
            extraNote = "检测到 4 个输出节点，已自动选用主检测输出 'output0'"
        )
        assertEquals(OutputFormat.RAW_YOLO, r.format)
        assertFalse(r.ambiguous)
        assertEquals(1, r.numClasses)
        assertTrue(r.hint.contains("主检测输出"))
    }

    @Test
    fun `异常形状无法识别`() {
        val r = OutputParser.detectFormat(longArrayOf(1, 300, 300), numOutputNodes = 1)
        assertEquals(OutputFormat.AUTO, r.format)
        assertTrue(r.ambiguous)
    }

    // ================= Raw YOLO 解析 =================

    @Test
    fun `解析标准单类别raw输出`() {
        // [1, 5, 3]：3个anchor，cx,cy,w,h,score
        val data = floatArrayOf(
            // 通道0: cx
            100f, 200f, 300f,
            // 通道1: cy
            100f, 200f, 300f,
            // 通道2: w
            50f, 50f, 50f,
            // 通道3: h
            50f, 50f, 50f,
            // 通道4: score
            0.9f, 0.3f, 0.8f
        )
        val result = OutputParser.parse(
            data, longArrayOf(1, 5, 3), OutputFormat.RAW_YOLO, 1,
            confThreshold = 0.5f, inputSize = 640
        )
        // score 0.9 和 0.8 通过 0.5 阈值，0.3 被过滤
        assertEquals(2, result.boxes.size)
        assertTrue(result.needNms)
        val b0 = result.boxes.first { it.confidence == 0.9f }
        assertEquals(75f, b0.x1, 1e-3f)   // 100 - 25
        assertEquals(125f, b0.x2, 1e-3f)
        assertEquals(0, b0.classId)
    }

    @Test
    fun `解析转置raw输出`() {
        // [1, 3, 5]：3个anchor，每行 cx,cy,w,h,score
        val data = floatArrayOf(
            100f, 100f, 50f, 50f, 0.9f,
            200f, 200f, 50f, 50f, 0.3f,
            300f, 300f, 50f, 50f, 0.8f
        )
        val result = OutputParser.parse(
            data, longArrayOf(1, 3, 5), OutputFormat.RAW_YOLO, 1,
            confThreshold = 0.5f, inputSize = 640
        )
        assertEquals(2, result.boxes.size)
        val b = result.boxes.first { it.confidence == 0.9f }
        assertEquals(75f, b.x1, 1e-3f)
    }

    @Test
    fun `多类别raw输出取最高分类别`() {
        // [1, 6, 2]：4几何 + 2类别
        val data = floatArrayOf(
            // cx
            100f, 100f,
            // cy
            100f, 100f,
            // w
            50f, 50f,
            // h
            50f, 50f,
            // cls0 score
            0.2f, 0.7f,
            // cls1 score
            0.9f, 0.1f
        )
        val result = OutputParser.parse(
            data, longArrayOf(1, 6, 2), OutputFormat.RAW_YOLO, 2,
            confThreshold = 0.5f, inputSize = 640
        )
        assertEquals(2, result.boxes.size)
        val b0 = result.boxes.first { it.confidence == 0.9f }
        assertEquals(1, b0.classId)  // anchor0 最高类别是 cls1 (0.9)
        val b1 = result.boxes.first { it.confidence == 0.7f }
        assertEquals(0, b1.classId)  // anchor1 最高类别是 cls0 (0.7)
    }

    @Test
    fun `归一化坐标自动乘以输入尺寸`() {
        // 所有几何值 <= 2.0 -> 判定归一化
        val data = floatArrayOf(
            0.5f, 0.5f,
            0.5f, 0.5f,
            0.1f, 0.1f,
            0.1f, 0.1f,
            0.9f, 0.9f
        )
        val result = OutputParser.parse(
            data, longArrayOf(1, 5, 2), OutputFormat.RAW_YOLO, 1,
            confThreshold = 0.5f, inputSize = 640
        )
        val b = result.boxes[0]
        // cx = 0.5*640 = 320, w = 0.1*640 = 64
        assertEquals(320f, (b.x1 + b.x2) / 2f, 1e-2f)
        assertEquals(64f, b.x2 - b.x1, 1e-2f)
    }

    @Test
    fun `带objectness输出分数相乘`() {
        // [1, 6, 1]：cx,cy,w,h,obj,cls
        val data = floatArrayOf(
            100f, 100f, 50f, 50f, 0.8f, 0.75f
        )
        // obj * cls = 0.8 * 0.75 = 0.6 >= 0.5
        val result = OutputParser.parse(
            data, longArrayOf(1, 6, 1), OutputFormat.RAW_YOLO_WITH_OBJECTNESS, 1,
            confThreshold = 0.5f, inputSize = 640
        )
        assertEquals(1, result.boxes.size)
        assertEquals(0.6f, result.boxes[0].confidence, 1e-5f)
    }

    // ================= NMS_DONE 解析 =================

    @Test
    fun `解析已含NMS输出且不再执行NMS`() {
        // [1, 2, 6]：x1,y1,x2,y2,score,class_id
        val data = floatArrayOf(
            10f, 10f, 20f, 20f, 0.9f, 0f,
            100f, 100f, 120f, 120f, 0.3f, 0f
        )
        val result = OutputParser.parse(
            data, longArrayOf(1, 2, 6), OutputFormat.NMS_DONE, 1,
            confThreshold = 0.5f, inputSize = 640
        )
        assertEquals(1, result.boxes.size)  // 0.3 被阈值过滤
        assertFalse(result.needNms)          // 不再执行 NMS
        val b = result.boxes[0]
        assertEquals(10f, b.x1, 1e-4f)
        assertEquals(20f, b.x2, 1e-4f)
        assertEquals(0.9f, b.confidence, 1e-5f)
    }

    @Test
    fun `非法宽度框被NMS_DONE解析忽略`() {
        val data = floatArrayOf(
            20f, 10f, 10f, 20f, 0.9f, 0f   // x2 < x1
        )
        val result = OutputParser.parse(
            data, longArrayOf(1, 1, 6), OutputFormat.NMS_DONE, 1,
            confThreshold = 0.5f, inputSize = 640
        )
        assertEquals(0, result.boxes.size)
    }

    @Test(expected = IllegalStateException::class)
    fun `AUTO格式未确定时解析报错`() {
        OutputParser.parse(
            FloatArray(15), longArrayOf(1, 5, 3), OutputFormat.AUTO, 1,
            confThreshold = 0.5f, inputSize = 640
        )
    }
}