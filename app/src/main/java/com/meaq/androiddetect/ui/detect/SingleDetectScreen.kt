package com.meaq.androiddetect.ui.detect

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import com.meaq.androiddetect.data.model.LabelStatus
import com.meaq.androiddetect.domain.export.DetectionDrawer
import com.meaq.androiddetect.ui.AppViewModel
import com.meaq.androiddetect.ui.components.InfoCard
import com.meaq.androiddetect.ui.components.LabeledRow
import com.meaq.androiddetect.ui.components.ZoomableImage

private enum class DetectMode(val label: String) {
    A_ONLY("仅 Model A"),
    B_ONLY("仅 Model B"),
    COMPARE("A 与 B 对比")
}

private enum class ViewTab(val label: String) {
    ORIGINAL("原始图片"),
    GROUND_TRUTH("真实标注 GT"),
    MODEL_A("Model A 预测"),
    MODEL_B("Model B 预测")
}

/** 单图检测：图片选择（数据集 / SAF）、A/B/对比模式、四视图、指标表、PNG 导出 */
@Composable
fun SingleDetectScreen(vm: AppViewModel) {
    val st by vm.singleDetect.collectAsState()
    val models by vm.models.collectAsState()
    val modelAId by vm.modelAId.collectAsState()
    val modelBId by vm.modelBId.collectAsState()
    val modelA = models.firstOrNull { it.id == modelAId }
    val modelB = models.firstOrNull { it.id == modelBId }
    val dataset by vm.datasetCheck.collectAsState()

    var mode by remember(modelA?.id, modelB?.id) {
        mutableStateOf(when {
            modelA != null && modelB != null -> DetectMode.COMPARE
            modelB != null -> DetectMode.B_ONLY
            else -> DetectMode.A_ONLY
        })
    }
    var viewTab by remember { mutableStateOf(ViewTab.ORIGINAL) }
    var showImagePicker by remember { mutableStateOf(false) }

    androidx.compose.runtime.LaunchedEffect(st.resultA, st.resultB, st.busy) {
        if (!st.busy) viewTab = when {
            st.resultA != null -> ViewTab.MODEL_A
            st.resultB != null -> ViewTab.MODEL_B
            else -> ViewTab.ORIGINAL
        }
    }

    val pickImage = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let {
            runCatching {
                appContextResolve(vm)?.let { ctx ->
                    ctx.contentResolver.takePersistableUriPermission(
                        it, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
            }
            vm.setDetectImage(it, imageId = "", fromDataset = false)
        }
    }

    val exportGt = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("image/png")
    ) { uri -> uri?.let { vm.exportSingleDetectBitmap(0, it) } }
    val exportA = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("image/png")
    ) { uri -> uri?.let { vm.exportSingleDetectBitmap(1, it) } }
    val exportB = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("image/png")
    ) { uri -> uri?.let { vm.exportSingleDetectBitmap(2, it) } }
    val exportCmp = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("image/png")
    ) { uri -> uri?.let { vm.exportSingleDetectBitmap(3, it) } }

    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("单图检测", style = MaterialTheme.typography.headlineSmall)

        // 模式选择
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DetectMode.entries.forEach { m ->
                FilterChip(
                    selected = mode == m,
                    onClick = { mode = m },
                    label = { Text(m.label) },
                    enabled = when (m) {
                        DetectMode.A_ONLY -> modelA != null
                        DetectMode.B_ONLY -> modelB != null
                        DetectMode.COMPARE -> modelA != null && modelB != null
                    }
                )
            }
        }

        // 可视化线宽（论文截图建议"粗"：线宽与字号随图像分辨率自适应放大）
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
        ) {
            Text("框线宽度", style = MaterialTheme.typography.bodyMedium)
            listOf(0.7f to "细", 1.0f to "中", 1.6f to "粗(论文)").forEach { (scale, label) ->
                FilterChip(
                    selected = st.lineWidthScale == scale,
                    onClick = { vm.setLineWidthScale(scale) },
                    label = { Text(label) }
                )
            }
        }

        // 图片选择
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { showImagePicker = true }, enabled = !st.busy,
                modifier = Modifier.weight(1f)
            ) { Text("从数据集选择") }
            OutlinedButton(
                onClick = { pickImage.launch(arrayOf("image/*")) }, enabled = !st.busy,
                modifier = Modifier.weight(1f)
            ) { Text("选择任意图片") }
        }

        if ((mode != DetectMode.B_ONLY && modelA == null) || (mode != DetectMode.A_ONLY && modelB == null)) {
            Text(
                if (modelA == null && mode != DetectMode.B_ONLY) "请先在模型管理中设置 Model A" else "请先在模型管理中设置 Model B",
                color = MaterialTheme.colorScheme.error
            )
        }

        // 执行检测
        Button(
            onClick = {
                vm.runSingleDetect(mode != DetectMode.B_ONLY, mode != DetectMode.A_ONLY)
            },
            enabled = st.bitmap != null && !st.busy &&
                (mode == DetectMode.B_ONLY || modelA != null) &&
                (mode == DetectMode.A_ONLY || modelB != null),
            modifier = Modifier.fillMaxWidth()
        ) {
            if (st.busy) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(Modifier.height(18.dp))
                    Text("推理中...")
                }
            } else {
                Text(
                    when (mode) {
                        DetectMode.A_ONLY -> "执行检测（仅 A）"
                        DetectMode.B_ONLY -> "执行检测（仅 B）"
                        DetectMode.COMPARE -> "执行双模型对比检测"
                    }
                )
            }
        }

        if (st.error.isNotBlank()) {
            Text(st.error, color = MaterialTheme.colorScheme.error)
        }

        // ---------- 结果展示 ----------
        st.bitmap?.let { src ->
            // 视图切换
            val tabs = buildList {
                add(ViewTab.ORIGINAL)
                if (st.hasGroundTruth) add(ViewTab.GROUND_TRUTH)
                if (st.resultA != null) add(ViewTab.MODEL_A)
                if (st.resultB != null) add(ViewTab.MODEL_B)
            }
            if (viewTab !in tabs) viewTab = ViewTab.ORIGINAL

            ScrollableTabRow(selectedTabIndex = tabs.indexOf(viewTab)) {
                tabs.forEach { t ->
                    Tab(
                        selected = viewTab == t,
                        onClick = { viewTab = t },
                        text = { Text(t.label) }
                    )
                }
            }

            // 视图位图（后台绘制避免阻塞 UI；keys 含 bitmap/线宽档位：变化后强制重绘）
            // 注意：绘制副本不可手动 recycle——Compose 绘制管线可能仍持有该位图的
            // 在途绘制帧引用（produceState 值更新前的过渡帧），提前 recycle 会导致
            // "Canvas: trying to use a recycled bitmap" 崩溃。交由 GC 管理。
            val displayBitmap by produceState<Bitmap?>(
                initialValue = null,
                src, viewTab, st.resultA, st.resultB, st.lineWidthScale
            ) {
                value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    runCatching {
                        val style = DetectionDrawer.Style(sizeScale = st.lineWidthScale)
                        when (viewTab) {
                            ViewTab.ORIGINAL -> src
                            ViewTab.GROUND_TRUTH ->
                                DetectionDrawer.drawGt(src, st.gtBoxes, style)
                            ViewTab.MODEL_A -> st.resultA?.let { r ->
                                DetectionDrawer.drawPredictions(
                                    src, r.matched,
                                    st.gtBoxes.filter { it.id in r.unmatchedGtIds },
                                    style, r.modelName
                                )
                            }
                            ViewTab.MODEL_B -> st.resultB?.let { r ->
                                DetectionDrawer.drawPredictions(
                                    src, r.matched,
                                    st.gtBoxes.filter { it.id in r.unmatchedGtIds },
                                    style, r.modelName
                                )
                            }
                        }
                    }.getOrNull()
                }
            }
            displayBitmap?.let { bmp ->
                ZoomableImage(
                    imageBitmap = bmp.asImageBitmap(),
                    contentDescription = viewTab.label,
                    modifier = Modifier.fillMaxWidth().height(320.dp)
                )
            }

            // 图例
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("GT", color = androidx.compose.ui.graphics.Color(0xFF1565C0))
                Text("TP", color = androidx.compose.ui.graphics.Color(0xFF2E7D32))
                Text("FP", color = androidx.compose.ui.graphics.Color(0xFFC62828))
                Text("FN(虚线)", color = androidx.compose.ui.graphics.Color(0xFFEF6C00))
            }

            // ---------- 指标对比表 ----------
            val rA = st.resultA?.takeIf { it.errorMessage.isBlank() }
            val rB = st.resultB?.takeIf { it.errorMessage.isBlank() }
            listOfNotNull(st.resultA, st.resultB).filter { it.errorMessage.isNotBlank() }.forEach {
                Text(it.modelName + "：" + it.errorMessage, color = MaterialTheme.colorScheme.error)
            }
            if (rA != null || rB != null) {
                InfoCard(title = "检测结果对比") {
                    MetricTable(
                        rows = buildList {
                            fun addRow(name: String, a: String?, b: String?) {
                                add(Triple(name, a, b))
                            }
                            if (st.hasGroundTruth) {
                                addRow("GT", rA?.eval?.gtCount?.toString(), rB?.eval?.gtCount?.toString())
                                addRow("Detections", rA?.eval?.detCount?.toString(), rB?.eval?.detCount?.toString())
                                addRow("TP", rA?.eval?.tp?.toString(), rB?.eval?.tp?.toString())
                                addRow("FP", rA?.eval?.fp?.toString(), rB?.eval?.fp?.toString())
                                addRow("FN", rA?.eval?.fn?.toString(), rB?.eval?.fn?.toString())
                                addRow(
                                    "Precision",
                                    rA?.eval?.precision?.let { "%.4f".format(it) } ?: "N/A",
                                    rB?.eval?.precision?.let { "%.4f".format(it) } ?: "N/A"
                                )
                                addRow(
                                    "Recall",
                                    rA?.eval?.recall?.let { "%.4f".format(it) } ?: "N/A",
                                    rB?.eval?.recall?.let { "%.4f".format(it) } ?: "N/A"
                                )
                                addRow(
                                    "F1-score",
                                    rA?.eval?.f1?.let { "%.4f".format(it) } ?: "N/A",
                                    rB?.eval?.f1?.let { "%.4f".format(it) } ?: "N/A"
                                )
                                addRow(
                                    "Mean matched IoU",
                                    rA?.eval?.meanMatchedIoU?.let { "%.4f".format(it) } ?: "N/A",
                                    rB?.eval?.meanMatchedIoU?.let { "%.4f".format(it) } ?: "N/A"
                                )
                            } else {
                                add(Triple("提示", "无真实标注：仅显示检测数量，不显示 TP/FP/FN 与精度指标", null))
                                addRow("Detections", rA?.detections?.size?.toString(), rB?.detections?.size?.toString())
                            }
                            addRow(
                                "Inference latency (ms)",
                                rA?.timing?.inferenceMs?.let { "%.2f".format(it) },
                                rB?.timing?.inferenceMs?.let { "%.2f".format(it) }
                            )
                            addRow(
                                "Pipeline latency (ms)",
                                rA?.timing?.pipelineMs?.let { "%.2f".format(it) },
                                rB?.timing?.pipelineMs?.let { "%.2f".format(it) }
                            )
                        },
                        headerA = rA?.modelName ?: "Model A",
                        headerB = rB?.modelName ?: "Model B"
                    )
                }
            }

            // ---------- 导出 ----------
            InfoCard(title = "导出原始分辨率 PNG") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = st.hasGroundTruth, modifier = Modifier.weight(1f),
                        onClick = { exportGt.launch("ground_truth.png") }) { Text("GT") }
                    OutlinedButton(enabled = rA != null, modifier = Modifier.weight(1f),
                        onClick = { exportA.launch("model_A.png") }) { Text("A") }
                    OutlinedButton(enabled = rB != null, modifier = Modifier.weight(1f),
                        onClick = { exportB.launch("model_B.png") }) { Text("B") }
                }
                OutlinedButton(enabled = rA != null && rB != null, modifier = Modifier.fillMaxWidth(),
                    onClick = { exportCmp.launch("comparison.png") }) {
                    Text("导出 A / B 对比图")
                }
            }
        }
    }

    // 数据集图片选择弹窗（基础 Dialog + Surface：约束可控，列表无 key 冲突风险）
    if (showImagePicker) {
        val images = dataset?.images ?: emptyList()
        val scanning by vm.datasetScanning.collectAsState()
        Dialog(onDismissRequest = { showImagePicker = false }) {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp
            ) {
                Column(Modifier.fillMaxWidth().heightIn(max = 560.dp)) {
                    Text(
                        if (scanning) "正在扫描数据集..." else "选择测试图片（${images.size} 张）",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                    )
                    if (images.isEmpty()) {
                        Text(
                            if (scanning) "扫描完成后即可选择图片"
                            else "数据集中没有可用图片。请先在首页或批量评测页选择数据集目录。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)
                        )
                    } else {
                        LazyColumn(
                            Modifier.fillMaxWidth().weight(1f),
                            contentPadding = PaddingValues(
                                start = 8.dp, end = 8.dp, bottom = 8.dp
                            )
                        ) {
                            items(images) { img ->
                                TextButton(
                                    onClick = {
                                        showImagePicker = false
                                        vm.setDetectImage(
                                            Uri.parse(img.imageUri), img.imageId, true
                                        )
                                    }
                                ) {
                                    Column(Modifier.fillMaxWidth()) {
                                        Text(
                                            img.displayName,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1
                                        )
                                        Text(
                                            when (img.labelStatus) {
                                                LabelStatus.MATCHED -> "标签已匹配"
                                                LabelStatus.MISSING -> "缺失标签"
                                                LabelStatus.EMPTY -> "空标签（背景图）"
                                                LabelStatus.INVALID -> "标签异常"
                                            },
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                }
                            }
                        }
                    }
                    TextButton(
                        onClick = { showImagePicker = false },
                        modifier = Modifier.align(Alignment.End).padding(8.dp)
                    ) { Text("关闭") }
                }
            }
        }
    }
}

@Composable
private fun MetricTable(rows: List<Triple<String, String?, String?>>, headerA: String, headerB: String) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth()) {
            Text(
                "指标",
                Modifier.weight(1.2f),
                style = MaterialTheme.typography.labelLarge
            )
            Text(headerA, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            Text(headerB, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
        }
        rows.forEach { (name, a, b) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                Text(
                    name,
                    Modifier.weight(1.2f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(a ?: "-", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                Text(b ?: "-", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

private fun appContextResolve(vm: AppViewModel) =
    vm.getApplication<android.app.Application>()