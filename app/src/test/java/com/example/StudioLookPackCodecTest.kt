package com.example

import com.example.core.common.AppResult
import com.example.core.common.ErrorReason
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.PresetImportConflictStrategy
import com.example.core.graph.PxeRecipeCodec
import com.example.core.graph.StudioLookCodec
import com.example.core.graph.StudioLookPackCodec
import com.example.core.imaging.LookPackCategory
import com.example.core.imaging.StudioLookCatalog
import com.example.core.imaging.StudioLookEngine
import com.example.core.imaging.StudioLookPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioLookPackCodecTest {

    private fun buildSampleCustomPreset(
        id: String,
        name: String,
        builtInBaseId: String = "film_portra_400",
        strength: Float = 1.0f
    ): StudioLookPreset {
        val base = EditGraph.defaultStudioGraph("content://photo/sample")
        val styled = StudioLookEngine.applyLook(base, StudioLookCatalog.findBuiltIn(builtInBaseId)!!, strength)
        return StudioLookEngine.captureCustomPreset(
            graph = styled,
            id = id,
            name = name,
            subtitle = "Captured from $builtInBaseId",
            timestampMillis = 1_700_000_000_000L
        )
    }

    @Test
    fun packEncodeAndDecodeRoundTripsMultiplePresetsWithVersionHeaders() {
        val p1 = buildSampleCustomPreset("custom_alpha01", "Warm Portra", "film_portra_400", 1.0f)
        val p2 = buildSampleCustomPreset("custom_beta02", "Crisp Teal", "cinema_teal_amber", 0.85f)

        val packJson = StudioLookPackCodec.encodePack(
            presets = listOf(p1, p2),
            packName = "Darkroom Archive",
            packDescription = "Two custom film grades",
            exportedAtMillis = 1_700_000_100_000L,
            pretty = true
        )

        val decoded = StudioLookPackCodec.decodePackOrSinglePreset(packJson)
        assertTrue(decoded is AppResult.Success)
        val doc = (decoded as AppResult.Success).data
        assertEquals(StudioLookPackCodec.FORMAT_TAG, doc.formatTag)
        assertEquals(StudioLookPackCodec.CURRENT_PACK_VERSION, doc.packVersion)
        assertEquals(EditGraph.CURRENT_SCHEMA_VERSION, doc.minAppSchemaVersion)
        assertEquals("Darkroom Archive", doc.packName)
        assertEquals(2, doc.presets.size)
        assertEquals("Warm Portra", doc.presets[0].name)
        assertEquals("Crisp Teal", doc.presets[1].name)
        assertEquals(LookPackCategory.CUSTOM, doc.presets[0].category)
        assertFalse(doc.presets[0].isBuiltIn)
    }

    @Test
    fun singleLookFileDecodesTransparentlyThroughPackCodec() {
        val single = buildSampleCustomPreset("custom_single01", "Monochrome Nocturne", "film_trix_bw", 1.15f)
        val singleJson = StudioLookCodec.encode(single, pretty = true)

        val decoded = StudioLookPackCodec.decodePackOrSinglePreset(singleJson)
        assertTrue(decoded is AppResult.Success)
        val doc = (decoded as AppResult.Success).data
        assertEquals(StudioLookCodec.FORMAT_TAG, doc.formatTag)
        assertEquals(1, doc.presets.size)
        assertEquals(single.id, doc.presets.first().id)
        assertEquals(single.name, doc.presets.first().name)
        assertEquals(single.nodeRecipes.keys, doc.presets.first().nodeRecipes.keys)
    }

    @Test
    fun malformedCorruptAndIncompatibleSchemaVersionsFailSafely() {
        val emptyErr = StudioLookPackCodec.decodePackOrSinglePreset("   ")
        assertTrue(emptyErr is AppResult.Error)

        val syntaxErr = StudioLookPackCodec.decodePackOrSinglePreset("{not-valid-json")
        assertTrue(syntaxErr is AppResult.Error)

        val wrongFormat = StudioLookPackCodec.decodePackOrSinglePreset("""{"format":"other.app","packVersion":1}""")
        assertTrue(wrongFormat is AppResult.Error)
        assertEquals(ErrorReason.UNSUPPORTED_MIME, (wrongFormat as AppResult.Error).reason)

        val futurePackVersion = StudioLookPackCodec.decodePackOrSinglePreset(
            """{"format":"pixeledge.lookpack","packVersion":99,"presets":[]}"""
        )
        assertTrue(futurePackVersion is AppResult.Error)
        assertEquals(ErrorReason.UNSUPPORTED_MIME, (futurePackVersion as AppResult.Error).reason)

        val futureGraphSchema = StudioLookPackCodec.decodePackOrSinglePreset(
            """{"format":"pixeledge.lookpack","packVersion":1,"minAppSchemaVersion":999,"presets":[]}"""
        )
        assertTrue(futureGraphSchema is AppResult.Error)
        assertEquals(ErrorReason.UNSUPPORTED_MIME, (futureGraphSchema as AppResult.Error).reason)

        val emptyRecipesLook = StudioLookCodec.decode(
            """
            {
              "format": "pixeledge.look",
              "version": 1,
              "id": "custom_empty",
              "name": "Empty",
              "swatch": {"shadowArgb": 0, "midtoneArgb": 0, "highlightArgb": 0},
              "nodeRecipes": {}
            }
            """.trimIndent()
        )
        assertTrue(emptyRecipesLook is AppResult.Error)
    }

    @Test
    fun collisionStrategiesHandleRenamesOverwritesAndExactDuplicatesDeterministically() {
        val existingWarm = buildSampleCustomPreset("custom_exist1", "Sunset Film", "film_portra_400", 1.0f)
        val exactDup = buildSampleCustomPreset("custom_other99", "sunset film", "film_portra_400", 1.0f)
        val modifiedSameName = buildSampleCustomPreset("custom_other88", "Sunset Film", "cinema_teal_amber", 1.1f)
        val brandNew = buildSampleCustomPreset("custom_new77", "Velvet Mono", "film_trix_bw", 0.9f)

        var seq = 1
        val nextId = { "custom_gen_${seq++}" }

        // KEEP_BOTH_RENAME skips exact duplicates and renames conflicting names cleanly
        val keepPlan = StudioLookPackCodec.planImport(
            incoming = listOf(exactDup, modifiedSameName, brandNew),
            existing = listOf(existingWarm),
            strategy = PresetImportConflictStrategy.KEEP_BOTH_RENAME,
            nowMillis = 2_000_000L,
            idGenerator = nextId
        )
        assertEquals(1, keepPlan.skippedCount) // exactDup skipped cleanly
        assertEquals(2, keepPlan.importedCount) // modifiedSameName + brandNew
        assertEquals(1, keepPlan.renamedCount)
        assertEquals("Sunset Film (2)", keepPlan.toUpsert[0].name)
        assertEquals("Velvet Mono", keepPlan.toUpsert[1].name)
        assertTrue(keepPlan.toUpsert[0].id != existingWarm.id)

        // OVERWRITE_EXISTING updates existing ID & replaces recipe
        val overwritePlan = StudioLookPackCodec.planImport(
            incoming = listOf(modifiedSameName, brandNew),
            existing = listOf(existingWarm),
            strategy = PresetImportConflictStrategy.OVERWRITE_EXISTING,
            nowMillis = 3_000_000L,
            idGenerator = nextId
        )
        assertEquals(1, overwritePlan.updatedCount)
        assertEquals(1, overwritePlan.importedCount)
        assertEquals(existingWarm.id, overwritePlan.toUpsert[0].id)

        // SKIP_DUPLICATES skips name & ID collisions while keeping brand new presets
        val skipPlan = StudioLookPackCodec.planImport(
            incoming = listOf(modifiedSameName, brandNew),
            existing = listOf(existingWarm),
            strategy = PresetImportConflictStrategy.SKIP_DUPLICATES,
            nowMillis = 4_000_000L,
            idGenerator = nextId
        )
        assertEquals(1, skipPlan.skippedCount)
        assertEquals(1, skipPlan.importedCount)
        assertEquals("Velvet Mono", skipPlan.toUpsert.single().name)
    }

    @Test
    fun applyingImportedPresetPreservesDirtyCacheAndPxeRoundTrip() {
        val imported = buildSampleCustomPreset("custom_imp01", "Imported Cinema", "cinema_golden_matte", 1.0f)
        val packJson = StudioLookPackCodec.encodePack(listOf(imported))
        val doc = (StudioLookPackCodec.decodePackOrSinglePreset(packJson) as AppResult.Success).data
        val restoredPreset = doc.presets.single()

        val tracker = EditGraphDirtyTracker<Unit>()
        val crop = EditGraph.defaultNodeForKind(EditNodeKind.CROP_TRANSFORM, EditNodeId("node_crop"))
        val initial = EditGraph.defaultStudioGraph("content://photo/test_imp").addNode(crop, 0)
        tracker.evaluateDiff(initial)

        val applied = StudioLookEngine.applyLook(initial, restoredPreset, strength = 0.92f)
        val diff = tracker.evaluateDiff(applied)
        assertTrue(diff.cleanNodeIds.contains(EditNodeId("node_crop")))
        assertEquals("custom_imp01", applied.activeLook?.lookId)
        assertEquals("Imported Cinema", applied.activeLook?.lookName)

        val pxeJson = PxeRecipeCodec.encode(applied, pretty = false)
        val pxeDecoded = (PxeRecipeCodec.decode(pxeJson) as AppResult.Success).data.graph
        assertEquals(applied.activeLook, pxeDecoded.activeLook)
    }
}
