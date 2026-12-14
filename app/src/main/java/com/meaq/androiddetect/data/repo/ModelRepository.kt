package com.meaq.androiddetect.data.repo

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.meaq.androiddetect.data.db.AppDatabase
import com.meaq.androiddetect.data.db.ModelEntity
import com.meaq.androiddetect.data.model.ModelInfo
import com.meaq.androiddetect.data.model.ModelStatus
import com.meaq.androiddetect.data.model.OutputFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * 模型仓库：从 SAF 导入 ONNX 文件到 App 内部存储、
 * 计算 SHA-256、维护模型元信息记录（Room）。
 */
class ModelRepository(private val context: Context) {

    private val dao = AppDatabase.get(context).modelDao()
    private val modelsDir: File
        get() = File(context.filesDir, "models").apply { mkdirs() }

    val modelsFlow: Flow<List<ModelInfo>> =
        dao.observeAll().map { list -> list.map { it.toInfo() } }

    /**
     * 从 SAF Uri 导入模型：流式复制到内部存储并同步计算 SHA-256。
     * 返回导入后的 ModelInfo（ONNX 节点信息需后续 probe 填充）。
     */
    suspend fun importModel(uri: Uri, displayName: String?): Result<ModelInfo> =
        withContext(Dispatchers.IO) {
            runCatching {
                val resolver = context.contentResolver
                val originalName = queryDisplayName(uri)
                    ?: "model_${System.currentTimeMillis()}.onnx"
                val target = File(modelsDir, "model_${System.currentTimeMillis()}.onnx")
                val sha = MessageDigest.getInstance("SHA-256")
                var size = 0L
                resolver.openInputStream(uri).use { input ->
                    requireNotNull(input) { "无法读取所选文件：$uri" }
                    target.outputStream().use { out ->
                        val buf = ByteArray(1 shl 16)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            sha.update(buf, 0, n)
                            out.write(buf, 0, n)
                            size += n
                        }
                    }
                }
                val shaHex = sha.digest().joinToString("") { "%02x".format(it) }
                val entity = ModelEntity(
                    displayName = displayName ?: originalName.removeSuffix(".onnx"),
                    originalFileName = originalName,
                    localPath = target.absolutePath,
                    fileSizeBytes = size,
                    sha256 = shaHex,
                    importedAt = System.currentTimeMillis()
                )
                val id = dao.insert(entity)
                entity.copy(id = id).toInfo()
            }
        }

    /** 更新 ONNX 探测得到的元信息（输入输出节点、形状、类型、解析方式等） */
    suspend fun updateModelMeta(info: ModelInfo) {
        dao.update(info.toEntity())
    }

    suspend fun updateLoadState(
        id: Long,
        status: ModelStatus,
        backend: String,
        threads: Int,
        loadTimeMs: Double,
        error: String
    ) {
        val entity = dao.getById(id) ?: return
        dao.update(
            entity.copy(
                status = status.name,
                backend = backend,
                threads = threads,
                loadTimeMs = loadTimeMs,
                lastError = error
            )
        )
    }

    suspend fun rename(id: Long, name: String) {
        val entity = dao.getById(id) ?: return
        dao.update(entity.copy(displayName = name))
    }

    suspend fun setOutputFormat(id: Long, format: OutputFormat, hint: String, numClasses: Int) {
        val entity = dao.getById(id) ?: return
        dao.update(
            entity.copy(
                outputFormat = format.name,
                outputFormatHint = hint,
                numClassesHint = numClasses
            )
        )
    }

    /** 删除模型记录及 App 内部副本 */
    suspend fun deleteModel(id: Long): Boolean {
        val entity = dao.getById(id) ?: return false
        return runCatching {
            File(entity.localPath).delete()
            dao.deleteById(entity.id)
        }.isSuccess
    }

    suspend fun getModel(id: Long): ModelInfo? = dao.getById(id)?.toInfo()

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        var name: String? = null
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) name = c.getString(idx)
        }
        name
    }.getOrNull()
}

internal fun ModelEntity.toInfo() = ModelInfo(
    id = id,
    displayName = displayName,
    originalFileName = originalFileName,
    localPath = localPath,
    fileSizeBytes = fileSizeBytes,
    sha256 = sha256,
    inputNodeName = inputNodeName,
    outputNodeName = outputNodeName,
    inputShape = inputShape,
    outputShape = outputShape,
    inputType = inputType,
    outputType = outputType,
    outputFormat = runCatching { OutputFormat.valueOf(outputFormat) }
        .getOrDefault(OutputFormat.AUTO),
    outputFormatHint = outputFormatHint,
    fixedInputSize = fixedInputSize,
    numClassesHint = numClassesHint,
    loadTimeMs = loadTimeMs,
    backend = backend,
    threads = threads,
    status = runCatching { ModelStatus.valueOf(status) }
        .getOrDefault(ModelStatus.NOT_LOADED),
    lastError = lastError,
    importedAt = importedAt
)

internal fun ModelInfo.toEntity() = ModelEntity(
    id = id,
    displayName = displayName,
    originalFileName = originalFileName,
    localPath = localPath,
    fileSizeBytes = fileSizeBytes,
    sha256 = sha256,
    inputNodeName = inputNodeName,
    outputNodeName = outputNodeName,
    inputShape = inputShape,
    outputShape = outputShape,
    inputType = inputType,
    outputType = outputType,
    outputFormat = outputFormat.name,
    outputFormatHint = outputFormatHint,
    fixedInputSize = fixedInputSize,
    numClassesHint = numClassesHint,
    loadTimeMs = loadTimeMs,
    backend = backend,
    threads = threads,
    status = status.name,
    lastError = lastError,
    importedAt = importedAt
)