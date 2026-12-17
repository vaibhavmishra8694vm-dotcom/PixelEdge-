package com.example

import com.example.core.common.AppResult
import com.example.core.graph.BlendMode
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditNodeId
import com.example.core.graph.MaskReference
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.BatchExportItemStatus
import com.example.core.imaging.ExportFormat
import com.example.core.imaging.ExportHistoryDiagnostics
import com.example.core.imaging.ExportHistoryFilter
import com.example.core.imaging.ExportHistoryRecord
import com.example.core.imaging.ExportJobStatus
import com.example.core.imaging.ExportMetadataMode
import com.example.core.imaging.ExportNamingConfig
import com.example.core.imaging.ExportNamingEngine
import com.example.core.imaging.ExportNamingTemplate
import com.example.core.imaging.ExportOptions
import com.example.core.imaging.ExportPlanner
import com.example.core.imaging.ExportPresetProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class ExportNamingAndDiagnosticsTest {

    @Test
    fun namingSanitizationRemovesPathTraversalAndIllegalCharacters() {
        assertEquals(
            "PixelEdge",
            ExportNamingEngine.sanitizeSubfolder("../../..///")
        )
        assertEquals(
            "Studio/Weekend Shoot",
            ExportNamingEngine.sanitizeSubfolder("..\\..\\Studio\\Weekend:*?\"<>|  Shoot/ExtraIgnored")
        )
        assertEquals(
            "Sunset_RAW",
            ExportNamingEngine.sanitizeFileStem("../Sunset:*?\"<>| RAW.dng")
        )
        assertEquals(
            "PixelEdge_Photo",
            ExportNamingEngine.sanitizeFileStem("...///...")
        )
        assertEquals(
            "_Client_01_",
            ExportNamingEngine.sanitizeAffinityToken("../Client: 01*?\"")
        )
        assertEquals(
            "_PixelEdge",
            ExportNamingEngine.sanitizeAffinityToken("_PixelEdge")
        )

        val config = ExportNamingConfig(
            prefix = "../Bad*Prefix",
            suffix = "_Fine?Tag",
            sequenceStart = 0,
            zeroPadDigits = 9,
            outputSubfolder = "../Travel\\2026"
        ).sanitized()
        assertEquals("Pictures/Travel/2026", config.mediaStoreRelativePath())
        assertEquals(1, config.sequenceStart)
        assertEquals(5, config.zeroPadDigits)
    }

    @Test
    fun namingTemplatesAndCollisionAvoidanceGenerateUniqueFileNames() {
        val ts = 1_760_000_000_000L
        val existing = mutableSetOf<String>()

        val origSuffixCfg = ExportNamingConfig(
            template = ExportNamingTemplate.ORIGINAL_SUFFIX,
            suffix = "_PixelEdge",
            includeSequence = false
        )
        val first = ExportNamingEngine.resolveCollisionSafeFileName(
            sourceDisplayName = "IMG_2048.JPG",
            config = origSuffixCfg,
            format = ExportFormat.JPEG,
            existingNamesLower = existing,
            timestampMillis = ts
        )
        val second = ExportNamingEngine.resolveCollisionSafeFileName(
            sourceDisplayName = "IMG_2048.JPG",
            config = origSuffixCfg,
            format = ExportFormat.JPEG,
            existingNamesLower = existing,
            timestampMillis = ts
        )
        val third = ExportNamingEngine.resolveCollisionSafeFileName(
            sourceDisplayName = "IMG_2048.JPG",
            config = origSuffixCfg,
            format = ExportFormat.JPEG,
            existingNamesLower = existing,
            timestampMillis = ts
        )
        assertEquals("IMG_2048_PixelEdge.jpg", first)
        assertEquals("IMG_2048_PixelEdge_2.jpg", second)
        assertEquals("IMG_2048_PixelEdge_3.jpg", third)

        // Already-suffixed input stem does not double-append suffix
        val noDouble = ExportNamingEngine.buildBaseName(
            sourceDisplayName = "IMG_2048_PixelEdge.jpg",
            config = origSuffixCfg,
            timestampMillis = ts
        )
        assertEquals("IMG_2048_PixelEdge", noDouble)

        // Prefix + Original + zero-padded sequence
        val prefixOrigCfg = ExportNamingConfig(
            template = ExportNamingTemplate.PREFIX_ORIGINAL,
            prefix = "Portfolio",
            suffix = "_Print",
            includeSequence = true,
            zeroPadDigits = 3
        )
        assertEquals(
            "Portfolio_DSC0912_007_Print",
            ExportNamingEngine.buildBaseName(
                sourceDisplayName = "DSC0912.ARW",
                config = prefixOrigCfg,
                itemSequence = 7,
                timestampMillis = ts
            )
        )

        // Prefix + Timestamp + Sequence
        val dateSeqCfg = ExportNamingConfig(
            template = ExportNamingTemplate.PREFIX_DATE_SEQUENCE,
            prefix = "Batch",
            zeroPadDigits = 4
        )
        val expectedTs = ExportNamingEngine.formatTimestampToken(ts)
        assertEquals(
            "Batch_${expectedTs}_0012",
            ExportNamingEngine.buildBaseName(
                sourceDisplayName = "ignored.jpg",
                config = dateSeqCfg,
                itemSequence = 12,
                timestampMillis = ts
            )
        )

        // Original + Date + Preset tag via ExportPlanner
        val datePresetOpts = ExportPresetProfile.ARCHIVAL_HIGH_QUALITY.toExportOptions().withNamingConfig {
            it.copy(
                template = ExportNamingTemplate.ORIGINAL_DATE_PRESET,
                includeSequence = true,
                zeroPadDigits = 2
            )
        }
        val expectedDate = ExportNamingEngine.formatDateToken(ts)
        assertEquals(
            "Canyon_${expectedDate}_Archival_HQ_03.jpg",
            ExportPlanner.buildSuggestedFileName(
                sourceDisplayName = "Canyon.dng",
                options = datePresetOpts,
                itemSequence = 3,
                timestampMillis = ts
            )
        )
    }

    @Test
    fun historyDiagnosticsFiltersAggregatesBatchesAndFormatsDetails() {
        val records = listOf(
            ExportHistoryRecord(
                id = 1L,
                batchId = "single",
                sourceUri = "content://media/1",
                sourceDisplayName = "Portrait.jpg",
                outputUri = "content://media/out/1",
                outputDisplayName = "Portrait_PixelEdge.jpg",
                presetId = ExportPresetProfile.ARCHIVAL_HIGH_QUALITY.id,
                format = ExportFormat.JPEG,
                metadataMode = ExportMetadataMode.PRESERVE_ESSENTIAL,
                outputWidth = 4000,
                outputHeight = 6000,
                fileSizeBytes = 3_500_000L,
                status = BatchExportItemStatus.SUCCEEDED,
                outputSubfolder = "PixelEdge/Exports",
                durationMs = 420L,
                createdAtMillis = 1000L
            ),
            ExportHistoryRecord(
                id = 2L,
                batchId = "batch_ok",
                sourceUri = "content://media/2",
                sourceDisplayName = "Lake_01.jpg",
                outputUri = "content://media/out/2",
                outputDisplayName = "Lake_01_PixelEdge.jpg",
                presetId = ExportPresetProfile.SOCIAL_WEB_BALANCED.id,
                format = ExportFormat.JPEG,
                metadataMode = ExportMetadataMode.STRIP_PRIVACY,
                outputWidth = 2048,
                outputHeight = 1365,
                fileSizeBytes = 820_000L,
                status = BatchExportItemStatus.SUCCEEDED,
                outputSubfolder = "PixelEdge/Social",
                durationMs = 210L,
                createdAtMillis = 2000L
            ),
            ExportHistoryRecord(
                id = 3L,
                batchId = "batch_partial",
                sourceUri = "content://media/3",
                sourceDisplayName = "Night_01.jpg",
                outputUri = "content://media/out/3",
                outputDisplayName = "Night_01_PixelEdge.webp",
                presetId = ExportPresetProfile.COMPACT_SHARE.id,
                format = ExportFormat.WEBP,
                metadataMode = ExportMetadataMode.STRIP_ALL,
                outputWidth = 1080,
                outputHeight = 720,
                fileSizeBytes = 240_000L,
                status = BatchExportItemStatus.SUCCEEDED,
                outputSubfolder = "PixelEdge",
                durationMs = 180L,
                createdAtMillis = 3000L
            ),
            ExportHistoryRecord(
                id = 4L,
                batchId = "batch_partial",
                sourceUri = "content://media/4",
                sourceDisplayName = "Night_02.jpg",
                outputUri = null,
                outputDisplayName = "Night_02_PixelEdge.webp",
                presetId = ExportPresetProfile.COMPACT_SHARE.id,
                format = ExportFormat.WEBP,
                metadataMode = ExportMetadataMode.STRIP_ALL,
                outputWidth = 0,
                outputHeight = 0,
                fileSizeBytes = 0L,
                status = BatchExportItemStatus.FAILED,
                errorMessage = "Source URI unreadable",
                outputSubfolder = "PixelEdge",
                durationMs = 45L,
                createdAtMillis = 3100L
            ),
            ExportHistoryRecord(
                id = 5L,
                batchId = "batch_cancelled",
                sourceUri = "content://media/5",
                sourceDisplayName = "Street_01.jpg",
                outputUri = null,
                outputDisplayName = "Street_01_PixelEdge.png",
                presetId = ExportPresetProfile.LOSSLESS_PNG.id,
                format = ExportFormat.PNG,
                metadataMode = ExportMetadataMode.STRIP_ALL,
                outputWidth = 0,
                outputHeight = 0,
                fileSizeBytes = 0L,
                status = BatchExportItemStatus.CANCELLED,
                errorMessage = "Cancelled by user",
                outputSubfolder = "PixelEdge/Archival",
                durationMs = 12L,
                createdAtMillis = 4000L
            )
        )

        assertEquals(5, ExportHistoryDiagnostics.filterRecords(records, ExportHistoryFilter.ALL).size)
        assertEquals(3, ExportHistoryDiagnostics.filterRecords(records, ExportHistoryFilter.SUCCEEDED).size)
        assertEquals(2, ExportHistoryDiagnostics.filterRecords(records, ExportHistoryFilter.ISSUES).size)
        assertEquals(4, ExportHistoryDiagnostics.filterRecords(records, ExportHistoryFilter.BATCHES).size)

        assertEquals(ExportJobStatus.SUCCEEDED, ExportHistoryDiagnostics.resolveBatchJobStatus(3, 0, 0))
        assertEquals(ExportJobStatus.PARTIAL, ExportHistoryDiagnostics.resolveBatchJobStatus(2, 1, 0))
        assertEquals(ExportJobStatus.CANCELLED, ExportHistoryDiagnostics.resolveBatchJobStatus(0, 0, 2))
        assertEquals(ExportJobStatus.FAILED, ExportHistoryDiagnostics.resolveBatchJobStatus(0, 2, 0))

        val batches = ExportHistoryDiagnostics.summarizeBatchJobs(records)
        assertEquals(3, batches.size)
        assertEquals("batch_cancelled", batches[0].batchId)
        assertEquals(ExportJobStatus.CANCELLED, batches[0].jobStatus)
        assertEquals("batch_partial", batches[1].batchId)
        assertEquals(ExportJobStatus.PARTIAL, batches[1].jobStatus)
        assertTrue(batches[1].diagnosticMessage!!.contains("Source URI unreadable"))
        assertEquals("batch_ok", batches[2].batchId)
        assertEquals(ExportJobStatus.SUCCEEDED, batches[2].jobStatus)

        val summaryLine = ExportHistoryDiagnostics.formatRecordSummary(records[0])
        assertTrue(summaryLine.contains("4000×6000"))
        assertTrue(summaryLine.contains("PixelEdge/Exports"))

        val errorDetail = ExportHistoryDiagnostics.buildRecordDiagnosticDetail(records[3])
        assertTrue(errorDetail.contains("Source URI unreadable"))
        assertTrue(errorDetail.contains("Pictures/PixelEdge"))
    }

    @Test
    fun editGraphDirtyTrackerAndPxeRoundTripRemainRegressionFree() {
        val tracker = EditGraphDirtyTracker<String>(maxCacheEntries = 4)
        val graph0 = EditGraph.defaultStudioGraph("content://media/external/images/media/77")
        val firstPass = tracker.evaluateDiff(graph0)
        assertFalse(firstPass.isFullCacheHit)
        assertEquals(6, firstPass.dirtyCount)

        val wbId = EditNodeId("node_white_balance")
        val graph1 = graph0
            .updateParameter(EditNodeId("node_vignette"), EditGraph.PARAM_VIGNETTE_AMOUNT, NodeParamValue.FloatValue(-0.35f))
            .setNodeMask(wbId, MaskReference("sky_zone_01", inverted = false, featherPx = 8f))
            .setNodeBlendMode(wbId, BlendMode.SOFT_LIGHT)

        val diff = tracker.evaluateDiff(graph1)
        assertEquals(2, diff.dirtyFromIndex)
        assertEquals(2, diff.reusedUpstreamCount)
        assertEquals(4, diff.dirtyCount)

        val encoded = PxeRecipeCodec.encode(graph1, emptyList(), pretty = true)
        val decoded = PxeRecipeCodec.decode(encoded)
        assertTrue(decoded is AppResult.Success)
        val roundTripped = (decoded as AppResult.Success).data.graph
        assertEquals("sky_zone_01", roundTripped.findNode(wbId)!!.maskRef!!.maskId)
        assertEquals(BlendMode.SOFT_LIGHT, roundTripped.findNode(wbId)!!.blendMode)
        assertEquals(
            -0.35f,
            roundTripped.findNode(EditNodeId("node_vignette"))!!.floatParam(EditGraph.PARAM_VIGNETTE_AMOUNT),
            1e-5f
        )

        // Verify Locale.US safe extension matching for ExportPlanner 2-arg overload
        val legacySuggested = ExportPlanner.buildSuggestedFileName("MyPhoto.heic", ExportFormat.WEBP)
        assertTrue(legacySuggested.lowercase(Locale.US).endsWith(".webp"))
        assertEquals(ExportOptions.DEFAULT_QUALITY, ExportOptions().quality)
    }
}
