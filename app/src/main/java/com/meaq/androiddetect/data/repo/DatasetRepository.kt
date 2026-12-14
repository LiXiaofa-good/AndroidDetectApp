package com.meaq.androiddetect.data.repo

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.meaq.androiddetect.data.datastore.SettingsRepository
import com.meaq.androiddetect.data.model.DatasetCheckResult
import com.meaq.androiddetect.data.model.DatasetImage
import com.meaq.androiddetect.data.model.GtBox
import com.meaq.androiddetect.domain.dataset.DatasetScanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withContext

/**
 * 数据集仓库：
 * 模式一 —— 选择数据集根目录，自动识别 images/test 与 labels/test；
 * 模式二 —— 分别手动选择图片目录与标签目录。
 * 均通过 SAF 持久化 URI 权限，重启后恢复。
 */
class DatasetRepository(
    private val context: Context,
    private val settings: SettingsRepository
) {
    private val scanner = DatasetScanner(context)

    var lastScanResult: DatasetCheckResult? = null
        private set

    /**
     * 当前生效的图片目录与标签目录（DocumentFile 实例）。
     * 注意：不能保存子目录 Uri 后再用 fromTreeUri() 解析——
     * fromTreeUri 对子目录 URI 总是返回树根，会导致扫描根错位。
     */
    var effectiveImagesDir: DocumentFile? = null
        private set
    var effectiveLabelsDir: DocumentFile? = null
        private set

    /** 兼容旧引用：当前是否已配置图片目录 */
    val hasImagesDir: Boolean get() = effectiveImagesDir != null

    /** 模式一：从数据集根目录自动识别 images/test、labels/test */
    suspend fun setDatasetRoot(rootUri: Uri): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                takePersistablePermission(rootUri)
                val root = DocumentFile.fromTreeUri(context, rootUri)
                    ?: error("无法访问所选目录")
                check(root.canRead()) { "目录权限已失效，请重新选择" }
                val images = findSubDir(root, "images")
                val labels = findSubDir(root, "labels")
                val imagesTest = images?.let { findSubDir(it, "test") ?: it } ?: root
                val labelsTest = labels?.let { findSubDir(it, "test") ?: it }
                    ?: if (images == null) root else null
                settings.saveDatasetDirs(rootUri.toString(), "", "")
                effectiveImagesDir = imagesTest
                effectiveLabelsDir = labelsTest
            }
        }

    /** 模式二：分别指定图片目录与标签目录（SAF tree 直接指向所选目录，fromTreeUri 正确） */
    suspend fun setSeparateDirs(imagesUri: Uri, labelsUri: Uri): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                takePersistablePermission(imagesUri)
                takePersistablePermission(labelsUri)
                val images = DocumentFile.fromTreeUri(context, imagesUri)
                    ?.takeIf { it.canRead() } ?: error("无法访问图片目录，请重新授权")
                val labels = DocumentFile.fromTreeUri(context, labelsUri)
                    ?.takeIf { it.canRead() } ?: error("无法访问标签目录，请重新授权")
                settings.saveDatasetDirs("", imagesUri.toString(), labelsUri.toString())
                effectiveImagesDir = images
                effectiveLabelsDir = labels
            }
        }

    /** 从持久化配置恢复目录（App 重启后调用） */
    suspend fun restoreFromSettings(): Boolean = withContext(Dispatchers.IO) {
        val datasetRoot = settings.datasetTreeUriFlow.firstOrNull()
        val imagesUriStr = settings.imagesTreeUriFlow.firstOrNull()
        val labelsUriStr = settings.labelsTreeUriFlow.firstOrNull()
        when {
            !datasetRoot.isNullOrBlank() -> {
                setDatasetRoot(Uri.parse(datasetRoot)).getOrThrow()
                true
            }
            !imagesUriStr.isNullOrBlank() && !labelsUriStr.isNullOrBlank() -> {
                setSeparateDirs(Uri.parse(imagesUriStr), Uri.parse(labelsUriStr)).getOrThrow()
                true
            }
            else -> false
        }
    }

    /** 扫描数据集并缓存结果 */
    suspend fun scan(): Result<DatasetCheckResult> = withContext(Dispatchers.IO) {
        runCatching {
            val images = effectiveImagesDir ?: error("尚未选择图片目录")
            val result = scanner.scan(images, effectiveLabelsDir)
            lastScanResult = result
            result
        }
    }

    suspend fun loadGtBoxes(
        image: DatasetImage,
        width: Int,
        height: Int
    ): Pair<List<GtBox>, List<String>> =
        scanner.loadGtBoxes(image, width, height)

    /** 在已配置标签目录中查找与单张图片同名的标签（单图检测模块用） */
    suspend fun findLabelForExternalImage(imageUri: Uri): DocumentFile? =
        withContext(Dispatchers.IO) {
            val labelsRoot = effectiveLabelsDir ?: return@withContext null
            val name = DocumentFile.fromSingleUri(context, imageUri)?.name
                ?: imageUri.lastPathSegment ?: return@withContext null
            val stem = name.substringBeforeLast('.').lowercase()
            findFileRecursive(labelsRoot, stem, LABEL_EXT)
        }

    private fun findSubDir(root: DocumentFile, name: String): DocumentFile? =
        root.listFiles().firstOrNull { it.name.equals(name, ignoreCase = true) && it.isDirectory }

    private fun findFileRecursive(
        dir: DocumentFile,
        stem: String,
        ext: String,
        depth: Int = 0
    ): DocumentFile? {
        if (depth > 3) return null
        dir.listFiles().forEach { f ->
            val n = f.name ?: return@forEach
            if (!f.isDirectory) {
                val fStem = n.substringBeforeLast('.').lowercase()
                val fExt = n.substringAfterLast('.', "").lowercase()
                if (fStem == stem && fExt == ext) return f
            }
        }
        dir.listFiles().filter { it.isDirectory }.forEach { sub ->
            findFileRecursive(sub, stem, ext, depth + 1)?.let { return it }
        }
        return null
    }

    private fun takePersistablePermission(uri: Uri) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
    }

    companion object {
        const val LABEL_EXT = "txt"
    }
}