package com.meaq.androiddetect.data.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.meaq.androiddetect.data.model.BenchmarkConfig
import com.meaq.androiddetect.data.model.BenchmarkMode
import com.meaq.androiddetect.data.model.ImageOrder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "benchmark_settings"
)

/**
 * 基于 DataStore 的用户参数配置仓库。
 * 论文默认配置：640 输入 / 4 线程 / conf 0.25 / NMS 0.45 / GT IoU 0.50 / 预热 20 / 重复 3。
 */
class SettingsRepository(private val context: Context) {

    private object Keys {
        val INPUT_SIZE = intPreferencesKey("input_size")
        val THREADS = intPreferencesKey("threads")
        val CONF_THRESHOLD = doublePreferencesKey("conf_threshold")
        val NMS_IOU = doublePreferencesKey("nms_iou")
        val GT_MATCH_IOU = doublePreferencesKey("gt_match_iou")
        val MAX_DETECTIONS = intPreferencesKey("max_detections")
        val WARMUP = intPreferencesKey("warmup_iterations")
        val REPEAT_RUNS = intPreferencesKey("repeat_runs")
        val MODE = stringPreferencesKey("benchmark_mode")
        val IMAGE_ORDER = stringPreferencesKey("image_order")
        val RANDOM_SEED = longPreferencesKey("random_seed")
        val ALTERNATE_ORDER = booleanPreferencesKey("alternate_model_order")
        val INTER_MODEL_DELAY = longPreferencesKey("inter_model_delay_ms")
        val MISSING_AS_BACKGROUND = booleanPreferencesKey("missing_label_as_background")
        val SAVE_VIS = booleanPreferencesKey("save_visualizations")
        val SAVE_RAW = booleanPreferencesKey("save_raw_predictions")
        val RECORD_THERMAL = booleanPreferencesKey("record_thermal_status")
        val ENABLE_GT_MATCH = booleanPreferencesKey("enable_gt_matching")

        val MODEL_A_ID = longPreferencesKey("model_a_id")
        val MODEL_B_ID = longPreferencesKey("model_b_id")
        val MODEL_A_NAME = stringPreferencesKey("model_a_display_name")
        val MODEL_B_NAME = stringPreferencesKey("model_b_display_name")

        val DATASET_TREE_URI = stringPreferencesKey("dataset_tree_uri")
        val IMAGES_TREE_URI = stringPreferencesKey("images_tree_uri")
        val LABELS_TREE_URI = stringPreferencesKey("labels_tree_uri")
        val EXPORT_TREE_URI = stringPreferencesKey("export_tree_uri")

        /** 可视化样式 */
        val BOX_LINE_WIDTH = floatPreferencesKey("box_line_width")
        val LABEL_TEXT_SIZE = floatPreferencesKey("label_text_size")
        val SHOW_CLASS_NAME = booleanPreferencesKey("show_class_name")
        val SHOW_CONFIDENCE = booleanPreferencesKey("show_confidence")
    }

    val configFlow: Flow<BenchmarkConfig> = context.settingsDataStore.data.map { p ->
        BenchmarkConfig(
            inputSize = p[Keys.INPUT_SIZE] ?: 640,
            threads = p[Keys.THREADS] ?: 4,
            confThreshold = p[Keys.CONF_THRESHOLD] ?: 0.25,
            nmsIouThreshold = p[Keys.NMS_IOU] ?: 0.45,
            gtMatchIouThreshold = p[Keys.GT_MATCH_IOU] ?: 0.50,
            maxDetections = p[Keys.MAX_DETECTIONS] ?: 300,
            warmupIterations = p[Keys.WARMUP] ?: 20,
            repeatRuns = p[Keys.REPEAT_RUNS] ?: 3,
            mode = runCatching {
                BenchmarkMode.valueOf(p[Keys.MODE] ?: BenchmarkMode.FULL.name)
            }.getOrDefault(BenchmarkMode.FULL),
            imageOrder = runCatching {
                ImageOrder.valueOf(p[Keys.IMAGE_ORDER] ?: ImageOrder.FILENAME_ASC.name)
            }.getOrDefault(ImageOrder.FILENAME_ASC),
            randomSeed = p[Keys.RANDOM_SEED] ?: 42L,
            alternateModelOrder = p[Keys.ALTERNATE_ORDER] ?: true,
            interModelDelayMs = p[Keys.INTER_MODEL_DELAY] ?: 0L,
            missingLabelAsBackground = p[Keys.MISSING_AS_BACKGROUND] ?: false,
            saveVisualizations = p[Keys.SAVE_VIS] ?: false,
            saveRawPredictions = p[Keys.SAVE_RAW] ?: true,
            recordThermalStatus = p[Keys.RECORD_THERMAL] ?: true,
            enableGtMatching = p[Keys.ENABLE_GT_MATCH] ?: true
        )
    }

    val modelAIdFlow: Flow<Long> =
        context.settingsDataStore.data.map { it[Keys.MODEL_A_ID] ?: -1L }

    val modelBIdFlow: Flow<Long> =
        context.settingsDataStore.data.map { it[Keys.MODEL_B_ID] ?: -1L }

    val datasetTreeUriFlow: Flow<String> =
        context.settingsDataStore.data.map { it[Keys.DATASET_TREE_URI] ?: "" }

    val imagesTreeUriFlow: Flow<String> =
        context.settingsDataStore.data.map { it[Keys.IMAGES_TREE_URI] ?: "" }

    val labelsTreeUriFlow: Flow<String> =
        context.settingsDataStore.data.map { it[Keys.LABELS_TREE_URI] ?: "" }

    val exportTreeUriFlow: Flow<String> =
        context.settingsDataStore.data.map { it[Keys.EXPORT_TREE_URI] ?: "" }

    suspend fun saveConfig(config: BenchmarkConfig) {
        context.settingsDataStore.edit { p ->
            p[Keys.INPUT_SIZE] = config.inputSize
            p[Keys.THREADS] = config.threads
            p[Keys.CONF_THRESHOLD] = config.confThreshold
            p[Keys.NMS_IOU] = config.nmsIouThreshold
            p[Keys.GT_MATCH_IOU] = config.gtMatchIouThreshold
            p[Keys.MAX_DETECTIONS] = config.maxDetections
            p[Keys.WARMUP] = config.warmupIterations
            p[Keys.REPEAT_RUNS] = config.repeatRuns
            p[Keys.MODE] = config.mode.name
            p[Keys.IMAGE_ORDER] = config.imageOrder.name
            p[Keys.RANDOM_SEED] = config.randomSeed
            p[Keys.ALTERNATE_ORDER] = config.alternateModelOrder
            p[Keys.INTER_MODEL_DELAY] = config.interModelDelayMs
            p[Keys.MISSING_AS_BACKGROUND] = config.missingLabelAsBackground
            p[Keys.SAVE_VIS] = config.saveVisualizations
            p[Keys.SAVE_RAW] = config.saveRawPredictions
            p[Keys.RECORD_THERMAL] = config.recordThermalStatus
            p[Keys.ENABLE_GT_MATCH] = config.enableGtMatching
        }
    }

    suspend fun setModelA(id: Long, displayName: String) {
        context.settingsDataStore.edit {
            it[Keys.MODEL_A_ID] = id
            it[Keys.MODEL_A_NAME] = displayName
        }
    }

    suspend fun setModelB(id: Long, displayName: String) {
        context.settingsDataStore.edit {
            it[Keys.MODEL_B_ID] = id
            it[Keys.MODEL_B_NAME] = displayName
        }
    }

    suspend fun swapModels() {
        context.settingsDataStore.edit { p ->
            val a = p[Keys.MODEL_A_ID]
            val an = p[Keys.MODEL_A_NAME]
            val b = p[Keys.MODEL_B_ID]
            val bn = p[Keys.MODEL_B_NAME]
            if (b != null) {
                p[Keys.MODEL_A_ID] = b
                p[Keys.MODEL_A_NAME] = bn ?: ""
            }
            if (a != null) {
                p[Keys.MODEL_B_ID] = a
                p[Keys.MODEL_B_NAME] = an ?: ""
            }
        }
    }

    suspend fun saveDatasetDirs(root: String, images: String, labels: String) {
        context.settingsDataStore.edit {
            it[Keys.DATASET_TREE_URI] = root
            it[Keys.IMAGES_TREE_URI] = images
            it[Keys.LABELS_TREE_URI] = labels
        }
    }

    suspend fun setExportTreeUri(uri: String) {
        context.settingsDataStore.edit { it[Keys.EXPORT_TREE_URI] = uri }
    }

    suspend fun currentConfig(): BenchmarkConfig = configFlow.first()
}