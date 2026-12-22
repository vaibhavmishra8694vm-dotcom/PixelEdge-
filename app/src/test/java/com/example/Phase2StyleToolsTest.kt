package com.example

import com.example.core.common.AppResult
import com.example.core.gpu.EditGraphGpuBridge
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditLayer
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.StudioMaskPreset
import com.example.core.imaging.StyleToolCatalog
import com.example.core.imaging.StyleToolEngine
import com.example.ui.editor.EditorGestureEngine
import com.example.ui.editor.EditorGraphMutations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase2StyleToolsTest {

    private val expectedCounts = mapOf(
        EditNodeKind.DRAMA to 6,
        EditNodeKind.VINTAGE to 10,
        EditNodeKind.RETRO_LUX to 8,
        EditNodeKind.GRUNGE to 8,
        EditNodeKind.BLACK_WHITE to 8,
        EditNodeKind.NOIR to 8,
        EditNodeKind.GLAMOUR_GLOW to 6
    )

    @Test
    fun allStyleAssetsLoadExpectedCountsAndFiniteValuesWithoutBrandNames() {
        val bannedTerms = listOf("kodak", "fuji", "ilford", "leica", "portra", "velvia", "tri-x", "snapseed", "retrolux")
        expectedCounts.forEach { (kind, count) ->
            val presets = StyleToolCatalog.stylesForKind(kind)
            assertEquals("Unexpected preset count for $kind", count, presets.size)
            assertEquals("Duplicate preset IDs for $kind", count, presets.map { it.id }.toSet().size)
            presets.forEach { p ->
                assertTrue("Non-finite preset ${p.id} in $kind", p.allFinite())
                val lower = p.name.lowercase()
                bannedTerms.forEach { banned ->
                    assertFalse("Brand name '$banned' found in ${p.name}", lower.contains(banned))
                }
            }
        }

        // Check Drama and B&W required names
        assertEquals(
            listOf("Drama 1", "Drama 2", "Bright 1", "Bright 2", "Dark 1", "Dark 2"),
            StyleToolCatalog.stylesForKind(EditNodeKind.DRAMA).map { it.name }
        )
        assertEquals(
            listOf("Neutral", "Contrast", "Bright", "Dark", "Red filter", "Yellow filter", "Green filter", "Blue filter"),
            StyleToolCatalog.stylesForKind(EditNodeKind.BLACK_WHITE).map { it.name }
        )
    }

    @Test
    fun styleStrengthZeroIsExactIdentityAcrossTools() {
        val src = floatArrayOf(0.42f, 0.28f, 0.61f)
        val kindsWithStrengthIdentity = listOf(
            EditNodeKind.DRAMA,
            EditNodeKind.VINTAGE,
            EditNodeKind.RETRO_LUX,
            EditNodeKind.GRUNGE,
            EditNodeKind.NOIR,
            EditNodeKind.GLAMOUR_GLOW
        )
        kindsWithStrengthIdentity.forEach { kind ->
            val preset = StyleToolCatalog.stylesForKind(kind).first()
            val out = StyleToolEngine.evalPixelReference(
                kind = kind,
                rgb = src,
                fullU = 0.37f,
                fullV = 0.64f,
                preset = preset,
                strength = 0f,
                brightness = 0f,
                contrast = 0f,
                saturation = 0f,
                extraA = 0f,
                extraB = 0f
            )
            for (c in 0..2) {
                assertEquals("Identity mismatch for $kind ch=$c", src[c], out[c], 1e-6f)
            }
        }
    }

    @Test
    fun proceduralOverlaysAreIdenticalAcrossSplitTileBoundaries() {
        val src = floatArrayOf(0.35f, 0.45f, 0.55f)
        val seamU = 0.5f // Border between tile 0 (u in [0, 0.5]) and tile 1 (u in [0.5, 1.0])
        val seamV = 0.42f
        val tile0LocalU = 1.0f // 0.0 + 1.0 * 0.5 = 0.5
        val tile1LocalU = 0.0f // 0.5 + 0.0 * 0.5 = 0.5

        val resolvedTile0U = 0.0f + tile0LocalU * 0.5f
        val resolvedTile1U = 0.5f + tile1LocalU * 0.5f

        listOf(EditNodeKind.RETRO_LUX, EditNodeKind.GRUNGE, EditNodeKind.NOIR, EditNodeKind.VINTAGE).forEach { kind ->
            val preset = StyleToolCatalog.stylesForKind(kind).first()
            val p0 = StyleToolEngine.evalPixelReference(
                kind = kind, rgb = src, fullU = resolvedTile0U, fullV = seamV,
                preset = preset, strength = 0.85f, extraA = 0.65f, extraB = 0.72f, seed = 4242
            )
            val p1 = StyleToolEngine.evalPixelReference(
                kind = kind, rgb = src, fullU = resolvedTile1U, fullV = seamV,
                preset = preset, strength = 0.85f, extraA = 0.65f, extraB = 0.72f, seed = 4242
            )
            val pFull = StyleToolEngine.evalPixelReference(
                kind = kind, rgb = src, fullU = seamU, fullV = seamV,
                preset = preset, strength = 0.85f, extraA = 0.65f, extraB = 0.72f, seed = 4242
            )
            for (c in 0..2) {
                assertEquals("Tile seam mismatch for $kind", p0[c], p1[c], 0f)
                assertEquals("Tile vs full mismatch for $kind", pFull[c], p0[c], 0f)
            }
        }
    }

    @Test
    fun allSevenStyleToolsCompileWithMasksSupportLayersAndRoundTripPxe() {
        var graph = EditGraph.defaultStudioGraph("content://photo/styles_phase2")
        val insertedIds = mutableMapOf<EditNodeKind, EditNodeId>()

        expectedCounts.keys.forEach { kind ->
            assertFalse("$kind must support common layers", EditLayer.isGlobalOnly(kind))
            val (next, id) = EditorGraphMutations.selectOrInsertToolNode(graph, kind)
            val node = next.findNode(id)!!
            val specs = EditorGestureEngine.paramsForNode(node)
            assertTrue("Expected gesture sliders for $kind", specs.size >= 3)
            graph = EditorGraphMutations.setNodeMask(next, id, StudioMaskPreset.RADIAL_CENTER, false, 0.5f)
            insertedIds[kind] = id
        }

        // Customize a seed on Retro Lux to verify persistence
        val retroId = insertedIds[EditNodeKind.RETRO_LUX]!!
        graph = graph.updateParameter(retroId, EditGraph.PARAM_STYLE_SEED, NodeParamValue.IntValue(98765))

        val plan = EditGraphGpuBridge.compile(
            graph = graph,
            showBeforeOriginal = false,
            dirtyTracker = EditGraphDirtyTracker()
        )
        val expectedShaderIds = setOf(
            EditGraphGpuBridge.SHADER_KIND_DRAMA,
            EditGraphGpuBridge.SHADER_KIND_VINTAGE,
            EditGraphGpuBridge.SHADER_KIND_RETRO_LUX,
            EditGraphGpuBridge.SHADER_KIND_GRUNGE,
            EditGraphGpuBridge.SHADER_KIND_NOIR,
            EditGraphGpuBridge.SHADER_KIND_GLAMOUR_GLOW,
            EditGraphGpuBridge.SHADER_KIND_BLACK_WHITE
        )
        val actualShaderIds = plan.activeNodes.map { it.shaderKindId }.toSet()
        assertTrue("Missing compiled style shaders: ${expectedShaderIds - actualShaderIds}", actualShaderIds.containsAll(expectedShaderIds))
        expectedShaderIds.forEach { sid ->
            val compiled = plan.activeNodes.first { it.shaderKindId == sid }
            assertTrue("Mask lost on shaderKind=$sid", compiled.mask.maskType != 0 || compiled.mask.hasMaskStack)
        }

        val json = PxeRecipeCodec.encode(graph)
        val decoded = PxeRecipeCodec.decode(json)
        assertTrue("Decode failed: $decoded", decoded is AppResult.Success)
        val restored = (decoded as AppResult.Success).data.graph
        expectedCounts.keys.forEach { kind ->
            assertNotNull("Missing $kind after round-trip", restored.nodes.firstOrNull { it.kind == kind })
        }
        assertEquals(98765, restored.findNode(retroId)!!.intParam(EditGraph.PARAM_STYLE_SEED, 0))
    }
}
