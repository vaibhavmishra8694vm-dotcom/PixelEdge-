package com.example

import com.example.core.graph.BulkConflictPolicy
import com.example.core.graph.BulkEditApplyRunner
import com.example.core.graph.CopyEditsOptions
import com.example.core.graph.EditClipboardCodec
import com.example.core.graph.EditClipboardEngine
import com.example.core.graph.EditClipboardPayload
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphHistoryManager
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.EditPasteMode
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeIntegrityEngine
import com.example.core.graph.PxeRecipeCodec
import com.example.core.graph.PxeRecipeDocument
import com.example.core.imaging.MaskBrushPoint
import com.example.core.imaging.MaskBrushStroke
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.NodeMaskStack
import com.example.core.imaging.SubjectMaskTarget
import com.example.domain.model.ImageFormat
import com.example.domain.model.PhotoAsset
import com.example.domain.model.ProjectDraft
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class Phase2CopyPasteAndBulkApplyTest {

    private fun Map<String, NodeParamValue>.withFloat(key: String, value: Float): Map<String, NodeParamValue> =
        this + (key to NodeParamValue.FloatValue(value))

    private fun makePhoto(idx: Int): PhotoAsset = PhotoAsset(
        id = idx.toLong(),
        uriString = "content://media/external/images/media/$idx",
        displayName = "IMG_$idx.jpg",
        mimeType = "image/jpeg",
        format = ImageFormat.JPEG,
        sizeBytes = 1024L * idx,
        width = 1600,
        height = 1200,
        dateModifiedSeconds = 1700000000L + idx,
        dateTakenMillis = 1700000000000L + idx,
        bucketId = "dcim",
        bucketDisplayName = "DCIM",
        relativePath = "DCIM/"
    )

    private fun graphWithExposure(uri: String, exposure: Float): EditGraph {
        val base = EditGraph.defaultStudioGraph(uri)
        val expNode = EditGraph.defaultNodeForKind(EditNodeKind.EXPOSURE_TONE, EditNodeId("node_exp")).let {
            it.copy(parameters = it.parameters.withFloat("exposure", exposure))
        }
        return base.addNode(expNode)
    }

    @Test
    fun clipboardCodecRoundTripsAndRejectsCorruptPayloads() {
        val source = graphWithExposure("content://src/1", 1.25f)
        val opts = CopyEditsOptions(includeCropAndPerspective = true)
        val payload = EditClipboardEngine.copyFromGraph(source, "Sunset.dng", opts)

        val encoded = EditClipboardCodec.encodePayload(payload)
        val decoded = EditClipboardCodec.decodePayload(encoded)
        assertNotNull(decoded)
        assertEquals("Sunset.dng", decoded!!.sourceLabel)
        assertEquals(payload.nodeCount, decoded.nodeCount)
        assertTrue(decoded.options.includeCropAndPerspective)

        assertNull(EditClipboardCodec.decodePayload(null))
        assertNull(EditClipboardCodec.decodePayload(""))
        assertNull(EditClipboardCodec.decodePayload("{not json"))
        assertNull(EditClipboardCodec.decodePayload("""{"format":"wrong","version":1,"graphJson":"{}"}"""))
        assertNull(
            EditClipboardCodec.decodePayload(
                """{"format":"${EditClipboardPayload.FORMAT_ID}","version":999,"graphJson":"{}"}"""
            )
        )
        assertNull(
            EditClipboardCodec.decodePayload(
                """{"format":"${EditClipboardPayload.FORMAT_ID}","version":1,"graphJson":""}"""
            )
        )
    }

    @Test
    fun defaultOptionsExcludeCropFramesAndPhotoSpecificButKeepAutoMasksForRegen() {
        val base = EditGraph.defaultStudioGraph("content://src/2")
        val exposure = EditGraph.defaultNodeForKind(EditNodeKind.EXPOSURE_TONE, EditNodeId("exp")).let {
            it.copy(
                parameters = it.parameters.withFloat("exposure", 0.7f),
                maskStack = NodeMaskStack(
                    components = listOf(
                        MaskComponent.SubjectSegmentation(
                            target = SubjectMaskTarget.SKY,
                            alphaB64 = "AAAA",
                            confidence = 0.9f
                        ),
                        MaskComponent.BrushLayer(
                            strokes = listOf(
                                MaskBrushStroke(
                                    points = listOf(MaskBrushPoint(0.2f, 0.2f)),
                                    size = 0.05f,
                                    feather = 0.5f,
                                    flow = 1f,
                                    isEraser = false
                                )
                            )
                        )
                    )
                )
            )
        }
        val crop = EditGraph.defaultNodeForKind(EditNodeKind.CROP_TRANSFORM, EditNodeId("crop")).let {
            it.copy(parameters = it.parameters.withFloat("rotationDeg", 12f))
        }
        val frame = EditGraph.defaultNodeForKind(EditNodeKind.FRAME_BORDER, EditNodeId("frame")).let {
            it.copy(parameters = it.parameters.withFloat("borderWidth", 0.08f))
        }
        val heal = EditGraph.defaultNodeForKind(EditNodeKind.HEAL_RETOUCH, EditNodeId("heal")).let {
            it.copy(parameters = it.parameters.withFloat("opacity", 0.8f))
        }
        val source = base.addNode(exposure).addNode(crop).addNode(frame).addNode(heal)

        val defaultOpts = CopyEditsOptions()
        assertFalse(defaultOpts.includeCropAndPerspective)
        assertFalse(defaultOpts.includeFramesAndText)
        assertFalse(defaultOpts.includePhotoSpecific)
        assertTrue(defaultOpts.includeAutoMasks)

        val payload = EditClipboardEngine.copyFromGraph(source, "Source.jpg", defaultOpts)
        assertEquals(1, payload.nodeCount)

        val target = EditGraph.defaultStudioGraph("content://dst/2")
        val pasted = EditClipboardEngine.pasteIntoGraph(target, payload, EditPasteMode.MERGE)
        assertEquals(1, pasted.appliedCount)
        assertTrue(pasted.autoMasksNeedHydration)

        val pastedExp = pasted.graph.nodes.firstOrNull { it.kind == EditNodeKind.EXPOSURE_TONE }
        assertNotNull(pastedExp)
        val components = pastedExp!!.maskStack?.components.orEmpty()
        assertEquals(1, components.size)
        val autoMask = components.first() as MaskComponent.SubjectSegmentation
        assertTrue(autoMask.needsGeneration)
        assertNull(pasted.graph.nodes.firstOrNull { it.kind == EditNodeKind.CROP_TRANSFORM })
        assertNull(pasted.graph.nodes.firstOrNull { it.kind == EditNodeKind.FRAME_BORDER })
        assertNull(pasted.graph.nodes.firstOrNull { it.kind == EditNodeKind.HEAL_RETOUCH })
    }

    @Test
    fun mergeVsReplaceAndSingleUndoStep() {
        val targetBase = EditGraph.defaultStudioGraph("content://dst/3")
        val targetCrop = EditGraph.defaultNodeForKind(EditNodeKind.CROP_TRANSFORM, EditNodeId("t_crop")).let {
            it.copy(parameters = it.parameters.withFloat("rotationDeg", 4f))
        }
        val targetWb = EditGraph.defaultNodeForKind(EditNodeKind.WHITE_BALANCE, EditNodeId("t_wb")).let {
            it.copy(parameters = it.parameters.withFloat("temperature", 6200f))
        }
        val target = targetBase.addNode(targetCrop).addNode(targetWb)

        val source = graphWithExposure("content://src/3", 0.9f)
        val payload = EditClipboardEngine.copyFromGraph(source, "Src", CopyEditsOptions())

        val merged = EditClipboardEngine.pasteIntoGraph(target, payload, EditPasteMode.MERGE)
        assertNotNull(merged.graph.nodes.firstOrNull { it.kind == EditNodeKind.EXPOSURE_TONE })
        assertNotNull(merged.graph.nodes.firstOrNull { it.kind == EditNodeKind.CROP_TRANSFORM })
        assertNotNull(merged.graph.nodes.firstOrNull { it.kind == EditNodeKind.WHITE_BALANCE })

        val replaced = EditClipboardEngine.pasteIntoGraph(target, payload, EditPasteMode.REPLACE)
        assertNotNull(replaced.graph.nodes.firstOrNull { it.kind == EditNodeKind.EXPOSURE_TONE })
        assertNull(replaced.graph.nodes.firstOrNull { it.kind == EditNodeKind.WHITE_BALANCE })
        assertNotNull(replaced.graph.nodes.firstOrNull { it.kind == EditNodeKind.CROP_TRANSFORM })

        // Single undo step restores exact pre-paste graph
        val history = EditGraphHistoryManager(initialGraph = target)
        history.commit(merged.graph, actionLabel = "Paste Edits", coalesceSameAction = false)
        assertTrue(history.state().canUndo)
        history.undo()
        assertEquals(target.nodes.map { it.kind }, history.state().currentGraph.nodes.map { it.kind })
    }

    @Test
    fun bulkApplyRunnerSupportsMergeReplaceSkipAndCleanCancellation() = runTest {
        val photos = (1..5).map(::makePhoto)
        val payload = EditClipboardEngine.copyFromGraph(
            graphWithExposure("content://src/bulk", 1.1f),
            "BulkSrc",
            CopyEditsOptions()
        )

        fun existingDraft(photo: PhotoAsset): ProjectDraft {
            val g = EditGraph.defaultStudioGraph(photo.uriString).addNode(
                EditGraph.defaultNodeForKind(EditNodeKind.WHITE_BALANCE, EditNodeId("wb")).let {
                    it.copy(parameters = it.parameters.withFloat("temperature", 7000f))
                }
            )
            val json = PxeRecipeCodec.encode(
                graph = g,
                snapshots = emptyList(),
                pretty = false
            )
            return ProjectDraft(
                photoUri = photo.uriString,
                displayName = photo.displayName,
                formatName = photo.format.name,
                width = photo.width,
                height = photo.height,
                graphJson = json,
                updatedAtMillis = 100L
            )
        }

        // SKIP_EXISTING skips photo 2
        val skipStore = mutableMapOf(photos[1].uriString to existingDraft(photos[1]))
        val skipSummary = BulkEditApplyRunner.applyToPhotos(
            targets = photos,
            policy = BulkConflictPolicy.SKIP_EXISTING,
            loadExistingDraft = { skipStore[it] },
            saveDraft = { skipStore[it.photoUri] = it },
            applyToGraph = BulkEditApplyRunner.clipboardApplier(payload)
        )
        assertEquals(4, skipSummary.appliedCount)
        assertEquals(1, skipSummary.skippedCount)
        assertEquals(0, skipSummary.failedCount)
        assertFalse(skipSummary.wasCancelled)

        // MERGE preserves existing WB on photo 2 and adds Exposure
        val mergeStore = mutableMapOf(photos[1].uriString to existingDraft(photos[1]))
        val mergeSummary = BulkEditApplyRunner.applyToPhotos(
            targets = photos,
            policy = BulkConflictPolicy.MERGE,
            loadExistingDraft = { mergeStore[it] },
            saveDraft = { mergeStore[it.photoUri] = it },
            applyToGraph = BulkEditApplyRunner.clipboardApplier(payload)
        )
        assertEquals(5, mergeSummary.appliedCount)
        val mergedDoc = PxeIntegrityEngine.decodeWithIntegrityRecovery(
            mergeStore[photos[1].uriString]!!.graphJson,
            photos[1].uriString
        ).document!!
        assertNotNull(mergedDoc.graph.nodes.firstOrNull { it.kind == EditNodeKind.WHITE_BALANCE })
        assertNotNull(mergedDoc.graph.nodes.firstOrNull { it.kind == EditNodeKind.EXPOSURE_TONE })

        // REPLACE drops existing WB on photo 2 in tone/color group
        val replaceStore = mutableMapOf(photos[1].uriString to existingDraft(photos[1]))
        BulkEditApplyRunner.applyToPhotos(
            targets = photos,
            policy = BulkConflictPolicy.REPLACE,
            loadExistingDraft = { replaceStore[it] },
            saveDraft = { replaceStore[it.photoUri] = it },
            applyToGraph = BulkEditApplyRunner.clipboardApplier(payload)
        )
        val replacedDoc = PxeIntegrityEngine.decodeWithIntegrityRecovery(
            replaceStore[photos[1].uriString]!!.graphJson,
            photos[1].uriString
        ).document!!
        assertNull(replacedDoc.graph.nodes.firstOrNull { it.kind == EditNodeKind.WHITE_BALANCE })
        assertNotNull(replacedDoc.graph.nodes.firstOrNull { it.kind == EditNodeKind.EXPOSURE_TONE })

        // Mid-way cancellation leaves zero half-written drafts
        val cancelStore = mutableMapOf<String, ProjectDraft>()
        val jobHolder = mutableListOf<kotlinx.coroutines.Job>()
        val job = launch {
            val res = BulkEditApplyRunner.applyToPhotos(
                targets = photos,
                policy = BulkConflictPolicy.MERGE,
                loadExistingDraft = { cancelStore[it] },
                saveDraft = { draft ->
                    cancelStore[draft.photoUri] = draft
                    if (cancelStore.size == 2) {
                        jobHolder.first().cancel(CancellationException("stop"))
                    }
                },
                applyToGraph = BulkEditApplyRunner.clipboardApplier(payload)
            )
            assertTrue(res.wasCancelled)
            assertEquals(2, cancelStore.size)
        }
        jobHolder.add(job)
        job.join()
    }
}
