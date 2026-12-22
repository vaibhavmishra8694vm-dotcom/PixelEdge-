package com.example

import com.example.core.common.AppResult
import com.example.core.gpu.EditGraphGpuBridge
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.FilmGrainParams
import com.example.core.imaging.GrainyFilmCatalog
import com.example.ui.editor.EditorGraphMutations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Phase5GrainyFilmTest {

    @Test
    fun catalogHas12FilmStylesWithValidLookPackIdsAndNoBrandNames() {
        assertEquals(12, GrainyFilmCatalog.styles.size)
        assertEquals(6, GrainyFilmCatalog.styles.count { !it.isMonochrome })
        assertEquals(6, GrainyFilmCatalog.styles.count { it.isMonochrome })
        assertEquals(12, GrainyFilmCatalog.styles.map { it.id }.toSet().size)
        assertEquals(12, GrainyFilmCatalog.styles.map { it.code }.toSet().size)

        val banned = listOf("kodak", "fuji", "ilford", "portra", "velvia", "cinestill", "tri-x", "snapseed", "agfa")
        val filmColorRaw = File("app/src/main/assets/looks/film_color.json").let {
            if (it.exists()) it.readText() else File("src/main/assets/looks/film_color.json").readText()
        }
        val filmBwRaw = File("app/src/main/assets/looks/film_bw.json").let {
            if (it.exists()) it.readText() else File("src/main/assets/looks/film_bw.json").readText()
        }
        val combinedLookJson = filmColorRaw + "\n" + filmBwRaw

        GrainyFilmCatalog.styles.forEach { s ->
            assertTrue("Look preset ${s.lookPresetId} missing from look packs", combinedLookJson.contains("\"${s.lookPresetId}\""))
            val lower = (s.label + " " + s.code).lowercase()
            banned.forEach { b -> assertFalse("Brand term '$b' found in ${s.label}", lower.contains(b)) }
        }
    }

    @Test
    fun applyingFilmStyleAndLegacyFilmGrainRecipesBothWork() {
        var graph = EditGraph.defaultStudioGraph("content://photo/grainy_phase5")
        val (next, id) = EditorGraphMutations.selectOrInsertToolNode(graph, EditNodeKind.FILM_GRAIN)
        val style = GrainyFilmCatalog.styles.first { it.code == "B01" }
        val styledNode = GrainyFilmCatalog.applyStyleToNode(next.findNode(id)!!, style, strength = 0.75f)
        graph = next.copy(nodes = next.nodes.map { if (it.id == id) styledNode else it })

        val plan = EditGraphGpuBridge.compile(graph, showBeforeOriginal = false, dirtyTracker = EditGraphDirtyTracker())
        assertTrue(plan.activeNodes.any { it.shaderKindId == EditGraphGpuBridge.SHADER_KIND_FILM_GRAIN })

        val decoded = PxeRecipeCodec.decode(PxeRecipeCodec.encode(graph))
        assertTrue(decoded is AppResult.Success)
        val restored = (decoded as AppResult.Success).data.graph.findNode(id)!!
        assertEquals(style.id, (restored.parameters[EditGraph.PARAM_GRAIN_FILM_STYLE_ID] as NodeParamValue.StringValue).value)
        assertEquals(0.75f, restored.floatParam(EditGraph.PARAM_GRAIN_STYLE_STRENGTH, 0f), 1e-4f)
        assertEquals(style.grainAmount, FilmGrainParams.fromNode(restored).amount, 1e-4f)

        // Legacy FILM_GRAIN v5 recipe without style ID still loads & compiles cleanly
        val legacyJson = """
            {"format":"pixeledge.pxe","schemaVersion":5,"graphId":"legacy_grain","sourceUri":"content://photo/g","updatedAtMillis":1,"nodes":[{"id":"node_grain","kind":"FILM_GRAIN","label":"Film Grain","isEnabled":true,"opacity":1.0,"blendMode":"NORMAL","parameters":{"grainAmount":{"type":"float","v":0.35},"grainSize":{"type":"float","v":1.4}}}],"snapshots":[]}
        """.trimIndent()
        val legacyDec = PxeRecipeCodec.decode(legacyJson)
        assertTrue(legacyDec is AppResult.Success)
        val legacyGraph = (legacyDec as AppResult.Success).data.graph
        val legacyGrain = FilmGrainParams.fromNode(legacyGraph.nodes.first { it.kind == EditNodeKind.FILM_GRAIN })
        assertEquals(0.35f, legacyGrain.amount, 1e-4f)
        assertEquals(1.4f, legacyGrain.size, 1e-4f)
    }
}
