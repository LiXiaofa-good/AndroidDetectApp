package com.meaq.androiddetect.domain.export

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.meaq.androiddetect.domain.benchmark.BenchmarkExperiment
import com.meaq.androiddetect.data.model.BenchmarkMode
import com.meaq.androiddetect.data.model.MatchStatus
import java.io.Writer
import com.meaq.androiddetect.domain.inference.ImageDecoder
import com.meaq.androiddetect.domain.eval.PairedAnalysis
import kotlinx.serialization.json.Json
import java.io.OutputStream
import java.security.MessageDigest

/**
 * 完整实验数据导出器。
 * 目录结构：
 * Experiment_<timestamp>/
 *   experiment_config.json / dataset_manifest.csv / latency_raw.csv /
 *   latency_summary.csv / detection_results.csv / predictions.csv /
 *   paired_latency.csv / paired_summary.csv / errors.csv / report.json
 *   visualizations/{ground_truth, model_A, model_B, comparison}/
 * 全部 CSV 采用 UTF-8（带 BOM，兼容 Excel），正确转义中文/逗号/引号。
 * 逐图像原始测量记录完整导出，所有论文结果可独立复算。
 */
object DataExporter {

    val json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true }

    interface Target {
        fun write(path: String, mime: String, block: (OutputStream) -> Unit)
    }

    fun exportAll(
        context: Context?,
        target: Target,
        experiment: BenchmarkExperiment,
        report: ReportBuilder.ReportData,
        includeVisualizations: Boolean,
        legacy: Boolean = false
    ) {
        fun writeText(name: String, mime: String, content: String) {
            target.write(name, mime) { it.write(content.toByteArray()) }
        }

        fun csv(name: String, header: String, body: Writer.() -> Unit) {
            target.write("$name.csv", "text/csv") { stream ->
                val writer = stream.bufferedWriter()
                writer.write("\uFEFF$header\r\n")
                writer.body()
                writer.flush()
            }
        }
        fun Writer.row(vararg fields: Any?) {
            append(Csv.row(fields.map {
                when (it) {
                    is Double -> Csv.num(it)
                    is Float -> Csv.num(it.toDouble())
                    is Boolean -> Csv.bool(it)
                    null -> ""
                    else -> it.toString()
                }
            }))
        }

        val metadata = json.encodeToString(ReportBuilder.ReportData.serializer(), report)
        writeText("report.json", "application/json", metadata)
        writeText("experiment_config.json", "application/json", metadata)
        csv("latency_summary", "model_name,run_id,timing_type,valid_count,mean_ms,std_ms,median_ms,p90_ms,p95_ms,p99_ms,min_ms,max_ms,fps") {
            for (r in report.latencySummaries) row(r.modelName, r.runId ?: -1, r.timingType,
                r.validCount, r.meanMs, r.stdMs, r.medianMs, r.p90Ms, r.p95Ms, r.p99Ms, r.minMs, r.maxMs, r.fps)
        }
        csv("latency_raw", "experiment_id,model_id,model_name,model_sha256,run_id,image_id,image_name,image_order,is_warmup,decode_ms,preprocess_ms,inference_ms,postprocess_ms,pipeline_ms,total_ms,detection_count,success,error_message,timestamp,thermal_status") {
            for (r in experiment.records) {
                val t = r.timing
                row(experiment.experimentId, r.modelId, r.modelName, r.modelSha256, r.runId,
                    r.imageId, r.imageName, r.imageOrder, r.isWarmup, t.decodeMs, t.preprocessMs,
                    t.inferenceMs, t.postprocessMs, t.pipelineMs, t.totalMs, r.detections.size,
                    r.success, r.errorMessage, r.timestamp, r.thermalStatus)
            }
        }
        csv("errors", "stage,model_name,image_id,message,timestamp") {
            for (e in experiment.errors) row(e.stage, e.modelName, e.imageId, e.message, e.timestamp)
        }
        val records = experiment.records.filter { it.runId == 1 && !it.isWarmup }.associateBy { it.imageId }
        csv("dataset_manifest", "image_id,relative_path,image_name,image_width,image_height,label_path,label_status,gt_count,image_sha256") {
            for (image in experiment.images) {
                val record = records[image.imageId]
                val sha = if (context != null && !legacy && record != null) sha256OfUri(context, Uri.parse(image.imageUri)) else ""
                row(image.imageId, image.relativePath, image.displayName, record?.imageWidth, record?.imageHeight,
                    image.labelUri, if (legacy) "UNKNOWN" else image.labelStatus.name, image.gtCount, sha)
            }
        }

        val config = experiment.config
        val a = ReportBuilder.evaluateRunOne(experiment, experiment.modelA.id)
        val b = experiment.modelB?.let { ReportBuilder.evaluateRunOne(experiment, it.id) }.orEmpty()
        val evaluations = a + b
        csv("detection_results", "model_name,run_id,image_id,image_name,gt_count,detection_count,tp,fp,fn,precision,recall,f1_score,mean_matched_iou,label_status") {
            if (legacy) {
                for (r in report.accuracyStats) row(r.modelName, r.runId, "DATASET_TOTAL", "DATASET_TOTAL",
                    r.gt, r.detections, r.tp, r.fp, r.fn, Csv.numOrNull(r.precision), Csv.numOrNull(r.recall),
                    Csv.numOrNull(r.f1), Csv.numOrNull(r.meanMatchedIoU), "AGGREGATED")
            } else if (config.enableGtMatching && config.mode != BenchmarkMode.SPEED) {
                for (e in evaluations) {
                    val r = e.stats
                    row(e.modelName, e.runId, e.imageId, e.imageName, r?.gtCount, e.result.detections.size,
                        r?.tp, r?.fp, r?.fn, Csv.numOrNull(r?.precision), Csv.numOrNull(r?.recall),
                        Csv.numOrNull(r?.f1), Csv.numOrNull(r?.meanMatchedIoU),
                        if (e.result.success) e.labelStatus.name else "INFERENCE_FAILED")
                }
            }
        }
        if (config.saveRawPredictions) {
            csv("predictions", "model_name,run_id,image_id,image_name,prediction_id,class_id,confidence,x1,y1,x2,y2,matched_gt_id,matched_iou,match_status") {
                for (e in evaluations) e.matched.forEachIndexed { idx, m ->
                    val box = m.box
                    val known = !legacy && m.status != MatchStatus.UNASSESSED
                    row(e.modelName, e.runId, e.imageId, e.imageName, idx, box.classId, box.confidence,
                        box.x1, box.y1, box.x2, box.y2, m.matchedGtId.takeIf { known },
                        m.matchedIoU.takeIf { known }, if (known) m.status.name else "UNASSESSED")
                }
            }
        }
        if (experiment.modelB != null) {
            val pairs = PairedAnalysis.buildPaired(
                experiment.records.filter { it.modelId == experiment.modelA.id },
                experiment.records.filter { it.modelId == experiment.modelB.id }, config.repeatRuns
            )
            val header = buildList {
                add("image_id"); add("image_name")
                for (model in listOf("a", "b")) {
                    for (run in 1..config.repeatRuns) add("model_${model}_run${run}_ms")
                    add("model_${model}_mean_ms")
                }
                add("difference_ms"); add("relative_reduction_percent"); add("faster_model")
            }
            csv("paired_latency", header.joinToString(",")) {
                for (r in pairs.paired) row(r.imageId, r.imageName, *r.modelARunMs.toTypedArray(),
                    r.meanAMs, *r.modelBRunMs.toTypedArray(), r.meanBMs, r.deltaMs, r.relativeReductionPercent,
                    when (r.fasterModel) { 0 -> "A"; 1 -> "B"; else -> "EQUAL" })
            }
            csv("paired_summary", "paired_image_count,excluded_image_count,mean_paired_difference_ms,std_paired_difference_ms,median_paired_difference_ms,ci95_low_ms,ci95_high_ms,model_a_faster_count,model_b_faster_count,equal_count,model_b_faster_proportion,latency_reduction_percent,throughput_improvement_percent") {
                report.pairedSummary?.let { r ->
                    row(r.pairedImageCount, r.excludedImageCount, r.meanDeltaMs, r.stdDeltaMs,
                        r.medianDeltaMs, r.ci95LowMs, r.ci95HighMs, r.modelAFasterCount, r.modelBFasterCount,
                        r.equalCount, r.modelBFasterProportion, r.latencyReductionPercent, r.throughputImprovementPercent)
                }
            }
        }
        if (!includeVisualizations || legacy) return
        requireNotNull(context)
        fun png(name: String, bitmap: Bitmap) {
            try {
                target.write("visualizations/$name", "image/png") {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) { "写入图片失败：$name" }
                }
            } finally {
                bitmap.recycle()
            }
        }
        val style = DetectionDrawer.Style()
        val images = experiment.images.associateBy { it.imageId }
        val other = b.associateBy { it.imageId }
        for ((index, e) in a.withIndex()) {
            val image = images[e.imageId] ?: continue
            val second = other[e.imageId]?.takeIf { it.result.success }
            if (!e.result.success && second == null) continue
            val bitmap = ImageDecoder.decode(context, Uri.parse(image.imageUri))
                ?: error("无法读取原图，请取消勾选可视化后导出数据")
            try {
                val name = index.toString() + "_" + image.displayName.substringBeforeLast('.') + ".png"
                val fnA = e.gtBoxes.filter { it.id in e.unmatchedGtIds }
                if (e.stats != null) png("ground_truth/$name", DetectionDrawer.drawGt(bitmap, e.gtBoxes, style))
                if (e.result.success) png("model_A/$name", DetectionDrawer.drawPredictions(bitmap,
                    e.matched, fnA, style, e.modelName))
                if (second != null) {
                    val fnB = second.gtBoxes.filter { it.id in second.unmatchedGtIds }
                    png("model_B/$name", DetectionDrawer.drawPredictions(bitmap, second.matched, fnB, style, second.modelName))
                    if (e.result.success) png("comparison/$name", DetectionDrawer.drawComparison(bitmap,
                        e.matched, fnA, second.matched, fnB, style, e.modelName, second.modelName))
                }
            } finally {
                bitmap.recycle()
            }
        }
    }

    private fun sha256OfUri(context: Context, uri: Uri): String = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        requireNotNull(context.contentResolver.openInputStream(uri)).use { ins ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = ins.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }.getOrDefault("")

}
