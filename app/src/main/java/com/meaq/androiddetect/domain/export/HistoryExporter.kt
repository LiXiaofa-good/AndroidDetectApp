package com.meaq.androiddetect.domain.export

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import com.meaq.androiddetect.data.db.ExperimentEntity
import com.meaq.androiddetect.data.model.*
import com.meaq.androiddetect.domain.benchmark.*
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 每个实验独立导出，不向公共目录复制包含其他实验和模型路径的整个数据库。 */
object HistoryExporter {
    class ZipTarget(private val zip: ZipOutputStream, private val id: String) : DataExporter.Target {
        override fun write(path: String, mime: String, block: (OutputStream) -> Unit) {
            zip.putNextEntry(ZipEntry("$id/$path"))
            block(zip)
            zip.closeEntry()
        }
    }

    class FolderTarget(private val context: Context, root: Uri, id: String) : DataExporter.Target {
        private val dir = DocumentFile.fromTreeUri(context, root)?.createDirectory(id)
            ?: error("无法创建实验目录，请另选可写文件夹")
        private val dirs = mutableMapOf("" to dir)
        val uri get() = dir.uri

        override fun write(path: String, mime: String, block: (OutputStream) -> Unit) {
            var parent = dir
            var key = ""
            for (part in path.split('/').dropLast(1)) {
                key += "/$part"
                parent = dirs.getOrPut(key) { parent.createDirectory(part) ?: error("无法创建 $key") }
            }
            val file = parent.createFile(mime, path.substringAfterLast('/')) ?: error("无法创建 $path")
            try {
                val out = context.contentResolver.openOutputStream(file.uri, "w") ?: error("无法写入 $path")
                out.buffered().use(block)
            } catch (e: Exception) {
                file.delete()
                throw e
            }
        }
    }

    /** Android 10+ 先写入待发布文件，关闭 ZIP 后才可见。重复导出保留原文件。 */
    fun download(context: Context, id: String, block: (DataExporter.Target) -> Unit): Uri {
        check(Build.VERSION.SDK_INT >= 29)
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "$id.zip")
            put(MediaStore.Downloads.MIME_TYPE, "application/zip")
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/AndroidDetect/")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("无法创建下载文件，请改用自选目录")
        try {
            val stream = resolver.openOutputStream(uri, "w") ?: error("下载目录不可写")
            ZipOutputStream(stream.buffered()).use { block(ZipTarget(it, id)) }
            val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            check(resolver.update(uri, done, null, null) > 0) { "下载文件发布失败" }
            return uri
        } catch (e: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    fun export(context: Context, entity: ExperimentEntity, target: DataExporter.Target, images: Boolean): String {
        val id = entity.experimentId
        val saved = runCatching { CacheWriter.restore(context, id) }
        val experiment = saved.getOrNull()
        val report = runCatching {
            DataExporter.json.decodeFromString(ReportBuilder.ReportData.serializer(), entity.reportJson)
        }.getOrNull()
        if (experiment != null) {
            if (experiment.status == "RUNNING") experiment.status = "INTERRUPTED"
            val metadata = report?.takeIf { it.experimentId == id && it.status == experiment.status }
                ?: ReportBuilder.build(experiment)
            DataExporter.exportAll(context, target, experiment, metadata, images)
            return when (experiment.status) {
                "COMPLETED" -> ""
                else -> "仅含已保存记录（${experiment.status}）"
            }
        }

        // 旧版数据库和引擎各自生成编号，跨秒时以报告内部编号对应缓存。
        val cacheId = report?.experimentId ?: id
        val file = CacheWriter.legacyFile(context, cacheId)
        val cache = runCatching { CacheWriter.readLegacy(file) }.getOrNull()
            ?.takeIf { it.experimentId == cacheId }
        if (report != null && report.modelA != null) {
            val restored = fromLegacy(report, cache)
            DataExporter.exportAll(context, target, restored, report, false, legacy = true)
        } else if (entity.reportJson.isNotBlank()) {
            target.write("report.json", "application/json") { it.write(entity.reportJson.toByteArray()) }
        } else if (cache == null) {
            error(saved.exceptionOrNull()?.message ?: "该实验没有已保存的报告或逐图记录")
        }
        if (cache != null) target.write("records_cache.json", "application/json") { out ->
            file.inputStream().use { it.copyTo(out) }
        }
        val note = if (cache == null || cache.records.isEmpty()) "仅有报告汇总，逐图记录不可用"
            else "已恢复旧版缓存，缺少原始标签快照，无法还原逐图匹配和图片"
        target.write("RESTORE_NOTICE.txt", "text/plain") { it.write(note.toByteArray()) }
        return note
    }

    internal fun fromLegacy(report: ReportBuilder.ReportData, cache: CacheWriter.CachedExperiment?): BenchmarkExperiment {
        fun model(m: ReportBuilder.ModelDto) = ModelInfo(m.id, m.name, "", "", sha256 = m.sha256)
        val dev = report.device
        val records = cache?.records.orEmpty().map { r ->
            ImageResult(r.modelId, r.modelName, r.modelSha256, r.runId, r.imageId, r.imageName,
                r.imageOrder, r.isWarmup, TimingRecord(r.decodeMs, r.preprocessMs, r.inferenceMs,
                    r.postprocessMs, r.pipelineMs, r.totalMs),
                r.boxes.map { b -> DetectionBox(b[0].toFloat(), b[1].toFloat(), b[2].toFloat(),
                    b[3].toFloat(), b[4].toInt(), b[5].toFloat()) },
                r.success, r.errorMessage, r.timestamp, r.thermalStatus, r.imageWidth, r.imageHeight)
        }
        return BenchmarkExperiment(report.experimentId, report.config.copy(enableGtMatching = false),
            DeviceInfo(dev.brand, dev.model, dev.soc, dev.androidVersion, 0, 0, 0, 0, dev.ortVersion, dev.appVersion),
            model(requireNotNull(report.modelA)), report.modelB?.let { model(it) },
            records.distinctBy { it.imageId }.map {
                DatasetImage(it.imageId, it.imageId, it.imageName, "", null, LabelStatus.MISSING)
            }, report.startedAt, records.toMutableList(),
            records.filterNot { it.success }.map {
                ErrorEntry("LEGACY", it.modelId, it.modelName, it.imageId, it.errorMessage, it.timestamp)
            }.toMutableList(), finishedAt = report.finishedAt, status = report.status)
    }
}
