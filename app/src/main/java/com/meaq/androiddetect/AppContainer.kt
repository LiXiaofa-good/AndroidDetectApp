package com.meaq.androiddetect

import android.content.Context
import com.meaq.androiddetect.data.datastore.SettingsRepository
import com.meaq.androiddetect.data.db.AppDatabase
import com.meaq.androiddetect.data.repo.DatasetRepository
import com.meaq.androiddetect.data.repo.ModelRepository
import com.meaq.androiddetect.domain.benchmark.BenchmarkEngine

/** 手动依赖容器（避免引入 Hilt 等额外框架） */
class AppContainer(context: Context) {
    val settings: SettingsRepository = SettingsRepository(context)
    val database: AppDatabase = AppDatabase.get(context)
    val modelRepository: ModelRepository = ModelRepository(context)
    val datasetRepository: DatasetRepository = DatasetRepository(context, settings)
    /** 批量引擎单例：前台服务与 ViewModel 共享同一状态流 */
    val benchmarkEngine: BenchmarkEngine = BenchmarkEngine(context.applicationContext)
}