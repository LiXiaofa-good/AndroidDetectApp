package com.meaq.androiddetect

import com.meaq.androiddetect.data.model.*
import com.meaq.androiddetect.domain.benchmark.*
import com.meaq.androiddetect.domain.export.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class ExperimentExportTest {
    private fun sample(n: Int = 1, runs: Int = 1, mode: BenchmarkMode = BenchmarkMode.FULL): BenchmarkExperiment {
        val a = ModelInfo(1, "A", "a.onnx", "a", sha256 = "aaa")
        val b = ModelInfo(2, "B", "b.onnx", "b", sha256 = "bbb")
        val images = List(n) {
            val name = "苹果$it.jpg"
            DatasetImage(name, name, name, "source/$it", "label/$it", LabelStatus.MATCHED, "0 0.5 0.5 0.5 0.5", 1)
        }
        val e = BenchmarkExperiment("Experiment_test", BenchmarkConfig(repeatRuns = runs, mode = mode),
            DeviceInfo("demo", "demo", "demo", "14", 34, 4, 1, 1, "1.19", "1.3"),
            a, b, images, 1000, finishedAt = 2000, status = "COMPLETED")
        for (run in 1..runs) for (m in listOf(a,b)) images.forEachIndexed { index, image ->
            val ms = if (m == a) 10.0 else 8.0
            e.records.add(ImageResult(m.id, m.displayName, m.sha256, run, image.imageId,
                image.displayName, index, false, TimingRecord(1.0, 1.0, ms, 1.0, ms+2, ms+3),
                listOf(DetectionBox(25f,25f,75f,75f,0,0.9f)), true, "", 1010, "", 100, 100))
        }
        return e
    }

    private fun export(e: BenchmarkExperiment): Map<String,String> {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            DataExporter.exportAll(null, HistoryExporter.ZipTarget(zip, e.experimentId), e, ReportBuilder.build(e), false)
        }
        val files = mutableMapOf<String,String>()
        ZipInputStream(ByteArrayInputStream(output.toByteArray())).use { stream ->
            while (true) {
                val entry = stream.nextEntry ?: break
                assertTrue(entry.name.startsWith(e.experimentId + "/"))
                files[entry.name.substringAfter('/')] = stream.readBytes().decodeToString()
            }
        }
        return files
    }

    @Test fun fullExperimentSurvivesRestartAndCsvCountsMatch() {
        val file = File.createTempFile("test-benchmark", ".json")
        try {
            val source = sample(491, 3)
            CacheWriter.saveTo(file, source.copy(status = "RUNNING"))
            CacheWriter.saveTo(file, source)
            val restored = CacheWriter.readFrom(file)
            assertEquals(source, restored)
            val files = export(restored)
            assertEquals(10, files.size)
            fun rows(name: String) = files.getValue("$name.csv").trimEnd().lines().size - 1
            assertEquals(2946, rows("latency_raw"))
            assertEquals(982, rows("detection_results"))
            assertEquals(982, rows("predictions"))
            assertEquals(491, rows("paired_latency"))
            assertEquals(491, rows("dataset_manifest"))
            assertTrue(files.getValue("dataset_manifest.csv").contains(",MATCHED,1,"))
            val report = DataExporter.json.decodeFromString(ReportBuilder.ReportData.serializer(), files.getValue("report.json"))
            assertEquals(491, report.datasetInfo.totalGtBoxes)
            assertEquals(491, report.pairedSummary?.pairedImageCount)
            assertEquals(listOf(491,491), report.accuracyStats.map { it.tp })
            assertEquals(listOf(1473,1473), report.latencySummaries.filter { it.runId == null && it.timingType == "MODEL_ONLY" }.map { it.validCount })
            assertTrue(files.getValue("experiment_config.json").contains("\"inputSize\": 640"))
        } finally { file.delete() }
    }

    @Test fun speedHasPairsAndRawBoxesWithoutGt() {
        val files = export(sample(mode = BenchmarkMode.SPEED))
        assertTrue(files.getValue("paired_summary.csv").contains("2.000000"))
        assertEquals(1, files.getValue("detection_results.csv").trimEnd().lines().size)
        assertTrue(files.getValue("predictions.csv").contains("UNASSESSED"))
    }

    @Test fun cancelledWithoutPairsIsSerializable() {
        val e = sample(runs = 3)
        e.status = "CANCELLED"
        e.records.removeAll { it.runId > 1 || it.modelId == 2L }
        assertNull(ReportBuilder.build(e).pairedSummary)
        assertTrue(export(e).getValue("report.json").contains("CANCELLED"))
        e.records.clear()
        assertNull(ReportBuilder.build(e).overallComparison)
        assertFalse(export(e).getValue("report.json").contains("NaN"))
    }

    @Test fun failureWithImageDimensionsDoesNotCountAsMiss() {
        val e = sample()
        e.records.replaceAll { it.copy(success = false, errorMessage = "失败,跳过", detections = emptyList()) }
        val report = ReportBuilder.build(e)
        assertEquals(2, report.failedImageCount)
        assertTrue(report.accuracyStats.isEmpty())
        assertNull(report.pairedSummary)
        assertTrue(export(e).getValue("latency_raw.csv").contains("\"失败,跳过\""))
    }

    @Test fun missingIsDifferentFromEmptyAndSingleModelDoesNotNeedPairs() {
        val e = sample()
        e.records.removeAll { it.modelId == 2L }
        val missing = e.copy(modelB = null, images = listOf(e.images.single().copy(
            labelStatus = LabelStatus.MISSING, labelText = null, gtCount = null)))
        assertTrue(ReportBuilder.build(missing).accuracyStats.isEmpty())
        assertFalse(export(missing).containsKey("paired_latency.csv"))
        assertTrue(export(missing).getValue("predictions.csv").contains("UNASSESSED"))
        val empty = missing.copy(images = listOf(missing.images.single().copy(labelStatus = LabelStatus.EMPTY)))
        assertEquals(1, ReportBuilder.build(empty).accuracyStats.single().fp)
    }

    @Test fun legacyRecoveryDoesNotInventMatches() {
        val report = ReportBuilder.build(sample())
        val cache = CacheWriter.CachedExperiment(report.experimentId, 1000, 2000, "COMPLETED", listOf(
            CacheWriter.CachedRecord(1,"A","aaa",1,"a.jpg","a.jpg",0,false,
                1.0,1.0,9.0,1.0,11.0,12.0,1,true,"",1010,"",100,100,
                listOf(listOf(25.0,25.0,75.0,75.0,0.0,0.9)))
        ),0)
        val recovered = HistoryExporter.fromLegacy(report, cache)
        assertEquals(1, recovered.records.single().detections.size)
        assertTrue(ReportBuilder.build(recovered).accuracyStats.isEmpty())
        assertTrue(HistoryExporter.fromLegacy(report, null).records.isEmpty())
    }
    @Test fun invalidModelOutputCannotCorruptArchive() {
        val file = File.createTempFile("test-checkpoint", ".json")
        try {
            val source = sample()
            CacheWriter.saveTo(file, source)
            val record = source.records.first()
            source.records[0] = record.copy(timing = record.timing.copy(inferenceMs = Double.NaN))
            assertTrue(runCatching { CacheWriter.saveTo(file, source) }.isFailure)
            assertEquals(record, CacheWriter.readFrom(file).records.first())
        } finally { file.delete() }
    }

    @Test fun invalidOutputRejectedBeforeSaving() {
        val data = floatArrayOf(1f, 1f, 5f, 5f, Float.NaN, 0f)
        assertTrue(runCatching {
            com.meaq.androiddetect.domain.inference.OutputParser.parse(
                data, longArrayOf(1, 1, 6), OutputFormat.NMS_DONE, 1, 0.25f, 640)
        }.isFailure)
    }
}
