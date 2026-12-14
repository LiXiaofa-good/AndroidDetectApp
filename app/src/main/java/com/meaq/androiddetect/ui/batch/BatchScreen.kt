package com.meaq.androiddetect.ui.batch

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.meaq.androiddetect.data.model.BenchmarkMode
import com.meaq.androiddetect.data.model.ImageOrder
import com.meaq.androiddetect.domain.benchmark.BenchmarkProgress
import com.meaq.androiddetect.ui.AppViewModel
import com.meaq.androiddetect.ui.components.InfoCard
import com.meaq.androiddetect.ui.components.LabeledRow

/** 批量评测：数据集确认 / 全参数配置 / 模式选择 / 实时进度 / 暂停取消 */
@Composable
fun BatchScreen(vm: AppViewModel) {
    val config by vm.config.collectAsState()
    val dataset by vm.datasetCheck.collectAsState()
    val benchmark by vm.benchmarkState.collectAsState()
    val message by vm.benchmarkMessage.collectAsState()
    val models by vm.models.collectAsState()
    val modelAId by vm.modelAId.collectAsState()
    val modelBId by vm.modelBId.collectAsState()
    val modelA = models.firstOrNull { it.id == modelAId }
    val modelB = models.firstOrNull { it.id == modelBId }

    val scanning by vm.datasetScanning.collectAsState()
    val scanMessage by vm.datasetMessage.collectAsState()
    val running by vm.batchBusy.collectAsState()
    var pendingImages by androidx.compose.runtime.saveable.rememberSaveable {
        mutableStateOf<android.net.Uri?>(null)
    }
    val pickRoot = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri -> uri?.let { pendingImages = null; vm.selectDatasetRoot(it) } }
    val pickImages = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        // 先选图片目录，再选标签目录（两步）
        uri?.let { pendingImages = it }
    }
    val pickLabels = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        val img = pendingImages
        if (uri != null && img != null) vm.selectSeparateDirs(img, uri)
        pendingImages = null
    }

    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("批量评测", style = MaterialTheme.typography.headlineSmall)

        // ---------- 数据集 ----------
        InfoCard(title = "测试数据集") {
            val d = dataset
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { pickRoot.launch(null) }, enabled = !running && !scanning, modifier = Modifier.weight(1f)) {
                    Text("选数据集根目录或图片文件夹")
                }
                OutlinedButton(onClick = { pickImages.launch(null) }, enabled = !running && !scanning, modifier = Modifier.weight(1f)) {
                    Text("分开选择图片和标签")
                }
            }
            if (pendingImages != null) {
                Button(onClick = { pickLabels.launch(null) }, modifier = Modifier.fillMaxWidth()) {
                    Text("已选图片目录，继续选择标签目录")
                }
            }
            if (scanning) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            if (scanMessage.isNotBlank()) Text(scanMessage)
            if (d != null) {
                LabeledRow("测试图片数量", "${d.imageCount}")
                LabeledRow("成功匹配标签", "${d.matchedCount}")
                LabeledRow("缺失标签（不参与精度评估）", "${d.missingLabelCount}")
                LabeledRow("空标签（背景图）", "${d.emptyLabelCount}")
                LabeledRow("标注框总数", "${d.totalGtBoxes}")
                if (d.invalidLabelCount > 0) {
                    LabeledRow("非法标签", "${d.invalidLabelCount}")
                }
                if (d.decodeFailedCount > 0) {
                    LabeledRow("图像读取失败", "${d.decodeFailedCount}")
                }
                if (d.duplicateConflictCount > 0) {
                    LabeledRow("同名冲突", "${d.duplicateConflictCount}")
                }
                OutlinedButton(onClick = { vm.rescanDataset() }, enabled = !running && !scanning) { Text("重新扫描") }
            }
        }

        // ---------- 模型确认 ----------
        InfoCard(title = "待测模型") {
            LabeledRow("Model A（基线）", modelA?.displayName ?: "未设置")
            LabeledRow("Model B（待测）", modelB?.displayName ?: "未设置（单模型模式）")
            if (modelB != null) OutlinedButton(onClick = { vm.clearModelB() }, enabled = !running) {
                Text("取消选择 B，仅测试 A")
            }
        }

        // ---------- 运行模式 ----------
        InfoCard(title = "运行模式") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    enabled = !running,
                    selected = config.mode == BenchmarkMode.ACCURACY,
                    onClick = { vm.saveConfig(config.copy(mode = BenchmarkMode.ACCURACY)) },
                    label = { Text("检测精度") }
                )
                FilterChip(
                    enabled = !running,
                    selected = config.mode == BenchmarkMode.SPEED,
                    onClick = { vm.saveConfig(config.copy(mode = BenchmarkMode.SPEED)) },
                    label = { Text("纯性能") }
                )
                FilterChip(
                    enabled = !running,
                    selected = config.mode == BenchmarkMode.FULL,
                    onClick = { vm.saveConfig(config.copy(mode = BenchmarkMode.FULL)) },
                    label = { Text("综合对比") }
                )
            }
        }

        if (config.mode == BenchmarkMode.SPEED || !config.enableGtMatching) {
            Text("当前仅统计耗时，双模型仍生成配对分析。需要精度时请选择综合对比并开启 GT 匹配。")
        }
        // ---------- 测试配置 ----------
        InfoCard(title = "测试配置（论文默认值可直接使用）") {
            NumberFieldRow(
                label = "输入尺寸",
                value = config.inputSize,
                onValue = { vm.saveConfig(config.copy(inputSize = it)) },
                enabled = !running
            )
            NumberFieldRow(
                label = "CPU 线程数",
                value = config.threads,
                onValue = { vm.saveConfig(config.copy(threads = it)) },
                enabled = !running
            )
            DecimalFieldRow(
                label = "置信度阈值 (conf)",
                value = config.confThreshold,
                onValue = { vm.saveConfig(config.copy(confThreshold = it)) },
                enabled = !running
            )
            DecimalFieldRow(
                label = "NMS IoU 阈值",
                value = config.nmsIouThreshold,
                onValue = { vm.saveConfig(config.copy(nmsIouThreshold = it)) },
                enabled = !running
            )
            DecimalFieldRow(
                label = "GT 匹配 IoU 阈值",
                value = config.gtMatchIouThreshold,
                onValue = { vm.saveConfig(config.copy(gtMatchIouThreshold = it)) },
                enabled = !running
            )
            NumberFieldRow(
                label = "最大检测框数量",
                value = config.maxDetections,
                onValue = { vm.saveConfig(config.copy(maxDetections = it)) },
                enabled = !running
            )
            NumberFieldRow(
                label = "预热推理次数",
                value = config.warmupIterations,
                onValue = { vm.saveConfig(config.copy(warmupIterations = it)) },
                enabled = !running
            )
            NumberFieldRow(
                label = "完整测试集重复次数",
                value = config.repeatRuns,
                onValue = { vm.saveConfig(config.copy(repeatRuns = it)) },
                enabled = !running
            )
            NumberFieldRow(
                label = "随机顺序种子",
                value = config.randomSeed.toInt(),
                onValue = { vm.saveConfig(config.copy(randomSeed = it.toLong())) },
                enabled = !running
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = config.imageOrder == ImageOrder.FILENAME_ASC,
                    onClick = { vm.saveConfig(config.copy(imageOrder = ImageOrder.FILENAME_ASC)) },
                    label = { Text("按文件名排序") },
                    enabled = !running
                )
                FilterChip(
                    selected = config.imageOrder == ImageOrder.RANDOM_SEED,
                    onClick = { vm.saveConfig(config.copy(imageOrder = ImageOrder.RANDOM_SEED)) },
                    label = { Text("固定种子打乱") },
                    enabled = !running
                )
            }
            CheckboxRow(
                label = "轮次间交替模型测试顺序（A→B, B→A, …）",
                checked = config.alternateModelOrder,
                onChecked = { vm.saveConfig(config.copy(alternateModelOrder = it)) },
                enabled = !running
            )
            CheckboxRow(
                label = "执行 GT 匹配与精度统计（首轮结果为主）",
                checked = config.mode != BenchmarkMode.SPEED && config.enableGtMatching,
                onChecked = { vm.saveConfig(config.copy(enableGtMatching = it)) },
                enabled = !running && config.mode != BenchmarkMode.SPEED
            )
            CheckboxRow(
                label = "记录设备热状态",
                checked = config.recordThermalStatus,
                onChecked = { vm.saveConfig(config.copy(recordThermalStatus = it)) },
                enabled = !running
            )
            CheckboxRow(
                label = "保存原始预测结果（predictions.csv）",
                checked = config.saveRawPredictions,
                onChecked = { vm.saveConfig(config.copy(saveRawPredictions = it)) },
                enabled = !running
            )
            CheckboxRow(
                label = "缺失标签图片按背景图参与精度评估（默认关闭）",
                checked = config.missingLabelAsBackground,
                onChecked = { vm.saveConfig(config.copy(missingLabelAsBackground = it)) },
                enabled = !running
            )
            NumberFieldRow(
                label = "模型测试间等待时间 (ms)",
                value = config.interModelDelayMs.toInt(),
                onValue = { vm.saveConfig(config.copy(interModelDelayMs = it.toLong())) },
                enabled = !running
            )
        }

        // ---------- 控制 ----------
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { vm.startBenchmark() },
                enabled = !running && !scanning && pendingImages == null,
                modifier = Modifier.weight(1f)
            ) { Text("开始批量测试") }
            if (running && benchmark.phase in listOf(BenchmarkProgress.Phase.LOADING, BenchmarkProgress.Phase.WARMUP, BenchmarkProgress.Phase.RUNNING)) {
                if (benchmark.message == "已暂停") {
                    Button(onClick = { vm.resumeBenchmark() }, modifier = Modifier.weight(1f)) {
                        Text("继续")
                    }
                } else {
                    OutlinedButton(onClick = { vm.pauseBenchmark() }, modifier = Modifier.weight(1f)) {
                        Text("暂停")
                    }
                }
                OutlinedButton(onClick = { vm.cancelBenchmark() }, modifier = Modifier.weight(1f)) {
                    Text("取消")
                }
            }
        }

        if (message.isNotBlank()) {
            Text(
                message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }

        // ---------- 实时进度 ----------
        if (benchmark.phase != BenchmarkProgress.Phase.IDLE) {
            InfoCard(title = "实时进度") {
                LabeledRow("当前阶段", phaseText(benchmark.phase))
                LabeledRow("当前测试模型", benchmark.currentModel)
                LabeledRow("当前推理后端", benchmark.backend)
                LabeledRow("当前轮次", "${benchmark.currentRun} / ${benchmark.totalRuns}")
                LabeledRow("当前图片", benchmark.currentImage)
                LabeledRow("已完成 / 总数", "${benchmark.processedCount} / ${benchmark.totalCount}")
                LinearProgressIndicator(
                    progress = {
                        if (benchmark.totalCount > 0) {
                            benchmark.processedCount.toFloat() / benchmark.totalCount
                        } else 0f
                    },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
                )
                LabeledRow("已运行时间", formatDuration(benchmark.elapsedMs))
                LabeledRow(
                    "预计剩余时间",
                    if (benchmark.etaMs >= 0) formatDuration(benchmark.etaMs) else "估算中"
                )
                LabeledRow("当前平均推理延迟", "%.2f ms".format(benchmark.currentMeanInferenceMs))
                LabeledRow("当前推理吞吐量", "%.1f FPS".format(benchmark.currentFps))
                LabeledRow("失败图片数量", "${benchmark.failedCount}")
                if (benchmark.message.isNotBlank()) {
                    Text(benchmark.message, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}


private fun phaseText(phase: BenchmarkProgress.Phase): String = when (phase) {
    BenchmarkProgress.Phase.IDLE -> "空闲"
    BenchmarkProgress.Phase.LOADING -> "加载模型"
    BenchmarkProgress.Phase.WARMUP -> "预热推理"
    BenchmarkProgress.Phase.RUNNING -> "正式推理"
    BenchmarkProgress.Phase.EVALUATING -> "精度评估"
    BenchmarkProgress.Phase.SAVING -> "保存数据"
    BenchmarkProgress.Phase.FINISHED -> "已完成"
    BenchmarkProgress.Phase.CANCELLED -> "已取消"
    BenchmarkProgress.Phase.FAILED -> "失败"
}

private fun formatDuration(ms: Long): String {
    val s = ms / 1000
    return "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60)
}

@Composable
private fun NumberFieldRow(
    label: String,
    value: Int,
    onValue: (Int) -> Unit,
    enabled: Boolean
) {
    var focused by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf(value.toString()) }
    androidx.compose.runtime.LaunchedEffect(value, focused) {
        if (!focused) text = value.toString()
    }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(
            value = text,
            onValueChange = { input ->
                val filtered = input.filter { it.isDigit() }.take(9)
                text = filtered
                filtered.toIntOrNull()?.let { v -> onValue(v) }
            },
            enabled = enabled,
            singleLine = true,
            modifier = Modifier.weight(0.4f).onFocusChanged { focused = it.isFocused },
            textStyle = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
private fun DecimalFieldRow(
    label: String,
    value: Double,
    onValue: (Double) -> Unit,
    enabled: Boolean
) {
    var focused by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf(value.toString()) }
    androidx.compose.runtime.LaunchedEffect(value, focused) {
        if (!focused) text = value.toString()
    }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(
            value = text,
            onValueChange = { input ->
                // 仅允许数字与一个小数点（0~1 阈值无需负号）
                val filtered = buildString {
                    var dotUsed = false
                    for (c in input) {
                        if (c.isDigit()) {
                            append(c)
                        } else if (c == '.' && !dotUsed) {
                            append(c)
                            dotUsed = true
                        }
                    }
                }.take(9)
                text = filtered
                filtered.toDoubleOrNull()?.let { v -> onValue(v) }
            },
            enabled = enabled,
            singleLine = true,
            modifier = Modifier.weight(0.4f).onFocusChanged { focused = it.isFocused },
            textStyle = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
private fun CheckboxRow(
    label: String,
    checked: Boolean,
    onChecked: (Boolean) -> Unit,
    enabled: Boolean
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
    ) {
        Checkbox(checked = checked, onCheckedChange = { if (enabled) onChecked(it) }, enabled = enabled)
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}