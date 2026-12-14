package com.meaq.androiddetect.domain.benchmark

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import com.meaq.androiddetect.data.model.BenchmarkConfig
import com.meaq.androiddetect.data.model.DatasetImage
import com.meaq.androiddetect.data.model.DeviceInfo
import com.meaq.androiddetect.data.model.ImageOrder
import com.meaq.androiddetect.data.model.ModelInfo
import com.meaq.androiddetect.domain.inference.Detector
import com.meaq.androiddetect.domain.inference.ImageDecoder
import com.meaq.androiddetect.domain.inference.OnnxEngine
import com.meaq.androiddetect.domain.inference.OrtLoadResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.random.Random

/**
 * 批量测试引擎：
 * - 逐张读取处理，不一次性解码整个数据集；
 * - 每模型会话仅创建一次，预热 20 次（默认）不计入正式统计；
 * - 多轮重复（默认 3 轮），轮间交替模型顺序（A→B, B→A, A→B）；
 * - 两模型严禁并行推理（顺序执行，避免 CPU 竞争影响计时）；
 * - 计时使用 SystemClock.elapsedRealtimeNanos（纳秒原始记录，毫秒输出）；
 * - 纯性能模式下全部文件 IO 与 UI 操作位于计时区间之外；
 * - 支持暂停 / 继续 / 取消，取消时保留已完成的原始记录；
 * - 轮次粒度缓存写入（进程异常终止后已完成数据可恢复）。
 */
class BenchmarkEngine(private val context: Context) {

    private val _state = MutableStateFlow(BenchmarkProgress())
    val state: StateFlow<BenchmarkProgress> = _state

    private val pauseGate = MutableStateFlow(false)
    @Volatile private var cancelRequested = false
    @Volatile private var running = false

    fun prepare() {
        check(!running) { "已有实验正在运行" }
        cancelRequested = false
        pauseGate.value = false
        _state.value = BenchmarkProgress(phase = BenchmarkProgress.Phase.LOADING, message = "准备实验…")
    }

    fun phase(phase: BenchmarkProgress.Phase, message: String) {
        _state.value = _state.value.copy(phase = phase, message = message)
    }

    val isRunning: Boolean get() = running

    fun pause() { pauseGate.value = true; }

    fun resume() { pauseGate.value = false; }

    fun requestCancel() { cancelRequested = true; pauseGate.value = false; }

    fun thermalStatus(): String =
        if (Build.VERSION.SDK_INT >= 29) {
            runCatching {
                context.getSystemService(PowerManager::class.java)
                    ?.currentThermalStatus?.toString() ?: "未知"
            }.getOrDefault("未知")
        } else "API<29不支持"

    /**
     * 启动批量测试（挂起函数，由前台 Service / ViewModel 在 IO 调度器上调用）。
     */
    suspend fun start(
        experimentId: String,
        startedAt: Long,
        config: BenchmarkConfig,
        modelA: ModelInfo,
        modelB: ModelInfo?,
        images: List<DatasetImage>,
        deviceInfo: DeviceInfo
    ): BenchmarkExperiment {
        check(!running) { "已有实验正在运行" }
        var effectiveConfig = config.copy(
            inputSize = config.inputSize.coerceIn(32, 1280),
            threads = config.threads.coerceIn(1, 16),
            confThreshold = config.confThreshold.coerceIn(0.0, 1.0),
            nmsIouThreshold = config.nmsIouThreshold.coerceIn(0.0, 1.0),
            gtMatchIouThreshold = config.gtMatchIouThreshold.coerceIn(0.0, 1.0),
            maxDetections = config.maxDetections.coerceIn(1, 1000),
            warmupIterations = config.warmupIterations.coerceIn(0, 200),
            repeatRuns = config.repeatRuns.coerceIn(1, 10)
        )
        // 模型固定输入尺寸优先（与 ONNX 输入节点一致，否则推理形状不匹配失败）
        val modelsFixed = listOfNotNull(modelA, modelB)
            .map { it.fixedInputSize }
            .filter { it > 0 }
            .distinct()
        if (modelsFixed.size == 1 && modelsFixed[0] != effectiveConfig.inputSize) {
            effectiveConfig = effectiveConfig.copy(inputSize = modelsFixed[0])
        }
        val experiment = BenchmarkExperiment(
            experimentId = experimentId,
            config = effectiveConfig,
            deviceInfo = deviceInfo,
            modelA = modelA,
            modelB = modelB,
            images = images,
            startedAt = startedAt
        )

        // 图片顺序：文件名排序或固定种子打乱；每轮使用相同列表与顺序
        val orderedImages = when (effectiveConfig.imageOrder) {
            ImageOrder.FILENAME_ASC ->
                images.sortedBy { it.imageId.lowercase() }
            ImageOrder.RANDOM_SEED ->
                images.shuffled(Random(effectiveConfig.randomSeed))
        }
        val models = listOfNotNull(modelA, modelB)
        val totalFormal = orderedImages.size * effectiveConfig.repeatRuns * models.size

        running = true
        try {
            withContext(kotlinx.coroutines.Dispatchers.Default) {
                // ============ 1. 模型加载（两个模型均加载，顺序执行，不并发） ============
                val detectors = HashMap<Long, Pair<Detector, OrtLoadResult>>()
                try {
                    for (m in models) {
                        ensureActiveWithCancel()
                        _state.value = _state.value.copy(
                            phase = BenchmarkProgress.Phase.LOADING,
                            currentModel = m.displayName,
                            message = "加载模型 ${m.displayName} ..."
                        )
                        val loadResult = OnnxEngine.load(
                            m.localPath, effectiveConfig.threads, useXnnpack = true
                        ).getOrElse { e ->
                            experiment.errors.add(
                                ErrorEntry("MODEL_LOAD", m.id, m.displayName, "", e.message ?: e.toString(), System.currentTimeMillis())
                            )
                            throw e
                        }
                        val det = Detector(
                            engine = loadResult.engine,
                            outputFormat = m.outputFormat,
                            numClasses = m.numClassesHint,
                            params = Detector.DetectParams(
                                inputSize = effectiveConfig.inputSize,
                                confThreshold = effectiveConfig.confThreshold.toFloat(),
                                nmsIouThreshold = effectiveConfig.nmsIouThreshold.toFloat(),
                                maxDetections = effectiveConfig.maxDetections
                            )
                        )
                        detectors[m.id] = det to loadResult
                        if (m.id == modelA.id) {
                            experiment.loadTimeAMs = loadResult.loadTimeMs
                            experiment.backendA = loadResult.engine.backend
                        } else {
                            experiment.loadTimeBMs = loadResult.loadTimeMs
                            experiment.backendB = loadResult.engine.backend
                        }
                    }

                    // ============ 2. 预热（每模型会话初始化后执行，记录次数但不计入统计） ============
                    for (m in models) {
                        ensureActiveWithCancel()
                        val pair = detectors.getValue(m.id)
                        _state.value = _state.value.copy(
                            phase = BenchmarkProgress.Phase.WARMUP,
                            currentModel = m.displayName,
                            backend = pair.second.engine.backend,
                            message = "预热 ${effectiveConfig.warmupIterations} 次..."
                        )
                        pair.first.warmup(effectiveConfig.warmupIterations) {
                            ensureActiveWithCancel()
                            awaitIfPaused()
                        }
                        if (m.id == modelA.id) experiment.warmupADone = effectiveConfig.warmupIterations
                        else experiment.warmupBDone = effectiveConfig.warmupIterations
                    }

                    // ============ 3. 多轮正式推理 ============
                    var processed = 0
                    val runStartElapsed = SystemClock.elapsedRealtime()
                    for (run in 1..effectiveConfig.repeatRuns) {
                        // 轮内模型顺序：默认 A→B；开启交替时偶数轮 B→A
                        val runOrder: List<ModelInfo> = if (
                            effectiveConfig.alternateModelOrder && run % 2 == 0 && models.size == 2
                        ) {
                            models.reversed()
                        } else {
                            models
                        }
                        for ((position, m) in runOrder.withIndex()) {
                            if (position > 0) {
                                var remaining = effectiveConfig.interModelDelayMs
                                while (remaining > 0) {
                                    ensureActiveWithCancel()
                                    awaitIfPaused()
                                    val step = minOf(remaining, 200L)
                                    kotlinx.coroutines.delay(step)
                                    remaining -= step
                                }
                            }
                            val pair = detectors.getValue(m.id)
                            val detector = pair.first
                            _state.value = _state.value.copy(
                                phase = BenchmarkProgress.Phase.RUNNING,
                                currentModel = m.displayName,
                                backend = pair.second.engine.backend,
                                message = "", currentRun = run,
                                totalRuns = effectiveConfig.repeatRuns
                            )
                            for ((idx, image) in orderedImages.withIndex()) {
                                ensureActiveWithCancel()
                                awaitIfPaused()
                                processImage(
                                    experiment, detector, m, image, idx, run,
                                    effectiveConfig, processed, totalFormal, runStartElapsed
                                )
                                processed++
                            }
                        }
                        ensureActiveWithCancel()
                        if (run < effectiveConfig.repeatRuns) {
                            CacheWriter.save(context, experiment)
                            ensureActiveWithCancel()
                        }
                    }

                    experiment.status = if (experiment.records.any { it.success }) "COMPLETED" else "FAILED"
                } finally {
                    detectors.values.forEach { (d, _) -> runCatching { d.close() } }
                }
            }
        } catch (e: CancellationException) {
            experiment.status = "CANCELLED"
            coroutineContext.ensureActive()
        } catch (e: Exception) {
            experiment.status = "FAILED"
            experiment.errors.add(ErrorEntry("BENCHMARK", -1, "", "",
                e.message ?: e.toString(), System.currentTimeMillis()))
        } finally {
            running = false
            experiment.finishedAt = System.currentTimeMillis()
        }
        return experiment
    }

    /** 处理单张图片：decode 计时 -> detect -> 记录（IO 与统计均位于推理计时之外） */
    private suspend fun processImage(
        experiment: BenchmarkExperiment,
        detector: Detector,
        model: ModelInfo,
        image: DatasetImage,
        imageOrder: Int,
        runId: Int,
        config: BenchmarkConfig,
        processedBefore: Int,
        totalFormal: Int,
        runStartElapsed: Long
    ) {
        val t0 = SystemClock.elapsedRealtimeNanos()
        // 解码捕获 OOM（Error 不被 catch(Exception) 捕获；大图/低内存设备防闪退）
        val bitmap = runCatching {
            ImageDecoder.decode(context, Uri.parse(image.imageUri))
        }.recoverCatching { e ->
            if (e is OutOfMemoryError) {
                System.gc()
                ImageDecoder.decode(context, Uri.parse(image.imageUri))
            } else {
                throw e
            }
        }.getOrNull()
        val tDecode = SystemClock.elapsedRealtimeNanos()
        val decodeMs = (tDecode - t0) / 1_000_000.0

        val thermal = if (config.recordThermalStatus) thermalStatus() else ""

        if (bitmap == null) {
            experiment.records.add(
                ImageResult(
                    modelId = model.id,
                    modelName = model.displayName,
                    modelSha256 = model.sha256,
                    runId = runId,
                    imageId = image.imageId,
                    imageName = image.displayName,
                    imageOrder = imageOrder,
                    isWarmup = false,
                    timing = com.meaq.androiddetect.data.model.TimingRecord(),
                    detections = emptyList(),
                    success = false,
                    errorMessage = "图片解码失败",
                    timestamp = System.currentTimeMillis(),
                    thermalStatus = thermal
                )
            )
            experiment.errors.add(
                ErrorEntry(
                    "IMAGE_DECODE", model.id, model.displayName,
                    image.imageId, "图片解码失败: ${image.imageUri}",
                    System.currentTimeMillis()
                )
            )
            updateProgress(processedBefore + 1, totalFormal, runStartElapsed, image.displayName, experiment)
            return
        }

        val width = bitmap.width
        val height = bitmap.height
        val output = try {
            detector.detect(bitmap)
        } catch (e: Exception) {
            experiment.records.add(
                ImageResult(
                    modelId = model.id,
                    modelName = model.displayName,
                    modelSha256 = model.sha256,
                    runId = runId,
                    imageId = image.imageId,
                    imageName = image.displayName,
                    imageOrder = imageOrder,
                    isWarmup = false,
                    timing = com.meaq.androiddetect.data.model.TimingRecord(),
                    detections = emptyList(),
                    success = false,
                    errorMessage = "推理失败: ${e.message}",
                    timestamp = System.currentTimeMillis(),
                    thermalStatus = thermal,
                    imageWidth = width,
                    imageHeight = height
                )
            )
            experiment.errors.add(
                ErrorEntry(
                    "INFERENCE", model.id, model.displayName,
                    image.imageId, "推理失败: ${e.message}", System.currentTimeMillis()
                )
            )
            bitmap.recycle()
            updateProgress(processedBefore + 1, totalFormal, runStartElapsed, image.displayName, experiment)
            return
        }

        // 释放解码位图（推理完成后不再需要；失败路径已在上方 recycle）
        bitmap.recycle()
        val timing = output.timing.copy(
            decodeMs = decodeMs,
            totalMs = decodeMs + output.timing.pipelineMs
        )
        experiment.records.add(
            ImageResult(
                modelId = model.id,
                modelName = model.displayName,
                modelSha256 = model.sha256,
                runId = runId,
                imageId = image.imageId,
                imageName = image.displayName,
                imageOrder = imageOrder,
                isWarmup = false,
                timing = timing,
                detections = output.boxes,
                success = true,
                errorMessage = "",
                timestamp = System.currentTimeMillis(),
                thermalStatus = thermal,
                imageWidth = width,
                imageHeight = height
            )
        )
        updateProgress(processedBefore + 1, totalFormal, runStartElapsed, image.displayName, experiment)
    }

    private fun updateProgress(
        processed: Int,
        total: Int,
        runStartElapsed: Long,
        imageName: String,
        experiment: BenchmarkExperiment
    ) {
        val elapsed = SystemClock.elapsedRealtime() - runStartElapsed
        val eta = if (processed > 0) (elapsed.toDouble() / processed * (total - processed)).toLong() else -1L
        // 当前模型的实时平均纯推理延迟（仅成功且非预热记录）
        val recentInference = experiment.records.asReversed().asSequence()
            .filter { it.success && !it.isWarmup && it.modelName == _state.value.currentModel }
            .take(50).toList()
        val mean = if (recentInference.isNotEmpty()) {
            recentInference.map { it.timing.inferenceMs }.average()
        } else 0.0
        _state.value = _state.value.copy(
            currentImage = imageName,
            processedCount = processed,
            totalCount = total,
            elapsedMs = elapsed,
            etaMs = eta,
            currentMeanInferenceMs = mean,
            currentFps = if (mean > 0) 1000.0 / mean else 0.0,
            failedCount = _state.value.failedCount + if (experiment.records.last().success) 0 else 1
        )
    }

    private suspend fun awaitIfPaused() {
        if (pauseGate.value) {
            _state.value = _state.value.copy(message = "已暂停")
            pauseGate.first { !it }
            ensureActiveWithCancel()
            _state.value = _state.value.copy(message = "")
        }
    }

    private suspend fun ensureActiveWithCancel() {
        if (cancelRequested) {
            throw CancellationException("用户取消实验")
        }
        // 透传协程取消
        coroutineContext.ensureActive()
    }
}