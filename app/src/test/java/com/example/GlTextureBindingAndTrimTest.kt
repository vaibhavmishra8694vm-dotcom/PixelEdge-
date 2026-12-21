package com.example

import com.example.core.gpu.EditGraphGpuBridge
import com.example.core.gpu.PixelEdgeGlRenderer
import com.example.core.gpu.StudioShaders
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.NodeMaskStack
import com.example.core.imaging.SkyZoneSegmentationEngine
import com.example.core.imaging.SubjectMaskTarget
import com.example.core.imaging.SubjectSegmentationEngine
import com.example.ui.editor.EditorMaskController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GlTextureBindingAndTrimTest {

    @Test
    fun shouldReuploadSource_triggersAfterTrimOrInvalidHandle() {
        // Steady state: same version, valid texture handle -> no re-upload
        assertFalse(
            PixelEdgeGlRenderer.shouldReuploadSource(
                targetVersion = 3L,
                uploadedVersion = 3L,
                sourceTextureValid = true
            )
        )
        // New image set: version mismatch -> upload
        assertTrue(
            PixelEdgeGlRenderer.shouldReuploadSource(
                targetVersion = 4L,
                uploadedVersion = 3L,
                sourceTextureValid = true
            )
        )
        // After CRITICAL trim reset (uploadedVersion = -1L) -> re-upload
        assertTrue(
            PixelEdgeGlRenderer.shouldReuploadSource(
                targetVersion = 3L,
                uploadedVersion = -1L,
                sourceTextureValid = true
            )
        )
        // External/driver texture loss (glIsTexture == false) -> re-upload even if version matches
        assertTrue(
            PixelEdgeGlRenderer.shouldReuploadSource(
                targetVersion = 3L,
                uploadedVersion = 3L,
                sourceTextureValid = false
            )
        )
    }

    @Test
    fun editGraphGpuBridge_switchesCleanlyBetweenMaskedNodeAndAiRestoreAndCurveAfterInvalidate() {
        val tracker = EditGraphDirtyTracker<Unit>(maxCacheEntries = 16)
        val baseGraph = EditGraph.defaultStudioGraph("content://photo/switch_test")
        val aiNode = EditGraph.defaultNodeForKind(EditNodeKind.AI_RESTORE, EditNodeId("node_ai_restore"))
        var graph = baseGraph.copy(nodes = baseGraph.nodes + aiNode)

        val exposureNode = graph.nodes.first { it.kind == EditNodeKind.EXPOSURE_TONE }
        val curveNode = graph.nodes.first { it.kind == EditNodeKind.CURVE }

        // 1. Add a subject mask to Exposure and enable AI Restore + Curve
        val alpha = FloatArray(16 * 16) { 0.5f }
        val subjMask = MaskComponent.SubjectSegmentation(
            target = SubjectMaskTarget.SUBJECT,
            maskWidth = 16,
            maskHeight = 16,
            alphaB64 = SubjectSegmentationEngine.encodeAlphaB64(alpha),
            confidence = 0.9f,
            isFallback = false,
            engineLabel = "AI model",
            usedMlModel = true
        )
        graph = graph
            .updateParameter(exposureNode.id, EditGraph.PARAM_EXPOSURE_EV, NodeParamValue.FloatValue(0.5f))
            .setNodeMaskStack(exposureNode.id, NodeMaskStack(components = listOf(subjMask)))
            .updateParameter(aiNode.id, EditGraph.PARAM_AI_RESTORE_STRENGTH, NodeParamValue.FloatValue(0.6f))
            .updateNode(curveNode.id) { it.copy(isEnabled = true) }

        val planBeforeTrim = EditGraphGpuBridge.compile(
            graph = graph,
            showBeforeOriginal = false,
            dirtyTracker = tracker,
            sourceWidth = 1024,
            sourceHeight = 768
        )
        val expCompiled = planBeforeTrim.activeNodes.first { it.nodeId == exposureNode.id }
        val aiCompiled = planBeforeTrim.activeNodes.first { it.nodeId == aiNode.id }
        assertTrue(expCompiled.mask.hasMaskStack)
        assertNotNull(expCompiled.mask.maskStack)
        assertEquals(EditGraphGpuBridge.SHADER_KIND_AI_RESTORE, aiCompiled.shaderKindId)

        // 2. Simulate CRITICAL memory pressure trim invalidating tracker caches, then recompile
        tracker.invalidateAll()
        val planAfterTrim = EditGraphGpuBridge.compile(
            graph = graph,
            showBeforeOriginal = false,
            dirtyTracker = tracker,
            sourceWidth = 1024,
            sourceHeight = 768
        )
        assertEquals(planBeforeTrim.activeNodes.size, planAfterTrim.activeNodes.size)
        planBeforeTrim.activeNodes.zip(planAfterTrim.activeNodes).forEach { (before, after) ->
            assertEquals(before.cumulativeFingerprint, after.cumulativeFingerprint)
            assertEquals(before.shaderKindId, after.shaderKindId)
        }
    }

    @Test
    fun glTextureHelpers_selectTargetOrScratchUnitBeforeBinding() {
        val lutFile = File("src/main/java/com/example/core/gpu/GlCurveLutTexture.kt")
        assertTrue("Expected GlCurveLutTexture.kt at ${lutFile.path}", lutFile.exists())
        val lutSrc = lutFile.readText()
        val bindIdx = lutSrc.indexOf("GLES30.glBindTexture(")
        val activeIdx = lutSrc.indexOf("GLES30.glActiveTexture(textureUnit)")
        assertTrue("glActiveTexture(textureUnit) must exist in GlCurveLutTexture", activeIdx > 0)
        assertTrue(
            "GlCurveLutTexture must call glActiveTexture(textureUnit) BEFORE glBindTexture so GL_TEXTURE0 is never clobbered",
            activeIdx < bindIdx
        )

        val maskTexFile = File("src/main/java/com/example/core/gpu/GlMaskTexture.kt")
        assertTrue("Expected GlMaskTexture.kt at ${maskTexFile.path}", maskTexFile.exists())
        val maskSrc = maskTexFile.readText()
        assertTrue(
            "GlMaskTextureCache must isolate uploads onto GL_TEXTURE3",
            maskSrc.contains("SCRATCH_UPLOAD_UNIT = GLES30.GL_TEXTURE3")
        )
        val maskBindCount = Regex("""GLES30\.glBindTexture\(GLES30\.GL_TEXTURE_2D,\s*(?:fallbackWhiteTexId|texId)\)""")
            .findAll(maskSrc).count()
        val maskActiveCount = Regex("""GLES30\.glActiveTexture\(SCRATCH_UPLOAD_UNIT\)""")
            .findAll(maskSrc).count()
        assertEquals("Every texture upload bind in GlMaskTextureCache must select SCRATCH_UPLOAD_UNIT first", maskBindCount, maskActiveCount)
    }

    @Test
    fun skyFallbackMessageAndIndoorFlatFrame_reportNoSkyFound() {
        assertEquals("No sky found in this photo", EditorMaskController.NO_SKY_FOUND_MESSAGE)

        // Flat warm indoor frame (no cool blue sky or bright open sky gradient)
        val w = 64
        val h = 64
        val argb = IntArray(w * h) { 0xFF7A5238.toInt() }
        val result = SkyZoneSegmentationEngine.segmentSkyRgbPixels(argb, w, h)
        assertTrue("Flat indoor brown image should trigger isFallback=true", result.isFallback)
    }

    @Test
    fun displayMaskOverlayShader_samplesRawMaskWithoutExtraExpansionOrBlur() {
        val frag = StudioShaders.DISPLAY_VIEWPORT_FRAGMENT_SHADER
        val overlayBlock = frag.substringAfter("if (uMaskOverlayAlpha > 0.001)").substringBefore("fragColor")
        assertTrue(overlayBlock.contains("texture(uMaskOverlayTex, vTexCoord).r"))
        assertTrue(overlayBlock.contains("clamp(rawMask, 0.0, 1.0)"))
        assertFalse("Overlay shader must not smoothstep/expand mask", overlayBlock.contains("smoothstep"))
        assertFalse("Overlay shader must not dilate/blur mask", overlayBlock.contains("uTexelSize"))
    }
}
