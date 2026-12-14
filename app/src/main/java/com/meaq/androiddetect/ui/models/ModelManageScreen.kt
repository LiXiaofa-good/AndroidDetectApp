package com.meaq.androiddetect.ui.models

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.meaq.androiddetect.data.model.ModelInfo
import com.meaq.androiddetect.data.model.OutputFormat
import com.meaq.androiddetect.ui.AppViewModel
import com.meaq.androiddetect.ui.components.LabeledRow
import com.meaq.androiddetect.ui.home.formatBytes
import com.meaq.androiddetect.ui.home.formatTime

/** 模型管理：导入 / 列表 / A B 指派 / 重命名 / 输出格式 / 兼容性测试 / 删除 */
@Composable
fun ModelManageScreen(vm: AppViewModel) {
    val models by vm.models.collectAsState()
    val modelAId by vm.modelAId.collectAsState()
    val modelBId by vm.modelBId.collectAsState()

    val pickModel = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let { vm.importModel(it) } }

    var renameTarget by remember { mutableStateOf<ModelInfo?>(null) }
    var formatTarget by remember { mutableStateOf<ModelInfo?>(null) }
    var deleteTarget by remember { mutableStateOf<ModelInfo?>(null) }

    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("模型管理", style = MaterialTheme.typography.headlineSmall)
            Button(onClick = { pickModel.launch(arrayOf("*/*")) }) { Text("导入 .onnx 模型") }
        }
        Text(
            "支持导入多个 ONNX 模型（yolo11n.onnx、meaq_yolo.onnx 等）。" +
                "模型文件名不固定，输出格式以节点探测与手动指定为准。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 8.dp)
        )

        Row(
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = { vm.swapModels() },
                enabled = modelAId > 0 && modelBId > 0,
                modifier = Modifier.weight(1f)
            ) { Text("交换 A / B") }
        }

        if (models.isEmpty()) {
            Text(
                "暂无模型。点击右上角\"导入 .onnx 模型\"从手机存储选择文件。",
                modifier = Modifier.padding(vertical = 32.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(top = 8.dp)
            ) {
                items(models, key = { it.id }) { m ->
                    ModelCard(
                        model = m,
                        isA = m.id == modelAId,
                        isB = m.id == modelBId,
                        onSetA = { vm.setModelA(m.id) },
                        onSetB = { vm.setModelB(m.id) },
                        onRename = { renameTarget = m },
                        onFormat = { formatTarget = m },
                        onTest = { vm.testModelCompatibility(m.id) },
                        onDelete = { deleteTarget = m }
                    )
                }
            }
        }
    }

    // 重命名对话框
    renameTarget?.let { target ->
        var name by remember(target.id) { mutableStateOf(target.displayName) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("修改模型显示名称") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("显示名称") }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (name.isNotBlank()) vm.renameModel(target.id, name.trim())
                    renameTarget = null
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("取消") } }
        )
    }

    // 输出格式对话框（手动指定，解决歧义）
    formatTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { formatTarget = null },
            title = { Text("指定输出解析方式") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "自动检测：${target.outputFormatHint.ifEmpty { "未检测" }}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    HorizontalDivider()
                    OutputFormat.entries.forEach { f ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(formatLabel(f), style = MaterialTheme.typography.bodyMedium)
                            Checkbox(
                                checked = target.outputFormat == f,
                                onCheckedChange = {
                                    vm.setModelOutputFormat(target.id, f)
                                    formatTarget = null
                                }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { formatTarget = null }) { Text("关闭") }
            }
        )
    }

    // 删除确认
    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除模型") },
            text = {
                Text("将删除\"${target.displayName}\"的记录及 App 内部副本（${formatBytes(target.fileSizeBytes)}）。此操作不可恢复。")
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteModel(target.id)
                    deleteTarget = null
                }) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("取消") } }
        )
    }
}

private fun formatLabel(f: OutputFormat): String = when (f) {
    OutputFormat.AUTO -> "自动识别（存在歧义时需手动确认）"
    OutputFormat.RAW_YOLO -> "Raw YOLO 输出 [1,4+C,N]（YOLO11 导出，无 objectness）"
    OutputFormat.RAW_YOLO_WITH_OBJECTNESS -> "带 Objectness 输出 [1,5+C,N]（YOLOv5 风格）"
    OutputFormat.NMS_DONE -> "已包含 NMS 输出 [1,N,6]（不再执行 NMS）"
    OutputFormat.CUSTOM -> "自定义解析"
}

@Composable
private fun ModelCard(
    model: ModelInfo,
    isA: Boolean,
    isB: Boolean,
    onSetA: () -> Unit,
    onSetB: () -> Unit,
    onRename: () -> Unit,
    onFormat: () -> Unit,
    onTest: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (isA || isB) {
                MaterialTheme.colorScheme.secondaryContainer
            } else {
                MaterialTheme.colorScheme.surface
            }
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(model.displayName, style = MaterialTheme.typography.titleMedium)
                Row {
                    if (isA) Text(
                        "Model A",
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelLarge
                    )
                    if (isA && isB) Text("  ")
                    if (isB) Text(
                        "Model B",
                        color = MaterialTheme.colorScheme.tertiary,
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
            LabeledRow("原始文件名", model.originalFileName)
            LabeledRow("文件大小", formatBytes(model.fileSizeBytes))
            LabeledRow("SHA-256", model.sha256.take(16) + "…")
            LabeledRow("输入节点 / 类型", "${model.inputNodeName.ifEmpty { "-" }} / ${model.inputType.ifEmpty { "-" }}")
            LabeledRow("输入张量形状", model.inputShape.ifEmpty { "-" })
            LabeledRow("输出节点 / 类型", "${model.outputNodeName.ifEmpty { "-" }} / ${model.outputType.ifEmpty { "-" }}")
            LabeledRow("输出张量形状", model.outputShape.ifEmpty { "-" })
            LabeledRow(
                "输出解析方式",
                formatLabel(model.outputFormat).substringBefore("（").substringBefore(" [")
            )
            if (model.outputFormatHint.isNotBlank()) {
                Text(
                    "提示：${model.outputFormatHint}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (model.outputFormat == OutputFormat.AUTO) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
            if (model.fixedInputSize > 0) {
                LabeledRow("固定输入尺寸", "${model.fixedInputSize}×${model.fixedInputSize}")
            } else {
                LabeledRow("输入尺寸", "动态输入")
            }
            LabeledRow("模型加载时间", if (model.loadTimeMs > 0) "%.1f ms".format(model.loadTimeMs) else "-")
            LabeledRow("推理后端", model.backend.ifEmpty { "未测试" })
            LabeledRow("线程数", if (model.threads > 0) "${model.threads}" else "-")
            LabeledRow("导入时间", formatTime(model.importedAt))
            if (model.lastError.isNotBlank()) {
                Text(
                    "错误：${model.lastError}",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(onClick = onSetA, modifier = Modifier.weight(1f)) {
                    Text(if (isA) "✓ 基线模型" else "设为基线(A)")
                }
                OutlinedButton(onClick = onSetB, modifier = Modifier.weight(1f)) {
                    Text(if (isB) "✓ 待测模型" else "设为待测(B)")
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(onClick = onTest, modifier = Modifier.weight(1f)) { Text("兼容性测试") }
                OutlinedButton(onClick = onFormat, modifier = Modifier.weight(1f)) { Text("输出格式") }
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(onClick = onRename, modifier = Modifier.weight(1f)) { Text("重命名") }
                OutlinedButton(onClick = onDelete, modifier = Modifier.weight(1f)) { Text("删除") }
            }
        }
    }
}