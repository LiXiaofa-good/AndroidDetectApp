package com.meaq.androiddetect.ui

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.meaq.androiddetect.AppContainer
import com.meaq.androiddetect.AndroidDetectApp
import com.meaq.androiddetect.data.db.ExperimentEntity
import com.meaq.androiddetect.data.model.BenchmarkConfig
import com.meaq.androiddetect.data.model.DatasetCheckResult
import com.meaq.androiddetect.data.model.DeviceInfo
import com.meaq.androiddetect.data.model.DetectionBox
import com.meaq.androiddetect.data.model.GtBox
import com.meaq.androiddetect.data.model.ImageEvalStats
import com.meaq.androiddetect.data.model.LabelStatus
import com.meaq.androiddetect.data.model.MatchedDetection
import com.meaq.androiddetect.data.model.ModelInfo
import com.meaq.androiddetect.data.model.ModelStatus
import com.meaq.androiddetect.data.model.OutputFormat
import com.meaq.androiddetect.data.model.SingleDetectResult
import com.meaq.androiddetect.data.model.TimingRecord
import com.meaq.androiddetect.domain.benchmark.BenchmarkEngine
import com.meaq.androiddetect.domain.benchmark.BenchmarkProgress
import com.meaq.androiddetect.domain.dataset.DatasetScanner
import com.meaq.androiddetect.domain.eval.GtMatcher
import com.meaq.androiddetect.domain.export.DataExporter
import com.meaq.androiddetect.domain.export.HistoryExporter
import com.meaq.androiddetect.domain.benchmark.CacheWriter
import com.meaq.androiddetect.domain.benchmark.BenchmarkProgress.Phase
import com.meaq.androiddetect.data.model.MatchStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import com.meaq.androiddetect.domain.export.DetectionDrawer
import com.meaq.androiddetect.domain.export.ReportBuilder
import com.meaq.androiddetect.domain.inference.Detector
import com.meaq.androiddetect.domain.inference.ImageDecoder
import com.meaq.androiddetect.domain.inference.OnnxEngine
import com.meaq.androiddetect.domain.inference.OrtLoadResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 全局状态 ViewModel：模型管理 / 数据集 / 配置 / 单图检测 / 批量评测 / 实验历史。
 * 所有推理在后台线程执行，UI 状态通过 StateFlow 分发。
 */
class AppViewModel(application: Application) : AndroidViewModel(application) {

    private val container: AppContainer = (application as AndroidDetectApp).appContainer
    private val appContext: Context = application.applicationContext

    val settings = container.settings
    val modelRepo = container.modelRepository
    val datasetRepo = container.datasetRepository
    val benchmarkEngine = container.benchmarkEngine

    // ---------------- 模型 ----------------
    val models: StateFlow<List<ModelInfo>> = container.modelRepository.modelsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _modelAId = MutableStateFlow(-1L)
    val modelAId: StateFlow<Long> = _modelAId

    private val _modelBId = MutableStateFlow(-1L)
    val modelBId: StateFlow<Long> = _modelBId

    val modelA: ModelInfo?
        get() = models.value.firstOrNull { it.id == _modelAId.value }
    val modelB: ModelInfo?
        get() = models.value.firstOrNull { it.id == _modelBId.value }

    // ---------------- 数据集 ----------------
    private val _datasetCheck = MutableStateFlow<DatasetCheckResult?>(null)
    val datasetCheck: StateFlow<DatasetCheckResult?> = _datasetCheck

    private val _datasetScanning = MutableStateFlow(false)
    val datasetScanning: StateFlow<Boolean> = _datasetScanning

    private val _datasetMessage = MutableStateFlow("")
    val datasetMessage: StateFlow<String> = _datasetMessage

    val datasetScanner = DatasetScanner(appContext)

    // ---------------- 配置 ----------------
    val config: StateFlow<BenchmarkConfig> = container.settings.configFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, BenchmarkConfig())

    // ---------------- 设备信息 ----------------
    private val _deviceInfo = MutableStateFlow(collectDeviceInfo())
    val deviceInfo: StateFlow<DeviceInfo> = _deviceInfo

    // ---------------- 单图检测 ----------------
    data class SingleDetectUiState(
        val busy: Boolean = false,
        val imageUri: String = "",
        val imageId: String = "",
        val fromDataset: Boolean = false,
        val bitmap: Bitmap? = null,
        val gtBoxes: List<GtBox> = emptyList(),
        val hasGroundTruth: Boolean = false,
        val resultA: SingleDetectResult? = null,
        val resultB: SingleDetectResult? = null,
        val error: String = "",
        /** 可视化线宽档位：0.7 细 / 1.0 中 / 1.6 粗（论文截图默认粗） */
        val lineWidthScale: Float = 1.6f
    )

    private val _singleDetect = MutableStateFlow(SingleDetectUiState())
    val singleDetect: StateFlow<SingleDetectUiState> = _singleDetect

    /** 设置可视化线宽档位（细/中/粗） */
    fun setLineWidthScale(scale: Float) {
        _singleDetect.value = _singleDetect.value.copy(lineWidthScale = scale)
    }

    // ---------------- 批量评测 ----------------
    val benchmarkState: StateFlow<BenchmarkProgress> = benchmarkEngine.state

    private val _benchmarkMessage = MutableStateFlow("")
    val benchmarkMessage: StateFlow<String> = _benchmarkMessage

    // ---------------- 实验历史 ----------------
    val experiments: StateFlow<List<ExperimentEntity>> =
        container.database.experimentDao().observeAll()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // ---------------- 通用消息 ----------------
    private val _toast = MutableStateFlow("")
    val toast: StateFlow<String> = _toast

    fun showToast(msg: String) {
        _toast.value = msg
    }

    fun clearToast() {
        if (_toast.value.isNotEmpty()) _toast.value = ""
    }

    init {
        // 恢复上一次的模型选择与数据集
        viewModelScope.launch {
            container.settings.modelAIdFlow.collect { _modelAId.value = it }
        }
        viewModelScope.launch {
            container.settings.modelBIdFlow.collect { _modelBId.value = it }
        }
        viewModelScope.launch {
            container.database.experimentDao().markInterrupted()
        }
        scanDataset { datasetRepo.restoreFromSettings() }
    }

    // ================= 模型管理 =================

    /** 导入模型：SAF 复制 + SHA-256 + ONNX 节点探测 + 输出格式自动检测（全部在后台线程） */
    fun importModel(uri: Uri) {
        if (batchBusy.value) { showToast("请等待批量测试结束"); return }
        viewModelScope.launch(Dispatchers.Default) {
            _toast.value = "正在导入模型..."
            val importResult = modelRepo.importModel(uri, displayName = null)
            importResult.fold(
                onSuccess = { info ->
                    // ONNX 元信息探测
                    val probe = OnnxEngine.probe(info.localPath)
                    probe.fold(
                        onSuccess = { p ->
                            val detected = p.formatDetect
                            val updated = info.copy(
                                inputNodeName = p.inputName,
                                outputNodeName = p.outputNames.firstOrNull() ?: "",
                                inputShape = p.inputShape.contentToString(),
                                outputShape = p.outputShape.contentToString(),
                                inputType = p.inputType,
                                outputType = p.outputType,
                                outputFormat = if (detected.ambiguous) {
                                    OutputFormat.AUTO
                                } else detected.format,
                                outputFormatHint = detected.hint,
                                fixedInputSize = p.fixedInputSize,
                                numClassesHint = detected.numClasses
                            )
                            modelRepo.updateModelMeta(updated)
                            _toast.value = buildString {
                                append("模型已导入：${info.displayName}")
                                if (detected.ambiguous) append("；注意：${detected.hint}")
                            }
                        },
                        onFailure = { e ->
                            _toast.value = "模型导入成功但探测失败：${e.message}。请检查是否为有效 ONNX 文件"
                        }
                    )
                },
                onFailure = { e ->
                    _toast.value = "模型导入失败：${e.message}"
                }
            )
        }
    }

    fun deleteModel(id: Long) {
        if (batchBusy.value || singleDetect.value.busy) { showToast("请等待当前检测结束"); return }
        viewModelScope.launch {
            if (modelRepo.deleteModel(id)) {
                if (_modelAId.value == id) settings.setModelA(-1L, "")
                if (_modelBId.value == id) settings.setModelB(-1L, "")
                if (_modelAId.value == id) _modelAId.value = -1L
                if (_modelBId.value == id) _modelBId.value = -1L
                _toast.value = "模型已删除"
            } else {
                _toast.value = "模型删除失败"
            }
        }
    }

    fun renameModel(id: Long, name: String) {
        viewModelScope.launch { modelRepo.rename(id, name) }
    }

    fun setModelA(id: Long) {
        viewModelScope.launch {
            val m = modelRepo.getModel(id) ?: return@launch
            settings.setModelA(id, m.displayName)
            _modelAId.value = id
        }
    }

    fun setModelB(id: Long) {
        viewModelScope.launch {
            val m = modelRepo.getModel(id) ?: return@launch
            settings.setModelB(id, m.displayName)
            _modelBId.value = id
        }
    }

    fun swapModels() {
        viewModelScope.launch { settings.swapModels() }
    }

    fun clearModelB() {
        viewModelScope.launch { settings.setModelB(-1L, "") }
    }

    fun setModelOutputFormat(id: Long, format: OutputFormat) {
        viewModelScope.launch {
            val m = modelRepo.getModel(id) ?: return@launch
            modelRepo.setOutputFormat(
                id, format,
                hint = "用户手动指定：${format.name}", numClasses = m.numClassesHint
            )
            _toast.value = "已设置输出解析方式：${format.name}"
        }
    }

    /** 模型兼容性测试：加载 + 单次预热推理 + 卸载 */
    fun testModelCompatibility(id: Long) {
        if (batchBusy.value) { showToast("请等待批量测试结束"); return }
        viewModelScope.launch(Dispatchers.Default) {
            val m = modelRepo.getModel(id) ?: return@launch
            modelRepo.updateLoadState(id, ModelStatus.LOADING, "", 0, 0.0, "")
            val result = OnnxEngine.load(m.localPath, config.value.threads, useXnnpack = true)
            result.fold(
                onSuccess = { load: OrtLoadResult ->
                    val det = Detector(
                        engine = load.engine,
                        outputFormat = m.outputFormat,
                        numClasses = m.numClassesHint,
                        params = Detector.DetectParams(inputSize = m.fixedInputSize.takeIf { it > 0 } ?: config.value.inputSize)
                    )
                    runCatching { det.warmup(1) }
                        .onSuccess {
                            modelRepo.updateLoadState(
                                id, ModelStatus.LOADED, load.backend, config.value.threads,
                                load.loadTimeMs, ""
                            )
                            _toast.value = "兼容性测试通过：${load.backend}，加载 ${"%.1f".format(load.loadTimeMs)} ms"
                        }
                        .onFailure { e ->
                            modelRepo.updateLoadState(
                                id, ModelStatus.ERROR, load.backend, config.value.threads,
                                load.loadTimeMs, "预热推理失败: ${e.message}"
                            )
                            _toast.value = "推理失败：${e.message}"
                        }
                    det.close()
                },
                onFailure = { e ->
                    modelRepo.updateLoadState(
                        id, ModelStatus.ERROR, "CPU", config.value.threads, 0.0, e.message ?: ""
                    )
                    _toast.value = "模型加载失败：${e.message}"
                }
            )
        }
    }

    // ================= 数据集 =================

    /** 模式一：选择数据集根目录（自动识别 images/test 与 labels/test） */
    fun selectDatasetRoot(uri: Uri) = scanDataset {
        datasetRepo.setDatasetRoot(uri).getOrThrow()
        true
    }

    fun selectSeparateDirs(imagesUri: Uri, labelsUri: Uri) = scanDataset {
        datasetRepo.setSeparateDirs(imagesUri, labelsUri).getOrThrow()
        true
    }

    fun rescanDataset() = scanDataset { true }

    private fun scanDataset(select: suspend () -> Boolean) {
        if (_datasetScanning.value || benchmarkEngine.isRunning) { showToast("请等待当前扫描或测试结束"); return }
        _datasetScanning.value = true
        _datasetMessage.value = "正在扫描图片和标签…"
        _datasetCheck.value = null
        viewModelScope.launch {
            try {
                if (!select()) {
                    _datasetMessage.value = "请选择测试图片或数据集目录"
                    return@launch
                }
                val result = datasetRepo.scan().getOrThrow()
                _datasetCheck.value = result
                _datasetMessage.value = when {
                    result.images.isEmpty() -> "没有找到图片，请检查目录和读取权限"
                    result.matchedCount + result.emptyLabelCount == 0 -> "未找到可用标签，可测速度。精度评估请重新选择标签目录。"
                    else -> "扫描完成"
                }
            } catch (e: Exception) {
                _datasetMessage.value = "扫描失败：${e.message}，请重新选择目录"
                _toast.value = _datasetMessage.value
            } finally {
                _datasetScanning.value = false
            }
        }
    }

    // ================= 配置 =================

    /** 配置合法性收敛：非法参数 clamp 到安全范围，防止极端值在推理/绘制中触发异常 */
    private fun BenchmarkConfig.sanitized(): BenchmarkConfig = copy(
        inputSize = inputSize.coerceIn(32, 1280),
        threads = threads.coerceIn(1, 16),
        confThreshold = confThreshold.coerceIn(0.0, 1.0),
        nmsIouThreshold = nmsIouThreshold.coerceIn(0.0, 1.0),
        gtMatchIouThreshold = gtMatchIouThreshold.coerceIn(0.0, 1.0),
        maxDetections = maxDetections.coerceIn(1, 1000),
        warmupIterations = warmupIterations.coerceIn(0, 200),
        repeatRuns = repeatRuns.coerceIn(1, 10),
        interModelDelayMs = interModelDelayMs.coerceIn(0L, 600_000L)
    )

    private var pendingConfig: BenchmarkConfig? = null

    fun saveConfig(newConfig: BenchmarkConfig) {
        val safe = newConfig.sanitized()
        pendingConfig = safe
        viewModelScope.launch {
            try {
                settings.saveConfig(safe)
            } catch (e: Exception) {
                if (pendingConfig === safe) pendingConfig = null
                showToast("配置保存失败：${e.message}")
            }
        }
    }

    // ================= 单图检测 =================

    /** 设置待检测图片（来自数据集或 SAF 任意图片） */
    fun setDetectImage(uri: Uri, imageId: String, fromDataset: Boolean) {
        if (_singleDetect.value.busy) return
        _singleDetect.value = SingleDetectUiState(busy = true, lineWidthScale = _singleDetect.value.lineWidthScale)
        viewModelScope.launch(Dispatchers.IO) {
            val bitmap = runCatching { ImageDecoder.decode(appContext, uri) }.getOrNull()
            var gt: List<GtBox> = emptyList()
            var hasGt = false
            // 从数据集选择时自动查找标签；从外部选择时尝试在已配置标签目录中查找同名标签
            val image = _datasetCheck.value?.images?.firstOrNull { it.imageId == imageId }
            if (bitmap != null) {
                if (image?.labelUri != null && image.labelStatus in listOf(LabelStatus.MATCHED, LabelStatus.EMPTY)) {
                    val (boxes, invalid) = datasetScanner.loadGtBoxes(
                        image, bitmap.width, bitmap.height
                    )
                    gt = boxes
                    hasGt = invalid.isEmpty()
                } else if (!fromDataset) {
                    val content = runCatching {
                        datasetRepo.findLabelForExternalImage(uri)?.let { label ->
                            appContext.contentResolver.openInputStream(label.uri)?.bufferedReader()?.use { it.readText() }
                        }
                    }.getOrNull()
                    if (content != null) {
                        val parsed = com.meaq.androiddetect.domain.dataset.YoloLabelParser
                            .parse(content.removePrefix("\uFEFF"), bitmap.width, bitmap.height)
                        hasGt = parsed.invalidLines.isEmpty()
                        if (hasGt) gt = parsed.boxes
                    }
                }
            }
            _singleDetect.value = SingleDetectUiState(
                imageUri = uri.toString(),
                imageId = imageId,
                fromDataset = fromDataset,
                bitmap = bitmap,
                gtBoxes = gt,
                hasGroundTruth = hasGt,
                lineWidthScale = _singleDetect.value.lineWidthScale,
                error = if (bitmap == null) "图片读取失败，请重新选择" else ""
            )
        }
    }

    /**
     * 执行单图检测（模式：仅A / 仅B / A与B对比）。
     * 双模型顺序执行（避免 CPU 资源竞争影响时间统计），使用同一张图、相同输入分辨率与阈值。
     */
    fun runSingleDetect(useA: Boolean, useB: Boolean) {
        val st = _singleDetect.value
        val bitmap = st.bitmap ?: run {
            _singleDetect.value = st.copy(error = "未选择图片")
            return
        }
        if (st.busy || batchBusy.value || exporting.value) {
            showToast("请等待当前推理结束")
            return
        }
        val mA = modelA.takeIf { useA }
        val mB = modelB.takeIf { useB }
        if ((useA && mA == null) || (useB && mB == null)) {
            _singleDetect.value = st.copy(error = "请先选择对应模型")
            return
        }
        _singleDetect.value = st.copy(busy = true, error = "", resultA = null, resultB = null)
        viewModelScope.launch(Dispatchers.Default) {
            val cfg = pendingConfig ?: config.value
            listOfNotNull(
                mA?.let { it to false },
                mB?.let { it to true }
            ).forEach { (m, isB) ->
                val result = runSingleModel(m, bitmap, st, cfg)
                if (isB) {
                    _singleDetect.value = _singleDetect.value.copy(resultB = result)
                } else {
                    _singleDetect.value = _singleDetect.value.copy(resultA = result)
                }
            }
            _singleDetect.value = _singleDetect.value.copy(busy = false)
        }
    }

    private suspend fun runSingleModel(
        m: ModelInfo,
        bitmap: Bitmap,
        st: SingleDetectUiState,
        cfg: BenchmarkConfig
    ): SingleDetectResult {
        val load = OnnxEngine.load(m.localPath, cfg.threads, useXnnpack = true).getOrElse { e ->
            return SingleDetectResult(
                modelName = m.displayName, modelId = m.id,
                detections = emptyList(), matched = emptyList(), unmatchedGtIds = emptyList(),
                timing = TimingRecord(), eval = null,
                imageWidth = bitmap.width, imageHeight = bitmap.height,
                errorMessage = "模型加载失败：${e.message}"
            )
        }
        val detector = Detector(
            engine = load.engine,
            outputFormat = m.outputFormat,
            numClasses = m.numClassesHint,
            params = Detector.DetectParams(
                inputSize = m.fixedInputSize.takeIf { it > 0 } ?: cfg.inputSize,
                confThreshold = cfg.confThreshold.toFloat(),
                nmsIouThreshold = cfg.nmsIouThreshold.toFloat(),
                maxDetections = cfg.maxDetections
            )
        )
        val result = try {
            val output = detector.detect(bitmap)
            var matched = emptyList<MatchedDetection>()
            var unmatchedGt = emptyList<Int>()
            var eval: ImageEvalStats? = null
            if (st.hasGroundTruth) {
                val match = GtMatcher.match(output.boxes, st.gtBoxes, cfg.gtMatchIouThreshold.toFloat())
                matched = match.matched
                unmatchedGt = match.unmatchedGtIds
                eval = match.stats
            } else {
                matched = output.boxes.map { MatchedDetection(it, MatchStatus.UNASSESSED) }
            }
            SingleDetectResult(
                modelName = m.displayName,
                modelId = m.id,
                detections = output.boxes,
                matched = matched,
                unmatchedGtIds = unmatchedGt,
                timing = output.timing,
                eval = eval,
                imageWidth = bitmap.width,
                imageHeight = bitmap.height,
                gtBoxes = st.gtBoxes,
                hasGroundTruth = st.hasGroundTruth
            )
        } catch (e: Exception) {
            SingleDetectResult(
                modelName = m.displayName, modelId = m.id,
                detections = emptyList(), matched = emptyList(), unmatchedGtIds = emptyList(),
                timing = TimingRecord(), eval = null,
                imageWidth = bitmap.width, imageHeight = bitmap.height,
                errorMessage = "推理失败：${e.message}"
            )
        } finally {
            detector.close()
        }
        return result
    }

    /** 导出单图检测可视化 PNG（原始分辨率） */
    fun exportSingleDetectBitmap(
        which: Int,  // 0=GT 1=ModelA 2=ModelB 3=对比
        uri: Uri
    ) {
        val st = _singleDetect.value
        val bitmap = st.bitmap ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val style = DetectionDrawer.Style(sizeScale = st.lineWidthScale)
            val out: Bitmap? = runCatching { when (which) {
                0 -> if (st.hasGroundTruth) {
                    DetectionDrawer.drawGt(bitmap, st.gtBoxes, style)
                } else null
                1 -> st.resultA?.let { r ->
                    DetectionDrawer.drawPredictions(
                        bitmap, r.matched,
                        st.gtBoxes.filter { it.id in r.unmatchedGtIds },
                        style, r.modelName
                    )
                }
                2 -> st.resultB?.let { r ->
                    DetectionDrawer.drawPredictions(
                        bitmap, r.matched,
                        st.gtBoxes.filter { it.id in r.unmatchedGtIds },
                        style, r.modelName
                    )
                }
                3 -> if (st.resultA != null && st.resultB != null) {
                    DetectionDrawer.drawComparison(
                        bitmap,
                        st.resultA!!.matched, st.gtBoxes.filter { it.id in st.resultA!!.unmatchedGtIds },
                        st.resultB!!.matched, st.gtBoxes.filter { it.id in st.resultB!!.unmatchedGtIds },
                        style, st.resultA!!.modelName, st.resultB!!.modelName
                    )
                } else null
                else -> null
            } }.getOrElse {
                showToast("绘图失败，请检查图片大小和可用内存")
                return@launch
            }
            if (out == null) {
                _toast.value = "无可导出的视图"
                return@launch
            }
            runCatching {
                requireNotNull(appContext.contentResolver.openOutputStream(uri, "w")).use { os ->
                    check(out.compress(Bitmap.CompressFormat.PNG, 100, os)) { "PNG 编码失败" }
                }
                _toast.value = "已导出原始分辨率 PNG"
            }.onFailure { _toast.value = "导出失败：${it.message}" }
            if (out !== bitmap) out.recycle()
        }
    }

    // ================= 批量评测 =================

    private val _batchBusy = MutableStateFlow(false)
    val batchBusy: StateFlow<Boolean> = _batchBusy
    val exporting = MutableStateFlow(false)
    val exportMessage = MutableStateFlow("")

    fun startBenchmark() {
        val mA = modelA
        val mB = modelB
        val images = _datasetCheck.value?.images
        _benchmarkMessage.value = when {
            _batchBusy.value -> return
            exporting.value || _singleDetect.value.busy -> "请等待当前导出或检测结束"
            _datasetScanning.value -> "请等待扫描完成"
            mA == null -> "请先在模型管理中设置 Model A"
            images.isNullOrEmpty() -> "请先选择并扫描测试数据集"
            mB != null && (mA.id == mB.id || mA.displayName == mB.displayName) ->
                "请为 A、B 选择不同且名称不同的模型，或取消选择 B"
            mB != null && mA.fixedInputSize > 0 && mB.fixedInputSize > 0 && mA.fixedInputSize != mB.fixedInputSize ->
                "A、B 的固定输入尺寸不同，请分开测试"
            else -> {
                launchBenchmark(mA, mB, images)
                "正在启动批量测试…"
            }
        }
    }

    private fun launchBenchmark(mA: ModelInfo, mB: ModelInfo?, images: List<com.meaq.androiddetect.data.model.DatasetImage>) {
        _batchBusy.value = true
        benchmarkEngine.prepare()
        val started = System.currentTimeMillis()
        val experimentId = "Experiment_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date(started))
        val dao = container.database.experimentDao()
        val cfg = pendingConfig ?: config.value.sanitized()
        viewModelScope.launch {
            val entity = ExperimentEntity(
                experimentId = experimentId,
                startedAt = started,
                finishedAt = 0,
                durationMs = 0,
                deviceModel = _deviceInfo.value.model,
                soc = _deviceInfo.value.soc,
                androidVersion = _deviceInfo.value.androidVersion,
                ortVersion = _deviceInfo.value.ortVersion,
                backend = mA.backend,
                threads = cfg.threads,
                inputSize = cfg.inputSize,
                warmupIterations = cfg.warmupIterations,
                repeatRuns = cfg.repeatRuns,
                imageCount = images.size,
                validInferenceCount = 0,
                failedImageCount = 0,
                modelAName = mA.displayName,
                modelBName = mB?.displayName ?: "",
                modelASha256 = mA.sha256,
                modelBSha256 = mB?.sha256 ?: "",
                mode = cfg.mode.name,
                status = "RUNNING"
            )
            var stored: ExperimentEntity? = null
            try {
                stored = entity.copy(id = dao.insert(entity))
                com.meaq.androiddetect.benchmark.BenchmarkService.start(appContext)
                lastFinishedExperiment = null
                lastReport = null
                val experiment = benchmarkEngine.start(experimentId, started, cfg, mA, mB, images, _deviceInfo.value)
                benchmarkEngine.phase(Phase.SAVING, "正在保存逐图记录…")
                withContext(Dispatchers.IO) { CacheWriter.save(appContext, experiment) }
                benchmarkEngine.phase(Phase.EVALUATING, "正在生成实验报告…")
                val (report, reportJson) = withContext(Dispatchers.Default) {
                    val data = ReportBuilder.build(experiment)
                    data to DataExporter.json.encodeToString(ReportBuilder.ReportData.serializer(), data)
                }
                val failed = experiment.status == "FAILED"
                val reason = if (failed) experiment.errors.firstOrNull()?.message ?: "全部推理失败" else ""
                dao.update(stored.copy(
                    status = experiment.status, errorMessage = reason, finishedAt = experiment.finishedAt,
                    durationMs = experiment.finishedAt - started, backend = experiment.backendA,
                    inputSize = experiment.config.inputSize, validInferenceCount = experiment.records.count { it.success },
                    failedImageCount = report.failedImageCount, reportJson = reportJson
                ))
                lastFinishedExperiment = experiment
                lastReport = report
                val end = when (experiment.status) {
                    "CANCELLED" -> Phase.CANCELLED
                    "FAILED" -> Phase.FAILED
                    else -> Phase.FINISHED
                }
                _benchmarkMessage.value = when (end) {
                    Phase.FAILED -> "测试失败：$reason"
                    Phase.CANCELLED -> "已取消，保留 ${experiment.records.size} 条记录"
                    else -> "已保存 ${experiment.records.size} 条记录，失败 ${report.failedImageCount} 条。请到实验报告导出。"
                }
                benchmarkEngine.phase(end, "")
            } catch (e: Exception) {
                val cancelled = e is CancellationException
                val reason = if (cancelled) "测试中断" else "实验处理失败：${e.message ?: e.javaClass.simpleName}"
                val now = System.currentTimeMillis()
                withContext(NonCancellable) {
                    stored?.let { row ->
                        runCatching { dao.update(row.copy(status = if (cancelled) "INTERRUPTED" else "FAILED",
                            errorMessage = reason, finishedAt = now, durationMs = now - started)) }
                    }
                }
                _benchmarkMessage.value = reason
                benchmarkEngine.phase(if (cancelled) Phase.CANCELLED else Phase.FAILED, "")
                if (cancelled) throw e
            } finally {
                _batchBusy.value = false
            }
        }
    }

    var lastFinishedExperiment: com.meaq.androiddetect.domain.benchmark.BenchmarkExperiment? = null
        private set
    var lastReport: ReportBuilder.ReportData? = null
        private set

    fun pauseBenchmark() = benchmarkEngine.pause()
    fun resumeBenchmark() = benchmarkEngine.resume()
    fun cancelBenchmark() = benchmarkEngine.requestCancel()

    fun exportExperiments(id: String?, root: Uri?, includeImages: Boolean) {
        if (exporting.value || batchBusy.value) return
        exporting.value = true
        exportMessage.value = "正在准备导出…"
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val dao = container.database.experimentDao()
                val rows = if (id == null) dao.getAllOnce() else listOfNotNull(dao.getByExperimentId(id))
                check(rows.isNotEmpty()) { "未找到实验" }
                var ok = 0
                var partial = 0
                var warning = ""
                var error = ""
                for ((index, row) in rows.withIndex()) {
                    val key = row.experimentId
                    exportMessage.value = "正在导出 ${index + 1}/${rows.size} · $key"
                    try {
                        var note = ""
                        val uri = if (root == null) {
                            HistoryExporter.download(appContext, key) {
                                note = HistoryExporter.export(appContext, row, it, includeImages)
                            }
                        } else {
                            val target = HistoryExporter.FolderTarget(appContext, root, key)
                            note = HistoryExporter.export(appContext, row, target, includeImages)
                            target.uri
                        }
                        ok++
                        if (note.isNotBlank()) {
                            partial++
                            warning = note
                        }
                        runCatching { dao.updateExportUri(key, uri.toString()) }
                    } catch (oom: OutOfMemoryError) {
                        error = "内存不足，请关闭可视化并分次导出"
                        break
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        if (error.isEmpty()) error = "$key：${e.message ?: e.javaClass.simpleName}"
                    }
                }
                exportMessage.value = buildString {
                    append("已导出 $ok/${rows.size} 个实验")
                    if (ok > 0) append(if (root == null) "，位置：下载/AndroidDetect（ZIP）" else "，已保存到所选目录")
                    if (partial > 0) append("。其中 $partial 个仅部分恢复：$warning")
                    if (error.isNotEmpty()) append("。失败：$error")
                }
            } catch (e: Exception) {
                exportMessage.value = "导出失败：${e.message}"
            } finally {
                exporting.value = false
            }
        }
    }

    // ================= 设备信息 =================

    private fun collectDeviceInfo(): DeviceInfo {
        val am = appContext.getSystemService(android.app.ActivityManager::class.java)
        val memInfo = android.app.ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        val versionName = runCatching {
            appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName
        }.getOrDefault("未知")
        return DeviceInfo(
            brand = Build.BRAND ?: "未知",
            model = Build.MODEL ?: "未知",
            soc = Build.HARDWARE?.takeIf { it.isNotBlank() } ?: "未知",
            androidVersion = Build.VERSION.RELEASE ?: "未知",
            apiLevel = Build.VERSION.SDK_INT,
            cpuCores = Runtime.getRuntime().availableProcessors(),
            totalRamBytes = memInfo.totalMem,
            availableRamBytes = memInfo.availMem,
            ortVersion = OnnxEngine.runtimeVersion(),
            appVersion = versionName ?: "未知"
        )
    }

    override fun onCleared() {
        benchmarkEngine.requestCancel()
        super.onCleared()
    }
}