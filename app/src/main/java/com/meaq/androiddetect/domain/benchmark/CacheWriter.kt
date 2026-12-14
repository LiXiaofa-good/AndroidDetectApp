package com.meaq.androiddetect.domain.benchmark

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * 轮次粒度缓存：每轮完成后全量写入实验记录（位于推理计时区间之外）。
 * 进程异常终止后，已完成的原始记录可从缓存恢复并导出。
 */
@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
object CacheWriter {

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }

    @Serializable
    data class CachedRecord(
        val modelId: Long,
        val modelName: String,
        val modelSha256: String,
        val runId: Int,
        val imageId: String,
        val imageName: String,
        val imageOrder: Int,
        val isWarmup: Boolean,
        val decodeMs: Double,
        val preprocessMs: Double,
        val inferenceMs: Double,
        val postprocessMs: Double,
        val pipelineMs: Double,
        val totalMs: Double,
        val detectionCount: Int,
        val success: Boolean,
        val errorMessage: String,
        val timestamp: Long,
        val thermalStatus: String,
        val imageWidth: Int,
        val imageHeight: Int,
        /** 每框 [x1, y1, x2, y2, classId, confidence] */
        val boxes: List<List<Double>>
    )

    @Serializable
    data class CachedExperiment(
        val experimentId: String,
        val startedAt: Long,
        val savedAt: Long,
        val status: String,
        val records: List<CachedRecord>,
        val errorCount: Int
    )

    private fun file(context: Context, id: String) =
        File(context.filesDir, "experiments/$id.json")

    fun save(context: Context, experiment: BenchmarkExperiment) =
        saveTo(file(context, experiment.experimentId), experiment)

    // 同目录原子替换，中断或磁盘写满时保留上一轮的可读记录。
    internal fun saveTo(target: File, experiment: BenchmarkExperiment) {
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, target.name + ".tmp")
        try {
            temp.outputStream().buffered().use {
                json.encodeToStream(BenchmarkExperiment.serializer(), experiment, it)
            }
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }

    internal fun readFrom(target: File): BenchmarkExperiment =
        target.inputStream().buffered().use { json.decodeFromStream(BenchmarkExperiment.serializer(), it) }

    fun restore(context: Context, id: String): BenchmarkExperiment? =
        file(context, id).takeIf { it.exists() }?.let { readFrom(it) }?.also {
            check(it.experimentId == id) { "实验编号不匹配" }
        }

    fun legacyFile(context: Context, id: String) = File(context.cacheDir, "benchmark_cache/$id.json")

    fun readLegacy(file: File): CachedExperiment =
        file.inputStream().buffered().use { json.decodeFromStream(CachedExperiment.serializer(), it) }
}
