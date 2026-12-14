package com.meaq.androiddetect.domain.inference

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtProvider
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.os.SystemClock
import java.io.Closeable
import java.nio.FloatBuffer

/** 模型探测结果（输入输出节点元信息 + 输出格式自动检测） */
data class OrtProbeInfo(
    val inputName: String,
    val outputNames: List<String>,
    val inputShape: LongArray,
    val outputShape: LongArray,
    val inputType: String,
    val outputType: String,
    /** 固定输入尺寸（0 表示动态输入） */
    val fixedInputSize: Int,
    val formatDetect: OutputParser.FormatDetectResult
)

/** 模型加载结果 */
data class OrtLoadResult(
    val engine: OnnxEngine,
    /** 会话创建（模型文件读取 + 初始化）耗时，毫秒 */
    val loadTimeMs: Double,
    val backend: String,
    /** XNNPACK 启用失败时的回退原因（成功为空） */
    val xnnpackFallbackReason: String
)

/**
 * ONNX Runtime 推理引擎封装。
 * - 默认尝试启用 XNNPACK EP（CPU/XNNPACK）：
 *   通过 OrtEnvironment.getAvailableProviders() 检查当前构建是否编译了 XNNPACK，
 *   通过 SessionOptions.addXnnpack() 注册到会话；任一失败即回退 CPU EP 并如实记录原因；
 * - 禁止将普通 CPU 后端伪装为 XNNPACK：backend 描述严格依据实际注册结果；
 * - OrtEnvironment 为进程级单例，仅 OrtSession 随引擎生命周期关闭；
 * - Result / OnnxTensor 均为 AutoCloseable，输出数据复制完成后立即释放，避免原生内存泄漏。
 */
class OnnxEngine private constructor(
    val modelPath: String,
    private val session: OrtSession,
    val inputName: String,
    val outputNames: List<String>,
    /** 主检测输出节点名（多输出模型自动选取 3 维检测头，忽略训练用特征图） */
    val mainOutputName: String,
    val inputShape: LongArray,
    val outputShape: LongArray,
    val inputType: String,
    val outputType: String,
    /** 实际生效的推理后端描述（"CPU/XNNPACK" / "CPU" 及回退原因） */
    val backend: String
) : Closeable {

    data class OutputTensor(val data: FloatArray, val shape: LongArray)

    /**
     * 纯前向推理：调用即计时（inference_ms 的精确边界 = session.run 耗时）。
     * 只请求主检测输出——多输出模型（如带 [1,65,80,80] 特征图头的导出）
     * 不再复制数百万个无用特征图数值，同时保证输出顺序与解析一致。
     * 返回的 Result 由调用方在输出数据复制完成后 close。
     */
    fun runRaw(tensor: OnnxTensor): OrtSession.Result =
        session.run(mapOf(inputName to tensor), setOf(mainOutputName))

    /** 从 Result 复制输出数据并立即释放原生资源 */
    fun readOutput(result: OrtSession.Result): OutputTensor {
        result.use { res ->
            val out = res.get(0) as? OnnxTensor
                ?: error("模型无输出张量（输出类型非 Tensor）")
            val buf = out.floatBuffer
            val data = FloatArray(buf.remaining())
            buf.get(data)
            return OutputTensor(data, out.info.shape)
        }
    }

    /** 创建输入张量（NCHW Float32） */
    fun createInputTensor(data: FloatArray, inputSize: Int): OnnxTensor =
        OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(data),
            longArrayOf(1L, 3L, inputSize.toLong(), inputSize.toLong())
        )

    override fun close() {
        runCatching { session.close() }
    }

    companion object {
        private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }

        fun ortEnvironment(): OrtEnvironment = env

        /** 运行时真实版本号（来自原生库，非硬编码） */
        fun runtimeVersion(): String =
            runCatching { env.version }.getOrDefault("未知")

        /** 当前 ONNX Runtime 构建编译包含的 Execution Provider 列表 */
        fun availableProviders(): List<String> = runCatching {
            OrtEnvironment.getAvailableProviders().map { it.name }
        }.getOrDefault(emptyList())

        /** XNNPACK EP 是否编译进当前构建 */
        fun isXnnpackAvailableInBuild(): Boolean =
            availableProviders().any { it == "XNNPACK" }

        /**
         * 从会话输出中选取主检测输出：
         * 优先 3 维（batch=1）输出中元素数最多者（检测头 [1,4+C,N]），
         * 忽略 4 维特征图（[1,65,H,W] 等训练用辅助输出）。
         * 无 3 维输出时回退第一个输出。
         */
        private fun findMainOutput(
            session: OrtSession
        ): Pair<String, TensorInfo> {
            val entries = session.outputInfo.entries
                .map { it.key to (it.value.info as? TensorInfo) }
                .filter { it.second != null }
            val candidates = entries.filter {
                it.second!!.shape.size == 3 && it.second!!.shape.firstOrNull() == 1L
            }
            val main = candidates.maxByOrNull {
                val s = it.second!!.shape
                s[1] * s[2]
            } ?: entries.first()
            return main.first to main.second!!
        }

        /** 探测模型元信息（创建临时会话后立即关闭，不保留资源） */
        fun probe(modelPath: String): Result<OrtProbeInfo> = runCatching {
            val so = OrtSession.SessionOptions()
            val tmp = so.use { env.createSession(modelPath, it) }
            try {
                val inputEntry = tmp.inputInfo.entries.first()
                val inTensor = inputEntry.value.info as TensorInfo
                val inShape = inTensor.shape
                val (mainOutName, outTensor) = findMainOutput(tmp)
                val fixed = if (inShape.size == 4 && inShape[2] > 0 && inShape[3] > 0) {
                    if (inShape[2] == inShape[3]) inShape[2].toInt() else 0
                } else 0
                val numOutputs = tmp.outputInfo.size
                val extraNote = if (numOutputs > 1) {
                    "检测到 $numOutputs 个输出节点，已自动选用主检测输出 " +
                        "'$mainOutName'（忽略 ${numOutputs - 1} 个特征图/辅助输出）"
                } else ""
                OrtProbeInfo(
                    inputName = inputEntry.key,
                    outputNames = tmp.outputInfo.keys.toList(),
                    inputShape = inShape,
                    outputShape = outTensor.shape,
                    inputType = inTensor.type.toString(),
                    outputType = outTensor.type.toString(),
                    fixedInputSize = fixed,
                    formatDetect = OutputParser.detectFormat(
                        outTensor.shape,
                        numOutputs,
                        extraNote
                    )
                )
            } finally {
                runCatching { tmp.close() }
            }
        }

        /**
         * 加载模型并创建推理会话。
         * @param threads CPU/XNNPACK 线程数
         * @param useXnnpack 尝试启用 XNNPACK EP
         */
        fun load(modelPath: String, threads: Int, useXnnpack: Boolean): Result<OrtLoadResult> =
            runCatching {
                val so = OrtSession.SessionOptions()
                var fallbackReason = ""
                var xnnpackRegistered = false
                if (useXnnpack) {
                    // 依据实际构建能力注册 XNNPACK，不盲目假定支持
                    if (!isXnnpackAvailableInBuild()) {
                        fallbackReason =
                            "当前 ONNX Runtime 构建未编译 XNNPACK EP（可用 EP: " +
                                "${availableProviders().joinToString()}）"
                    } else {
                        try {
                            so.addXnnpack(
                                mapOf("intra_op_num_threads" to threads.toString())
                            )
                            xnnpackRegistered = true
                        } catch (e: OrtException) {
                            fallbackReason = "XNNPACK 注册失败（${e.message}），已回退 CPU EP"
                        }
                    }
                }
                // CPU EP 线程配置（处理 XNNPACK 未覆盖的回退节点；避免线程过度分配）
                so.setIntraOpNumThreads(threads)
                so.setInterOpNumThreads(1)

                val t0 = SystemClock.elapsedRealtimeNanos()
                val session = so.use { env.createSession(modelPath, it) }
                val loadMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000.0

                val backend = when {
                    xnnpackRegistered -> "CPU/XNNPACK"
                    useXnnpack && fallbackReason.isNotBlank() -> "CPU（$fallbackReason）"
                    else -> "CPU"
                }

                val inputEntry = session.inputInfo.entries.first()
                val (mainOutName, mainOutTensor) = findMainOutput(session)
                OnnxEngine(
                    modelPath = modelPath,
                    session = session,
                    inputName = inputEntry.key,
                    outputNames = session.outputInfo.keys.toList(),
                    mainOutputName = mainOutName,
                    inputShape = (inputEntry.value.info as TensorInfo).shape,
                    outputShape = mainOutTensor.shape,
                    inputType = (inputEntry.value.info as TensorInfo).type.toString(),
                    outputType = mainOutTensor.type.toString(),
                    backend = backend
                ).let { engine ->
                    OrtLoadResult(
                        engine = engine,
                        loadTimeMs = loadMs,
                        backend = engine.backend,
                        xnnpackFallbackReason = fallbackReason
                    )
                }
            }
    }
}