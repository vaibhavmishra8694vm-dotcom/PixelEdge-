package com.example

import com.example.core.ai.AiModelManifestParser
import com.example.core.ai.AiRestoreMode
import com.example.core.ai.FloatRgbImage
import com.example.core.ai.RestoreCacheKey
import com.example.core.ai.RestoreDerivedAssetStore
import com.example.core.common.AppResult
import com.example.core.graph.EditGraph
import com.example.core.graph.PxeIntegrityEngine
import com.example.core.graph.PxeMaskCodec
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.MaskBrushPoint
import com.example.core.imaging.MaskBrushStroke
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.MaskRefinementParams
import com.example.core.imaging.MaskShapeKind
import com.example.core.imaging.NodeMaskStack
import com.example.core.imaging.SubjectMaskTarget
import com.example.core.imaging.SubjectSegmentationEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class Step5bMaskCacheAndUntrustedInputTest {

    // ------------------------------------------------------------------------
    // BUG-024: Full SHA-256 over complete mask geometry and parameters
    // ------------------------------------------------------------------------

    @Test
    fun bug024_hashMaskStack_returnsFullSha256AndDistinguishesAllGeometryChanges() {
        val hexRegex = Regex("^[0-9a-f]{64}$")

        // Brush strokes with identical stroke count and point count but different coords / params.
        val brushA = NodeMaskStack(
            components = listOf(
                MaskComponent.BrushLayer(
                    id = "b1",
                    strokes = listOf(
                        MaskBrushStroke(
                            id = "s1",
                            points = listOf(MaskBrushPoint(0.2f, 0.2f), MaskBrushPoint(0.3f, 0.3f)),
                            size = 0.08f,
                            feather = 0.5f,
                            flow = 0.8f,
                            opacity = 1f,
                            isEraser = false
                        )
                    )
                )
            )
        )
        val brushMoved = brushA.copy(
            components = listOf(
                (brushA.components.first() as MaskComponent.BrushLayer).copy(
                    strokes = listOf(
                        MaskBrushStroke(
                            id = "s1",
                            points = listOf(MaskBrushPoint(0.2f, 0.2f), MaskBrushPoint(0.35f, 0.3f)),
                            size = 0.08f,
                            feather = 0.5f,
                            flow = 0.8f,
                            opacity = 1f,
                            isEraser = false
                        )
                    )
                )
            )
        )
        val brushEraser = brushA.copy(
            components = listOf(
                (brushA.components.first() as MaskComponent.BrushLayer).copy(
                    strokes = listOf(
                        MaskBrushStroke(
                            id = "s1",
                            points = listOf(MaskBrushPoint(0.2f, 0.2f), MaskBrushPoint(0.3f, 0.3f)),
                            size = 0.08f,
                            feather = 0.5f,
                            flow = 0.8f,
                            opacity = 1f,
                            isEraser = true
                        )
                    )
                )
            )
        )

        val hA = RestoreCacheKey.hashMaskStack(brushA)
        val hMoved = RestoreCacheKey.hashMaskStack(brushMoved)
        val hEraser = RestoreCacheKey.hashMaskStack(brushEraser)
        assertTrue("Expected 64-char SHA-256 hex, got $hA", hexRegex.matches(hA))
        assertEquals(hA, RestoreCacheKey.hashMaskStack(brushA))
        assertNotEquals(hA, hMoved)
        assertNotEquals(hA, hEraser)

        // Refinement changes must change the hash.
        val refined = brushA.copy(refinement = MaskRefinementParams(edgeSnap = 0.6f, featherRadius = 0.2f))
        assertNotEquals(hA, RestoreCacheKey.hashMaskStack(refined))

        // Lasso with same point count but different coordinate/mode.
        val lassoA = NodeMaskStack(
            components = listOf(
                MaskComponent.Lasso(
                    id = "l1",
                    points = listOf(
                        MaskBrushPoint(0.1f, 0.1f),
                        MaskBrushPoint(0.5f, 0.1f),
                        MaskBrushPoint(0.5f, 0.5f)
                    ),
                    feather = 0.1f,
                    isPolygonMode = false
                )
            )
        )
        val lassoMoved = lassoA.copy(
            components = listOf(
                (lassoA.components.first() as MaskComponent.Lasso).copy(
                    points = listOf(
                        MaskBrushPoint(0.1f, 0.1f),
                        MaskBrushPoint(0.6f, 0.1f),
                        MaskBrushPoint(0.5f, 0.5f)
                    )
                )
            )
        )
        val lassoPoly = lassoA.copy(
            components = listOf(
                (lassoA.components.first() as MaskComponent.Lasso).copy(isPolygonMode = true)
            )
        )
        assertNotEquals(RestoreCacheKey.hashMaskStack(lassoA), RestoreCacheKey.hashMaskStack(lassoMoved))
        assertNotEquals(RestoreCacheKey.hashMaskStack(lassoA), RestoreCacheKey.hashMaskStack(lassoPoly))

        // Shape, MagicWand, SubjectSegmentation parameters.
        val shapeRect = NodeMaskStack(
            components = listOf(MaskComponent.Shape(id = "sh1", shapeKind = MaskShapeKind.RECTANGLE, cornerRadius = 0.1f))
        )
        val shapeCorner = NodeMaskStack(
            components = listOf(MaskComponent.Shape(id = "sh1", shapeKind = MaskShapeKind.RECTANGLE, cornerRadius = 0.3f))
        )
        assertNotEquals(RestoreCacheKey.hashMaskStack(shapeRect), RestoreCacheKey.hashMaskStack(shapeCorner))

        val wandA = NodeMaskStack(
            components = listOf(
                MaskComponent.MagicWand(id = "w1", seedX = 0.2f, tolerance = 0.15f, alphaB64 = "AAAA")
            )
        )
        val wandB = NodeMaskStack(
            components = listOf(
                MaskComponent.MagicWand(id = "w1", seedX = 0.2f, tolerance = 0.30f, alphaB64 = "AAAA")
            )
        )
        assertNotEquals(RestoreCacheKey.hashMaskStack(wandA), RestoreCacheKey.hashMaskStack(wandB))

        val subjA = NodeMaskStack(
            components = listOf(
                MaskComponent.SubjectSegmentation(id = "sg1", target = SubjectMaskTarget.SUBJECT, confidence = 0.6f, alphaB64 = "BBBB")
            )
        )
        val subjB = NodeMaskStack(
            components = listOf(
                MaskComponent.SubjectSegmentation(id = "sg1", target = SubjectMaskTarget.SUBJECT, confidence = 0.9f, alphaB64 = "BBBB")
            )
        )
        assertNotEquals(RestoreCacheKey.hashMaskStack(subjA), RestoreCacheKey.hashMaskStack(subjB))

        // RestoreCacheKey.compute also outputs full 64-char SHA-256 hex.
        val cacheKey = RestoreCacheKey.compute("src:1", "a".repeat(64), AiRestoreMode.DEBLUR, 1, hA)
        assertTrue(hexRegex.matches(cacheKey))
    }

    // ------------------------------------------------------------------------
    // BUG-025: RestoreDerivedAssetStore sanitizes temp file names
    // ------------------------------------------------------------------------

    @Test
    fun bug025_writeImage_sanitizesTempFileNameAndStaysInsideStoreDir() {
        val tempRoot = Files.createTempDirectory("pxe_step5b_cache").toFile()
        try {
            val store = RestoreDerivedAssetStore(tempRoot)
            val img = FloatRgbImage(4, 4, FloatArray(4 * 4 * 3) { 0.5f })
            val maliciousKey = "../../escape/key_123"
            val result = store.writeImage(
                key = maliciousKey,
                image = img,
                scaleFactor = 1,
                usedMlModel = false,
                engineLabel = "Classic filter"
            )
            assertTrue("Expected write to succeed inside sanitized cache dir: $result", result.isSuccess)
            val target = store.fileForKey(maliciousKey)
            assertEquals(store.storeDir.canonicalFile, target.parentFile?.canonicalFile)
            assertTrue(target.exists())
            assertEquals("escapekey_123", store.sanitizeKey(maliciousKey))
            assertFalseFilesOutside(tempRoot, store.storeDir)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    private fun assertFalseFilesOutside(root: File, allowedStoreDir: File) {
        val outsideFiles = root.walkTopDown()
            .filter { it.isFile && it.parentFile?.canonicalFile != allowedStoreDir.canonicalFile }
            .toList()
        assertTrue("Unexpected files outside store dir: $outsideFiles", outsideFiles.isEmpty())
    }

    // ------------------------------------------------------------------------
    // BUG-026: Reject non-positive sizes & avoid Int overflow in width*height
    // ------------------------------------------------------------------------

    @Test
    fun bug026_subjectSegmentation_rejectsNonPositiveAndOverflowingDimensions() {
        val validB64 = SubjectSegmentationEngine.encodeAlphaB64(FloatArray(16) { 0.5f })

        assertNull(SubjectSegmentationEngine.decodeAlphaB64(validB64, 0, 4))
        assertNull(SubjectSegmentationEngine.decodeAlphaB64(validB64, 4, -2))
        // 65536 * 65537 overflows 32-bit Int to 65536 (which would falsely pass <= 262_144).
        assertNull(SubjectSegmentationEngine.decodeAlphaB64(validB64, 65536, 65537))

        assertEquals(
            0f,
            SubjectSegmentationEngine.sampleAtUv(FloatArray(4), 65536, 65537, 0.5f, 0.5f),
            0f
        )
        assertEquals(
            0,
            SubjectSegmentationEngine.sampleTileAlphaGrid(FloatArray(16), 4, 4, 0, 4).size
        )
        assertEquals(
            0,
            SubjectSegmentationEngine.sampleTileAlphaGrid(FloatArray(16), 4, 4, 4, -1).size
        )
        assertEquals(
            0,
            SubjectSegmentationEngine.sampleTileAlphaGrid(FloatArray(16), 4, 4, 65536, 65537).size
        )

        val fallback = SubjectSegmentationEngine.segmentRgbPixels(IntArray(16), 65536, 65537)
        assertTrue(fallback.isFallback)
    }

    @Test
    fun bug026_pxeMaskCodec_rejectsNonPositiveAndOverflowingMaskDimensions() {
        fun subjectMap(w: Long, h: Long): Map<String, Any?> = mapOf(
            "inverted" to false,
            "opacity" to 1.0,
            "components" to listOf(
                mapOf(
                    "type" to "subject",
                    "id" to "subj_1",
                    "maskWidth" to w,
                    "maskHeight" to h
                )
            )
        )

        fun wandMap(w: Long, h: Long): Map<String, Any?> = mapOf(
            "inverted" to false,
            "opacity" to 1.0,
            "components" to listOf(
                mapOf(
                    "type" to "magicWand",
                    "id" to "wand_1",
                    "maskWidth" to w,
                    "maskHeight" to h
                )
            )
        )

        assertNull(PxeMaskCodec.decodeMaskStack(subjectMap(0L, 64L)))
        assertNull(PxeMaskCodec.decodeMaskStack(subjectMap(-8L, 64L)))
        assertNull(PxeMaskCodec.decodeMaskStack(subjectMap(65536L, 65537L)))
        assertNull(PxeMaskCodec.decodeMaskStack(subjectMap(5_000_000_000L, 2L)))
        assertNotNull(PxeMaskCodec.decodeMaskStack(subjectMap(64L, 64L)))

        assertNull(PxeMaskCodec.decodeMaskStack(wandMap(64L, 0L)))
        assertNull(PxeMaskCodec.decodeMaskStack(wandMap(64L, -16L)))
        assertNull(PxeMaskCodec.decodeMaskStack(wandMap(65536L, 65537L)))
        assertNotNull(PxeMaskCodec.decodeMaskStack(wandMap(64L, 64L)))
    }

    // ------------------------------------------------------------------------
    // BUG-027: JSON nesting depth limit (64) returns handled errors
    // ------------------------------------------------------------------------

    @Test
    fun bug027_jsonParsers_rejectNestingDeeperThan64WithHandledError() {
        val deepArray = "[".repeat(65) + "0" + "]".repeat(65)
        val okArray = "[".repeat(64) + "0" + "]".repeat(64)

        val recipeRes = PxeRecipeCodec.decode(deepArray)
        assertTrue(recipeRes is AppResult.Error)
        assertTrue(
            "Expected nesting depth error, got ${(recipeRes as AppResult.Error).message}",
            recipeRes.message.contains("depth", ignoreCase = true)
        )

        val manifestRes = AiModelManifestParser.parse(deepArray)
        assertTrue(manifestRes is AppResult.Error)
        assertTrue(
            "Expected nesting depth error, got ${(manifestRes as AppResult.Error).message}",
            manifestRes.message.contains("depth", ignoreCase = true)
        )

        val deepObj = "{\"a\":".repeat(65) + "1" + "}".repeat(65)
        assertTrue(PxeRecipeCodec.decode(deepObj) is AppResult.Error)
        assertTrue(AiModelManifestParser.parse(deepObj) is AppResult.Error)

        // Exactly depth 64 parses cleanly (fails schema validation as non-object, NOT depth error).
        val boundaryRes = PxeRecipeCodec.decode(okArray) as AppResult.Error
        assertTrue(
            "Depth 64 should be allowed by JsonParser, got: ${boundaryRes.message}",
            !boundaryRes.message.contains("depth", ignoreCase = true)
        )
    }

    // ------------------------------------------------------------------------
    // BUG-028: Newer schemaVersion fails with unsupported error; older still loads
    // ------------------------------------------------------------------------

    @Test
    fun bug028_pxeIntegrityEngine_rejectsNewerSchemaVersionAndLoadsOlderVersions() {
        val newerVersion = EditGraph.CURRENT_SCHEMA_VERSION + 1
        val newerJson = """
            {
              "format": "pixeledge.pxe",
              "schemaVersion": $newerVersion,
              "sourceUri": "content://photo/1",
              "nodes": [
                {
                  "id": "n1",
                  "kind": "EXPOSURE_TONE",
                  "label": "Exposure",
                  "isEnabled": true,
                  "opacity": 1.0,
                  "blendMode": "NORMAL",
                  "parameters": {}
                }
              ]
            }
        """.trimIndent()

        val newerResult = PxeIntegrityEngine.decodeWithIntegrityRecovery(newerJson, "content://fallback/1")
        assertNull("Must not silently downgrade newer schemaVersion", newerResult.document)
        assertNotNull(newerResult.errorMessage)
        assertTrue(
            "Expected unsupported version error, got: ${newerResult.errorMessage}",
            newerResult.errorMessage!!.contains("version", ignoreCase = true)
        )

        // Schema version 1 (older) must still load cleanly.
        val olderJson = """
            {
              "format": "pixeledge.pxe",
              "schemaVersion": 1,
              "sourceUri": "content://photo/2",
              "nodes": [
                {
                  "id": "n1",
                  "kind": "EXPOSURE_TONE",
                  "label": "Exposure",
                  "isEnabled": true,
                  "opacity": 1.0,
                  "blendMode": "NORMAL",
                  "parameters": {}
                }
              ]
            }
        """.trimIndent()
        val olderResult = PxeIntegrityEngine.decodeWithIntegrityRecovery(olderJson, "content://fallback/2")
        assertNotNull("Older schemaVersion 1 must still load", olderResult.document)
        assertEquals(1, olderResult.document!!.schemaVersion)
    }
}
