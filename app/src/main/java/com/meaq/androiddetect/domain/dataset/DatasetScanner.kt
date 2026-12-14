package com.meaq.androiddetect.domain.dataset

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.meaq.androiddetect.data.model.DatasetCheckResult
import com.meaq.androiddetect.data.model.DatasetImage
import com.meaq.androiddetect.data.model.LabelStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 数据集扫描器：
 * 遍历图片目录（含子目录，按相对路径唯一标识），匹配同名标签文件，
 * 解析 YOLO 归一化标注并做质量检查。
 */
class DatasetScanner(private val context: Context) {

    companion object {
        val SUPPORTED_IMAGE_EXTS = setOf("jpg", "jpeg", "png", "bmp", "webp")
        const val LABEL_EXT = "txt"
        /** 目录遍历深度上限（防误选存储根目录导致超长扫描） */
        const val MAX_SCAN_DEPTH = 6
        /** 单次扫描文件总量上限 */
        const val MAX_SCAN_FILES = 20_000
    }

    /** 递归收集目录下所有文件的 (相对路径含文件名, DocumentFile)；限制深度与总量防误选超大型目录 */
    private fun collectFiles(
        root: DocumentFile,
        prefix: String,
        out: MutableList<Pair<String, DocumentFile>>,
        depth: Int = 0
    ) {
        if (depth > MAX_SCAN_DEPTH || out.size > MAX_SCAN_FILES) return
        root.listFiles().forEach { file ->
            if (out.size > MAX_SCAN_FILES) return
            val name = file.name ?: return@forEach
            if (file.isDirectory) {
                collectFiles(file, "$prefix$name/", out, depth + 1)
            } else {
                // 相对路径 = prefix + 文件名（此前误存 prefix 导致所有文件 rel 为空、匹配全失败）
                out.add("$prefix$name" to file)
            }
        }
    }

    /**
     * 扫描图片目录与标签目录。
     * 注意：必须直接传入 DocumentFile（而非子目录 Uri）——
     * DocumentFile.fromTreeUri() 对子目录 URI 总是返回树根，会导致
     * 图片与标签的相对路径前缀不一致而全部匹配失败。
     * @param imagesDir 图片根目录（DocumentFile 实例）
     * @param labelsDir 标签根目录（可为 null 表示无标签目录）
     */
    suspend fun scan(imagesDir: DocumentFile?, labelsDir: DocumentFile?): DatasetCheckResult =
        withContext(Dispatchers.IO) {
            val imagesRoot = imagesDir ?: return@withContext emptyResult()

            val imageFiles = mutableListOf<Pair<String, DocumentFile>>()
            collectFiles(imagesRoot, "", imageFiles)

            var unsupportedCount = 0
            val supportedImages = imageFiles.filterNotNullMap { (rel, file) ->
                val ext = rel.substringAfterLast('.', "").lowercase()
                when {
                    ext in SUPPORTED_IMAGE_EXTS -> rel to file
                    ext == LABEL_EXT -> null          // 标签文件误放在图片目录，忽略
                    else -> {
                        unsupportedCount++
                        null
                    }
                }
            }

            // 标签文件按相对路径主干索引
            val labelMap = HashMap<String, DocumentFile>()
            var labelFileCount = 0
            labelsDir?.let { root ->
                val labelFiles = if (root.uri == imagesRoot.uri) imageFiles
                    else mutableListOf<Pair<String, DocumentFile>>().also { collectFiles(root, "", it) }
                labelFiles.forEach { (rel, file) ->
                    val ext = rel.substringAfterLast('.', "").lowercase()
                    if (ext == LABEL_EXT) {
                        labelFileCount++
                        labelMap[rel.substringBeforeLast('.').lowercase()] = file
                    }
                }
            }

            // 相对路径主干冲突检测（不同子目录同名主干）
            val stemCount = HashMap<String, Int>()
            supportedImages.forEach { (rel, _) ->
                val stem = rel.substringBeforeLast('.').lowercase()
                stemCount[stem] = (stemCount[stem] ?: 0) + 1
            }
            val duplicateConflicts = stemCount.values.count { it > 1 }

            val images = ArrayList<DatasetImage>(supportedImages.size)
            var missing = 0
            var empty = 0
            var invalid = 0
            var matched = 0
            var totalGt = 0
            var decodeFailed = 0

            supportedImages.sortedBy { it.first.lowercase() }.forEach { (rel, file) ->
                val stem = rel.substringBeforeLast('.').lowercase()
                // 仅同名冲突的主干不做错误关联（按缺失处理），其余正常匹配
                val stemIsConflicting = (stemCount[stem] ?: 0) > 1
                val labelFile = if (stemIsConflicting) null else labelMap[stem]
                var status = LabelStatus.MISSING
                var labelUri: String? = null
                var labelText: String? = null
                var gtCount: Int? = null
                if (labelFile != null) {
                    labelUri = labelFile.uri.toString()
                    status = LabelStatus.MATCHED
                    matched++
                } else {
                    missing++
                }

                // 解码获取尺寸（仅 bounds，不加载像素）
                var w = 0
                var h = 0
                runCatching {
                    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    context.contentResolver.openInputStream(file.uri)?.use { ins ->
                        BitmapFactory.decodeStream(ins, null, opts)
                        w = opts.outWidth
                        h = opts.outHeight
                    }
                }
                if (w <= 0 || h <= 0) {
                    decodeFailed++
                }

                if (status == LabelStatus.MATCHED) {
                    // 预读标签内容分类（empty/invalid/matched）
                    val content = runCatching {
                        context.contentResolver.openInputStream(labelFile!!.uri)
                            ?.bufferedReader()?.use { it.readText().removePrefix("\uFEFF") }
                    }.getOrNull()
                    when {
                        content == null -> { status = LabelStatus.INVALID; invalid++; matched-- }
                        content.isBlank() -> {
                            status = LabelStatus.EMPTY
                            labelText = ""
                            gtCount = 0
                            empty++
                            matched--
                        }
                        else -> {
                            val parsed = YoloLabelParser.parse(content, w, h)
                            if (parsed.invalidLines.isNotEmpty()) {
                                status = LabelStatus.INVALID
                                invalid++
                                matched--
                            } else {
                                labelText = content
                                gtCount = parsed.boxes.size
                                totalGt += parsed.boxes.size
                            }
                        }
                    }
                }

                images.add(
                    DatasetImage(
                        imageId = rel,
                        relativePath = rel,
                        displayName = rel.substringAfterLast('/'),
                        imageUri = file.uri.toString(),
                        labelUri = labelUri,
                        labelStatus = status, labelText = labelText, gtCount = gtCount
                    )
                )
            }

            DatasetCheckResult(
                imageCount = images.size,
                labelFileCount = labelFileCount,
                matchedCount = matched,
                missingLabelCount = missing,
                emptyLabelCount = empty,
                invalidLabelCount = invalid,
                totalGtBoxes = totalGt,
                decodeFailedCount = decodeFailed,
                duplicateConflictCount = duplicateConflicts,
                unsupportedFileCount = unsupportedCount,
                images = images
            )
        }

    private fun emptyResult() = DatasetCheckResult(
        imageCount = 0, labelFileCount = 0, matchedCount = 0, missingLabelCount = 0,
        emptyLabelCount = 0, invalidLabelCount = 0, totalGtBoxes = 0, decodeFailedCount = 0,
        duplicateConflictCount = 0, unsupportedFileCount = 0
    )

    /** 读取指定图片的标签框（像素坐标） */
    suspend fun loadGtBoxes(
        image: DatasetImage,
        imageWidth: Int,
        imageHeight: Int
    ): Pair<List<com.meaq.androiddetect.data.model.GtBox>, List<String>> =
        withContext(Dispatchers.IO) {
            val content = image.labelText ?: runCatching {
                image.labelUri?.let { uri ->
                    context.contentResolver.openInputStream(Uri.parse(uri))?.bufferedReader()?.use { it.readText() }
                }
            }.getOrNull() ?: return@withContext emptyList<com.meaq.androiddetect.data.model.GtBox>() to
                listOf("标签无法读取")
            val result = YoloLabelParser.parse(content, imageWidth, imageHeight)
            result.boxes to result.invalidLines
        }

    private inline fun <T, R> List<T>.filterNotNullMap(f: (T) -> R?): List<R> {
        val out = ArrayList<R>()
        for (item in this) f(item)?.let { out.add(it) }
        return out
    }
}