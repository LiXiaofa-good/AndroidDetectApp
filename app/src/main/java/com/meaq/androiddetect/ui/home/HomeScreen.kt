package com.meaq.androiddetect.ui.home

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.meaq.androiddetect.data.model.ModelStatus
import com.meaq.androiddetect.ui.AppViewModel
import com.meaq.androiddetect.ui.components.InfoCard
import com.meaq.androiddetect.ui.components.LabeledRow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 首页：设备信息 / 模型状态 / 数据集状态 / 快捷操作 / 最近实验 */
@Composable
fun HomeScreen(
    vm: AppViewModel,
    onNavigate: (String) -> Unit
) {
    val device by vm.deviceInfo.collectAsState()
    val models by vm.models.collectAsState()
    val modelAId by vm.modelAId.collectAsState()
    val modelBId by vm.modelBId.collectAsState()
    val dataset by vm.datasetCheck.collectAsState()
    val config by vm.config.collectAsState()
    val experiments by vm.experiments.collectAsState()
    val benchmark by vm.benchmarkState.collectAsState()

    val modelA = models.firstOrNull { it.id == modelAId }
    val modelB = models.firstOrNull { it.id == modelBId }

    val pickModel = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let { vm.importModel(it) } }

    val pickDatasetRoot = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri -> uri?.let { vm.selectDatasetRoot(it) } }

    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            "苹果目标检测与性能评估系统",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.primary
        )

        // ---------- 设备信息 ----------
        InfoCard(title = "设备信息") {
            LabeledRow("手机品牌", device.brand)
            LabeledRow("设备型号", device.model)
            LabeledRow("处理器（硬件代号）", device.soc)
            LabeledRow("Android 版本", "${device.androidVersion} (API ${device.apiLevel})")
            LabeledRow("CPU 核心数", "${device.cpuCores}")
            LabeledRow("可用内存", formatBytes(device.availableRamBytes))
            LabeledRow("ONNX Runtime 版本", device.ortVersion)
            LabeledRow("当前推理后端", "CPU/XNNPACK（${config.threads} 线程）")
        }

        // ---------- 模型状态 ----------
        InfoCard(title = "模型状态") {
            if (modelA == null && modelB == null) {
                Text("尚未导入模型。请先在模型管理页面导入 ONNX 模型。")
            }
            if (modelA != null) {
                Text("Model A（基线）：${modelA.displayName}", style = MaterialTheme.typography.bodyMedium)
                LabeledRow("模型大小 / 输入尺寸", "${formatBytes(modelA.fileSizeBytes)} / ${modelA.inputShape}")
                LabeledRow(
                    "加载状态 / 后端",
                    "${statusText(modelA.status)} / ${modelA.backend.ifEmpty { "未加载" }}"
                )
            }
            if (modelB != null) {
                Text("Model B（待测）：${modelB.displayName}", style = MaterialTheme.typography.bodyMedium)
                LabeledRow("模型大小 / 输入尺寸", "${formatBytes(modelB.fileSizeBytes)} / ${modelB.inputShape}")
                LabeledRow(
                    "加载状态 / 后端",
                    "${statusText(modelB.status)} / ${modelB.backend.ifEmpty { "未加载" }}"
                )
            }
            if (modelA != null && modelB == null) {
                Text("提示：双模型对比需要设置 Model B（待测模型）", style = MaterialTheme.typography.bodySmall)
            }
        }

        // ---------- 数据集状态 ----------
        InfoCard(title = "数据集状态") {
            val d = dataset
            val scanning by vm.datasetScanning.collectAsState()
            when {
                scanning -> Text(
                    "正在扫描数据集（读取图片与标签，图片较多时需要一些时间）...",
                    color = MaterialTheme.colorScheme.primary
                )
                d == null -> Text("尚未选择数据集目录")
                else -> {
                    LabeledRow("测试图片数量", "${d.imageCount}")
                    LabeledRow("标签文件数量", "${d.labelFileCount}")
                    LabeledRow("缺失标签数量", "${d.missingLabelCount}")
                    LabeledRow("空标签数量（背景图）", "${d.emptyLabelCount}")
                    LabeledRow("真实目标总数", "${d.totalGtBoxes}")
                    LabeledRow(
                        "数据集检查状态",
                        if (d.hasIssues) "存在问题（详见批量评测页）" else "通过"
                    )
                }
            }
        }

        // ---------- 快捷操作 ----------
        InfoCard(title = "快捷操作") {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { pickModel.launch(arrayOf("*/*")) },
                    modifier = Modifier.weight(1f)
                ) { Text("导入模型") }
                OutlinedButton(
                    onClick = { pickDatasetRoot.launch(null) },
                    modifier = Modifier.weight(1f)
                ) { Text("选择数据集") }
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { onNavigate("detect") },
                    modifier = Modifier.weight(1f)
                ) { Text("单图检测") }
                Button(
                    onClick = { onNavigate("detect") },
                    modifier = Modifier.weight(1f)
                ) { Text("双模型对比") }
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { onNavigate("batch") },
                    modifier = Modifier.weight(1f)
                ) { Text("开始批量测试") }
                OutlinedButton(
                    onClick = { onNavigate("report") },
                    modifier = Modifier.weight(1f)
                ) { Text("查看实验报告") }
            }
            OutlinedButton(
                onClick = { onNavigate("report") },
                modifier = Modifier.fillMaxWidth()
            ) { Text("导出实验数据") }
        }

        // ---------- 批量测试实时进度 ----------
        if (benchmark.phase != com.meaq.androiddetect.domain.benchmark.BenchmarkProgress.Phase.IDLE) {
            InfoCard(title = "批量测试进度") {
                Text("${benchmark.phase} | ${benchmark.currentModel} 第${benchmark.currentRun}/${benchmark.totalRuns}轮")
                Text(
                    "${benchmark.processedCount}/${benchmark.totalCount} ${benchmark.currentImage}",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1
                )
                LinearProgressIndicator(
                    progress = {
                        if (benchmark.totalCount > 0) {
                            benchmark.processedCount.toFloat() / benchmark.totalCount
                        } else 0f
                    },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                )
                LabeledRow("当前平均推理延迟", "%.2f ms".format(benchmark.currentMeanInferenceMs))
                LabeledRow("失败图片数量", "${benchmark.failedCount}")
            }
        }

        // ---------- 最近实验 ----------
        InfoCard(title = "最近实验") {
            val latest = experiments.firstOrNull()
            if (latest == null) {
                Text("暂无实验记录")
            } else {
                LabeledRow("模型", latest.modelAName + if (latest.modelBName.isNotBlank()) " vs ${latest.modelBName}" else "")
                LabeledRow("测试时间", formatTime(latest.startedAt))
                LabeledRow("测试图片数量", "${latest.imageCount}")
                val report = vm.lastReport?.takeIf { it.experimentId == latest.experimentId }
                val meanMs = report?.latencySummaries?.firstOrNull {
                    it.modelName == latest.modelAName && it.timingType == "MODEL_ONLY" && it.runId == null
                }?.meanMs
                LabeledRow(
                    "平均延迟 / FPS",
                    if (meanMs != null) {
                        "%.2f ms / %.1f FPS".format(meanMs, 1000.0 / meanMs)
                    } else "见实验报告"
                )
            }
        }
    }
}

private fun statusText(status: ModelStatus): String = when (status) {
    ModelStatus.NOT_LOADED -> "未加载"
    ModelStatus.LOADING -> "加载中"
    ModelStatus.LOADED -> "已加载"
    ModelStatus.ERROR -> "错误"
}

internal fun formatBytes(bytes: Long): String = when {
    bytes >= 1 shl 30 -> "%.2f GB".format(bytes / 1073741824.0)
    bytes >= 1 shl 20 -> "%.2f MB".format(bytes / 1048576.0)
    bytes >= 1 shl 10 -> "%.2f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}

internal fun formatTime(millis: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(millis))