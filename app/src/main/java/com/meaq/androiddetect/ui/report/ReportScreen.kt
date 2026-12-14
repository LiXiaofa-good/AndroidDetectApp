package com.meaq.androiddetect.ui.report

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.dp
import com.meaq.androiddetect.data.db.ExperimentEntity
import com.meaq.androiddetect.domain.export.ReportBuilder
import com.meaq.androiddetect.ui.AppViewModel
import com.meaq.androiddetect.ui.components.InfoCard
import com.meaq.androiddetect.ui.components.LabeledRow
import com.meaq.androiddetect.ui.home.formatTime
import com.meaq.androiddetect.domain.export.DataExporter

/** 实验报告：历史列表 / 报告详情（精度/性能/配对表）/ 原始数据导出 / 配对散点图 */
@Composable
fun ReportScreen(vm: AppViewModel) {
    val experiments by vm.experiments.collectAsState()
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = experiments.firstOrNull { it.experimentId == selectedId }
    var includeVis by rememberSaveable { mutableStateOf(false) }
    var pendingId by rememberSaveable { mutableStateOf<String?>(null) }
    val busy by vm.exporting.collectAsState()
    val testing by vm.batchBusy.collectAsState()
    val message by vm.exportMessage.collectAsState()
    val enabled = !busy && !testing && experiments.isNotEmpty()
    val pickExportDir = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri -> uri?.let { vm.exportExperiments(pendingId, it, includeVis) } }
    fun export(id: String?, chooseFolder: Boolean = false) {
        if (chooseFolder || android.os.Build.VERSION.SDK_INT < 29) {
            pendingId = id
            pickExportDir.launch(null)
        } else {
            vm.exportExperiments(id, null, includeVis)
        }
    }

    val reportJson = remember(selected) {
        selected?.reportJson?.takeIf { it.isNotBlank() }?.let {
            runCatching {
                DataExporter.json.decodeFromString(
                    ReportBuilder.ReportData.serializer(), it
                )
            }.getOrNull()
        }
    }

    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Text("实验报告", style = MaterialTheme.typography.headlineSmall)

        val current = selected ?: experiments.firstOrNull()
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { current?.let { export(it.experimentId) } },
                enabled = enabled, modifier = Modifier.weight(1f)) {
                Text(if (selected == null) "导出最近实验" else "导出本次实验")
            }
            OutlinedButton(onClick = { current?.let { export(it.experimentId, true) } },
                enabled = enabled, modifier = Modifier.weight(1f)) { Text("自选目录") }
        }
        if (selected == null) {
            OutlinedButton(onClick = { export(null) }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                Text("导出全部历史实验")
            }
        }
        Text(if (android.os.Build.VERSION.SDK_INT >= 29)
            "默认保存到下载/AndroidDetect，每次实验一个 ZIP。自选目录可直接保存 CSV 和 JSON。"
            else "请选择可写目录，按实验编号保存 CSV 和 JSON。", style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Checkbox(checked = includeVis, enabled = !busy, onCheckedChange = { includeVis = it })
            Text("附加可视化 PNG（需原图，耗时较长）", style = MaterialTheme.typography.bodySmall)
        }
        if (busy) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
        if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary, maxLines = 4)
        if (selected != null && reportJson == null) {
            Text("无法读取该报告，仍可尝试导出已保存数据")
            OutlinedButton(onClick = { selectedId = null }) { Text("返回列表") }
        }

        if (selected != null && reportJson != null) {
            // ---------- 报告详情 ----------
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("报告详情", style = MaterialTheme.typography.titleLarge)
                OutlinedButton(onClick = { selectedId = null }) { Text("返回列表") }
            }
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(top = 8.dp)
            ) {
                item {
                    InfoCard(title = "实验基本信息") {
                        LabeledRow("实验编号", reportJson.experimentId)
                        LabeledRow("状态", reportJson.status)
                        LabeledRow("开始时间", formatTime(reportJson.startedAt))
                        LabeledRow("结束时间", formatTime(reportJson.finishedAt))
                        LabeledRow("设备", "${reportJson.device.brand} ${reportJson.device.model}")
                        LabeledRow("处理器", reportJson.device.soc)
                        LabeledRow("Android", reportJson.device.androidVersion)
                        LabeledRow("ONNX Runtime", reportJson.device.ortVersion)
                        LabeledRow("App 版本", reportJson.device.appVersion)
                        reportJson.modelA?.let {
                            LabeledRow("Model A", "${it.name}（${it.backend}）")
                            LabeledRow("Model A SHA-256", it.sha256.take(20) + "…")
                        }
                        reportJson.modelB?.let {
                            LabeledRow("Model B", "${it.name}（${it.backend}）")
                            LabeledRow("Model B SHA-256", it.sha256.take(20) + "…")
                        }
                        LabeledRow("线程数 / 输入尺寸", "${reportJson.config.threads} / ${reportJson.config.inputSize}")
                        LabeledRow("预热 / 重复次数", "${reportJson.config.warmupIterations} / ${reportJson.config.repeatRuns}")
                        LabeledRow("数据集图片数", "${reportJson.datasetInfo.imageCount}")
                        LabeledRow("失败图片数", "${reportJson.failedImageCount}")
                    }
                }

                // 精度对比表
                if (reportJson.accuracyStats.isNotEmpty()) {
                    item {
                        InfoCard(title = "模型检测精度对比（第一轮主统计，固定阈值）") {
                            TableHeader(listOf("指标", reportJson.modelA?.name ?: "A", reportJson.modelB?.name ?: "B"))
                            val a = reportJson.accuracyStats.firstOrNull { it.modelName == reportJson.modelA?.name }
                            val b = reportJson.accuracyStats.firstOrNull { it.modelName == reportJson.modelB?.name }
                            @Composable
                            fun row(name: String, fa: (ReportBuilder.AccuracyStatsDto) -> String) {
                                TableRow(
                                    name,
                                    a?.let(fa) ?: "-",
                                    b?.let(fa) ?: "-"
                                )
                            }
                            row("评估图片数") { "${it.evaluatedImages}" }
                            row("GT") { "${it.gt}" }
                            row("Detections") { "${it.detections}" }
                            row("TP") { "${it.tp}" }
                            row("FP") { "${it.fp}" }
                            row("FN") { "${it.fn}" }
                            row("Precision") { it.precision?.let { p -> "%.4f".format(p) } ?: "N/A" }
                            row("Recall") { it.recall?.let { p -> "%.4f".format(p) } ?: "N/A" }
                            row("F1-score") { it.f1?.let { p -> "%.4f".format(p) } ?: "N/A" }
                            row("Mean matched IoU") { it.meanMatchedIoU?.let { p -> "%.4f".format(p) } ?: "N/A" }
                            Text(
                                "注：固定置信度阈值下的检测指标，非 PR 曲线 mAP",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                // 性能对比表
                item {
                    InfoCard(title = "推理性能对比（Model-only 纯推理，全部轮次汇总）") {
                        val rows = reportJson.latencySummaries.filter {
                            it.runId == null && it.timingType == "MODEL_ONLY"
                        }
                        val modelA = reportJson.modelA?.name
                        val modelB = reportJson.modelB?.name
                        TableHeader(listOf("指标", modelA ?: "A", modelB ?: "B"))
                        @Composable
                        fun row(name: String, fa: (ReportBuilder.LatencySummaryDto) -> String) {
                            TableRow(
                                name,
                                rows.firstOrNull { it.modelName == modelA }?.let(fa) ?: "-",
                                rows.firstOrNull { it.modelName == modelB }?.let(fa) ?: "-"
                            )
                        }
                        row("有效样本数") { "${it.validCount}" }
                        row("Mean latency (ms)") { "%.2f".format(it.meanMs) }
                        row("SD (ms)") { "%.2f".format(it.stdMs) }
                        row("Median (ms)") { "%.2f".format(it.medianMs) }
                        row("P90 (ms)") { "%.2f".format(it.p90Ms) }
                        row("P95 (ms)") { "%.2f".format(it.p95Ms) }
                        row("P99 (ms)") { "%.2f".format(it.p99Ms) }
                        row("Min (ms)") { "%.2f".format(it.minMs) }
                        row("Max (ms)") { "%.2f".format(it.maxMs) }
                        row("FPS (1000/Mean)") { "%.1f".format(it.fps) }
                        reportJson.overallComparison?.let { oc ->
                            TableRow("Latency reduction", "-", "%.2f%%".format(oc.latencyReductionPercent))
                            TableRow("Throughput improvement", "-", "%.2f%%".format(oc.throughputImprovementPercent))
                        }
                    }
                }

                // 每轮平均延迟
                if (reportJson.perRunMeanLatency.isNotEmpty()) {
                    item {
                        InfoCard(title = "每轮平均推理延迟") {
                            reportJson.perRunMeanLatency.sortedWith(
                                compareBy({ it.modelName }, { it.runId })
                            ).forEach {
                                LabeledRow(
                                    "${it.modelName} Run ${it.runId}",
                                    "n=${it.validCount}  mean=%.2f ms  %.1f FPS".format(it.meanInferenceMs, it.fps)
                                )
                            }
                        }
                    }
                }

                // 配对统计
                reportJson.pairedSummary?.let { p ->
                    item {
                        InfoCard(title = "逐图像配对延迟统计（Model-only）") {
                            LabeledRow("有效配对图片数", "${p.pairedImageCount}")
                            LabeledRow("排除图片数", "${p.excludedImageCount}")
                            LabeledRow("Mean paired difference (ms)", "%.3f".format(p.meanDeltaMs))
                            LabeledRow("Median paired difference (ms)", "%.3f".format(p.medianDeltaMs))
                            LabeledRow("配对差标准差 (ms)", "%.3f".format(p.stdDeltaMs))
                            LabeledRow(
                                "95% 置信区间 (ms)",
                                "[%.3f, %.3f]".format(p.ci95LowMs, p.ci95HighMs)
                            )
                            LabeledRow("Model A 更快图片数", "${p.modelAFasterCount}")
                            LabeledRow("Model B 更快图片数", "${p.modelBFasterCount}")
                            LabeledRow("耗时相同图片数", "${p.equalCount}")
                            LabeledRow("Model B 更快占比", "%.1f%%".format(p.modelBFasterProportion * 100))
                            LabeledRow("Latency reduction", "%.2f%%".format(p.latencyReductionPercent))
                            LabeledRow("Throughput improvement", "%.2f%%".format(p.throughputImprovementPercent))
                        }
                    }
                }

                // 配对散点图（y=x 参考线）
                item {
                    val nameA = reportJson.modelA?.name
                    val nameB = reportJson.modelB?.name
                    if (nameA != null && nameB != null) {
                        InfoCard(title = "逐图像配对延迟散点图（横轴 A / 纵轴 B / 虚线 y=x）") {
                            // 最近实验内存数据
                            val exp = vm.lastFinishedExperiment
                            if (exp != null && exp.experimentId == reportJson.experimentId) {
                                val paired = remember(exp) {
                                    com.meaq.androiddetect.domain.eval.PairedAnalysis.buildPaired(
                                        exp.records.filter { it.modelId == exp.modelA.id },
                                        exp.records.filter { exp.modelB != null && it.modelId == exp.modelB!!.id },
                                        exp.config.repeatRuns
                                    ).paired
                                }
                                if (paired.isNotEmpty()) {
                                    PairedScatterPlot(
                                        pointsA = paired.map { it.meanAMs },
                                        pointsB = paired.map { it.meanBMs },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .aspectRatio(1f)
                                    )
                                } else {
                                    Text("配对数据为空")
                                }
                            } else {
                                Text("散点图基于最近一次内存中的实验数据；历史实验请导出后用 Python 分析程序生成论文图表")
                            }
                        }
                    }
                }

                // 说明
                item {
                    InfoCard(title = "统计口径说明") {
                        reportJson.notes.forEach {
                            Text(
                                "· $it",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        } else {
            // ---------- 历史列表 ----------
            if (experiments.isEmpty()) {
                Text(
                    "暂无实验记录。完成批量测试后自动生成报告。",
                    modifier = Modifier.padding(vertical = 32.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(experiments, key = { it.id }) { e ->
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                Text(e.experimentId, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "${e.modelAName}" + if (e.modelBName.isNotBlank()) " vs ${e.modelBName}" else "",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    "${formatTime(e.startedAt)} · ${e.imageCount} 张图 · ${statusText(e.status)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (e.errorMessage.isNotBlank()) Text(e.errorMessage, color = MaterialTheme.colorScheme.error)
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    OutlinedButton(onClick = { export(e.experimentId) }, enabled = enabled) {
                                        Text("导出")
                                    }
                                    OutlinedButton(onClick = { selectedId = e.experimentId }, enabled = e.reportJson.isNotBlank()) {
                                        Text(if (e.reportJson.isBlank()) "无报告" else "查看报告")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TableHeader(headers: List<String>) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(headers[0], Modifier.weight(1.1f), style = MaterialTheme.typography.labelLarge)
        Text(headers.getOrElse(1) { "" }, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
        Text(headers.getOrElse(2) { "" }, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun TableRow(name: String, a: String, b: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(name, Modifier.weight(1.1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(a, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        Text(b, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
    }
}

private fun statusText(status: String): String = when (status) {
    "RUNNING" -> "进行中"
    "INTERRUPTED" -> "已中断"
    "COMPLETED" -> "已完成"
    "CANCELLED" -> "已取消"
    "FAILED" -> "失败"
    else -> status
}

/** 配对散点图：横轴 Model A 平均延迟，纵轴 Model B 平均延迟，含 y=x 参考线 */
@Composable
private fun PairedScatterPlot(
    pointsA: List<Double>,
    pointsB: List<Double>,
    modifier: Modifier = Modifier
) {
    val primary = MaterialTheme.colorScheme.primary
    Canvas(modifier = modifier) {
        val n = minOf(pointsA.size, pointsB.size)
        if (n == 0) return@Canvas
        val maxVal = (pointsA zip pointsB).maxOf { maxOf(it.first, it.second) }
            .coerceAtLeast(1e-6).toFloat()
        val pad = 16f
        val w = size.width
        val h = size.height
        fun x(v: Double) = pad + (v.toFloat() / maxVal) * (w - 2 * pad)
        fun y(v: Double) = h - pad - (v.toFloat() / maxVal) * (h - 2 * pad)
        // 背景
        drawRect(Color(0x11CCCCCC), size = size)
        // y = x 参考线
        val path = Path().apply {
            moveTo(x(0.0), y(0.0))
            lineTo(x(maxVal.toDouble()), y(maxVal.toDouble()))
        }
        drawPath(path, Color.Gray, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2f, pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(12f, 8f))))
        // 数据点
        for (i in 0 until n) {
            drawCircle(primary, radius = 3f, center = Offset(x(pointsA[i]), y(pointsB[i])))
        }
        // 边框
        drawRect(Color.Gray, topLeft = Offset(pad, pad), size = androidx.compose.ui.geometry.Size(w - 2 * pad, h - 2 * pad), style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.5f))
    }
}