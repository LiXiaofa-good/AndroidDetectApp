package com.meaq.androiddetect.data.db

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/** 已导入的 ONNX 模型元信息（Room 持久化） */
@Entity(tableName = "models")
data class ModelEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val displayName: String,
    val originalFileName: String,
    val localPath: String,
    val fileSizeBytes: Long = 0L,
    val sha256: String = "",
    val inputNodeName: String = "",
    val outputNodeName: String = "",
    val inputShape: String = "",
    val outputShape: String = "",
    val inputType: String = "",
    val outputType: String = "",
    val outputFormat: String = "AUTO",
    val outputFormatHint: String = "",
    val fixedInputSize: Int = 0,
    val numClassesHint: Int = 1,
    val loadTimeMs: Double = 0.0,
    val backend: String = "",
    val threads: Int = 0,
    val status: String = "NOT_LOADED",
    val lastError: String = "",
    val importedAt: Long = 0L
)

@Dao
interface ModelDao {
    @Insert
    suspend fun insert(entity: ModelEntity): Long

    @Update
    suspend fun update(entity: ModelEntity)

    @Query("SELECT * FROM models ORDER BY importedAt DESC")
    fun observeAll(): Flow<List<ModelEntity>>

    @Query("SELECT * FROM models WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): ModelEntity?

    @Query("UPDATE models SET displayName = :name WHERE id = :id")
    suspend fun rename(id: Long, name: String)

    @Query("UPDATE models SET outputFormat = :format, outputFormatHint = :hint, numClassesHint = :classes WHERE id = :id")
    suspend fun updateOutputFormat(id: Long, format: String, hint: String, classes: Int)

    @Query("UPDATE models SET status = :status, backend = :backend, threads = :threads, loadTimeMs = :loadTime, lastError = :error WHERE id = :id")
    suspend fun updateLoadState(id: Long, status: String, backend: String, threads: Int, loadTime: Double, error: String)

    @Query("DELETE FROM models WHERE id = :id")
    suspend fun deleteById(id: Long)
}

/** 实验历史记录（Room 持久化） */
@Entity(tableName = "experiments")
data class ExperimentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val experimentId: String,          // Experiment_20261213_150000
    val startedAt: Long,
    val finishedAt: Long,
    val durationMs: Long,
    val deviceModel: String,
    val soc: String,
    val androidVersion: String,
    val ortVersion: String,
    val backend: String,
    val threads: Int,
    val inputSize: Int,
    val warmupIterations: Int,
    val repeatRuns: Int,
    val imageCount: Int,
    val validInferenceCount: Int,
    val failedImageCount: Int,
    val modelAName: String,
    val modelBName: String,
    val modelASha256: String,
    val modelBSha256: String,
    val mode: String,
    val status: String,                // RUNNING / COMPLETED / CANCELLED / FAILED
    val errorMessage: String = "",
    /** report.json 的完整内容（含全部统计表） */
    val reportJson: String = "",
    /** 导出目录 Uri（若已导出） */
    val exportUri: String = ""
)

@Dao
interface ExperimentDao {
    @Insert
    suspend fun insert(entity: ExperimentEntity): Long

    @Update
    suspend fun update(entity: ExperimentEntity)

    @Query("UPDATE experiments SET status = 'INTERRUPTED', errorMessage = '上次运行中断，可尝试导出已保存轮次' WHERE status = 'RUNNING'")
    suspend fun markInterrupted()

    @Query("UPDATE experiments SET exportUri = :uri WHERE experimentId = :experimentId")
    suspend fun updateExportUri(experimentId: String, uri: String)

    @Query("SELECT * FROM experiments ORDER BY startedAt DESC")
    fun observeAll(): Flow<List<ExperimentEntity>>

    /** 一次性读取全部实验（恢复导出用，非 Flow） */
    @Query("SELECT * FROM experiments ORDER BY startedAt DESC")
    suspend fun getAllOnce(): List<ExperimentEntity>

    @Query("SELECT * FROM experiments ORDER BY startedAt DESC LIMIT 1")
    fun observeLatest(): Flow<ExperimentEntity?>

    @Query("SELECT * FROM experiments WHERE experimentId = :experimentId LIMIT 1")
    suspend fun getByExperimentId(experimentId: String): ExperimentEntity?

    @Query("DELETE FROM experiments WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Database(entities = [ModelEntity::class, ExperimentEntity::class], version = 1, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun modelDao(): ModelDao
    abstract fun experimentDao(): ExperimentDao

    companion object {
        @Volatile
        private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "android_detect.db"
                ).fallbackToDestructiveMigration().build().also { instance = it }
            }
    }
}