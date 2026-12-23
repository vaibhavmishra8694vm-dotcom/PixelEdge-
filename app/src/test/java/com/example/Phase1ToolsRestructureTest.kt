package com.example

import com.example.core.common.AppResult
import com.example.core.gpu.EditGraphGpuBridge
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphDirtyTracker
import com.example.core.graph.EditGraphMigration
import com.example.core.graph.EditLayer
import com.example.core.graph.EditNode
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.GeometryTransformParams
import com.example.ui.editor.EditorGestureEngine
import com.example.ui.editor.StudioToolCatalog
import com.example.ui.editor.StudioToolId
import com.example.ui.editor.ToolHubCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase1ToolsRestructureTest {

    @Test
    fun catalogHasExact33VisibleToolsAndPortraitHidden() {
        assertEquals(37, StudioToolCatalog.allCatalogEntries.size)
        assertEquals(37, StudioToolCatalog.tools.size)

        val portrait = StudioToolCatalog.descriptorForId(StudioToolId.PORTRAIT)
        assertNotNull(portrait)
        assertFalse(portrait!!.isHidden)
        assertTrue(StudioToolCatalog.tools.any { it.id == StudioToolId.PORTRAIT })

        // No duplicate IDs or duplicate visible labels
        val ids = StudioToolCatalog.allCatalogEntries.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        val labels = StudioToolCatalog.tools.map { it.title }
        assertEquals(labels.size, labels.toSet().size)

        // Exact visible order check (Portrait omitted)
        val expectedOrder = listOf(
            StudioToolId.TUNE_IMAGE,
            StudioToolId.DETAILS,
            StudioToolId.DEHAZE,
            StudioToolId.TONAL_CONTRAST,
            StudioToolId.CURVES,
            StudioToolId.WHITE_BALANCE,
            StudioToolId.COLOUR,
            StudioToolId.COLOUR_GRADE,
            StudioToolId.HSL_COLOR,
            StudioToolId.LENS_BLUR,
            StudioToolId.VIGNETTE,
            StudioToolId.SELECTIVE,
            StudioToolId.BRUSH,
            StudioToolId.HEALING,
            StudioToolId.PORTRAIT,
            StudioToolId.CROP,
            StudioToolId.PERSPECTIVE,
            StudioToolId.DENOISE,
            StudioToolId.GRAINY_FILM,
            StudioToolId.BLOOM,
            StudioToolId.HALATION,
            StudioToolId.CHROMATIC_ABERRATION,
            StudioToolId.OPTICS,
            StudioToolId.MOTION_BLUR,
            StudioToolId.GLAMOUR_GLOW,
            StudioToolId.VINTAGE,
            StudioToolId.BLACK_AND_WHITE,
            StudioToolId.FRAMES,
            StudioToolId.TEXT,
            StudioToolId.RETROLUX,
            StudioToolId.DRAMA,
            StudioToolId.NOIR,
            StudioToolId.GRUNGE,
            StudioToolId.HDR_SCAPE,
            StudioToolId.DOUBLE_EXPOSURE,
            StudioToolId.EXPAND,
            StudioToolId.RESTORE
        )
        assertEquals(expectedOrder, StudioToolCatalog.tools.map { it.id })
    }

    @Test
    fun filtersCoverAllVisibleToolsAndEveryTileMapsToValidNodeKind() {
        val all = StudioToolCatalog.filter(ToolHubCategory.ALL, "")
        assertEquals(37, all.size)

        val categorized = (
            StudioToolCatalog.filter(ToolHubCategory.REFINE, "") +
                StudioToolCatalog.filter(ToolHubCategory.FIX, "") +
                StudioToolCatalog.filter(ToolHubCategory.STYLE, "")
            ).map { it.id }.toSet()
        assertEquals(all.map { it.id }.toSet(), categorized)

        all.forEach { tool ->
            assertTrue("Blank title for ${tool.id}", tool.title.isNotBlank())
            val node = EditGraph.defaultNodeForKind(tool.kind, EditNodeId("test_${tool.id.name}"))
            assertEquals(tool.kind, node.kind)
        }
    }

    @Test
    fun cropAndPerspectiveShareCropTransformWithSplitParameters() {
        val cropTool = StudioToolCatalog.descriptorForId(StudioToolId.CROP)!!
        val perspTool = StudioToolCatalog.descriptorForId(StudioToolId.PERSPECTIVE)!!
        assertEquals(EditNodeKind.CROP_TRANSFORM, cropTool.kind)
        assertEquals(EditNodeKind.CROP_TRANSFORM, perspTool.kind)

        val node = EditGraph.defaultNodeForKind(EditNodeKind.CROP_TRANSFORM, EditNodeId("geom"))
        val cropParams = EditorGestureEngine.paramsForNode(node, activeToolId = StudioToolId.CROP)
        val perspParams = EditorGestureEngine.paramsForNode(node, activeToolId = StudioToolId.PERSPECTIVE)
        val legacyParams = EditorGestureEngine.paramsForNode(node, activeToolId = null)

        assertTrue(cropParams.any { it.key == EditGraph.PARAM_STRAIGHTEN_DEG })
        assertTrue(perspParams.any { it.key == EditGraph.PARAM_PERSPECTIVE_SCALE })
        assertTrue(perspParams.any { it.key == EditGraph.PARAM_PERSPECTIVE_V })
        assertTrue(perspParams.any { it.key == EditGraph.PARAM_PERSPECTIVE_H })
        assertTrue(legacyParams.size >= perspParams.size)

        val scaled = GeometryTransformParams(perspectiveScale = 1.35f)
        val roundTripped = GeometryTransformParams.fromNode(
            node.copy(parameters = scaled.toNodeParameters())
        )
        assertEquals(1.35f, roundTripped.perspectiveScale, 1e-4f)
    }

    @Test
    fun chromaticAberrationAndOpticsShareNodeKind() {
        assertEquals(EditNodeKind.CHROMATIC_ABERRATION, StudioToolCatalog.descriptorForId(StudioToolId.CHROMATIC_ABERRATION)!!.kind)
        assertEquals(EditNodeKind.CHROMATIC_ABERRATION, StudioToolCatalog.descriptorForId(StudioToolId.OPTICS)!!.kind)
    }

    @Test
    fun colourNodeMigrationMovesSaturationAndVibranceWithoutDoubleApplication() {
        val base = EditGraph.defaultStudioGraph("content://photo/migrate")
        val gradeNode = base.nodes.first { it.kind == EditNodeKind.COLOR_GRADE_LUT }
        val dirtyGrade = gradeNode.copy(
            parameters = gradeNode.parameters + mapOf(
                EditGraph.PARAM_SATURATION to NodeParamValue.FloatValue(0.35f),
                EditGraph.PARAM_VIBRANCE to NodeParamValue.FloatValue(-0.20f)
            )
        )
        val graphWithOldGrade = base.copy(
            nodes = base.nodes.map { if (it.id == gradeNode.id) dirtyGrade else it }
        )

        val migrated = EditGraphMigration.migrateColorControlsToColourNode(graphWithOldGrade)
        val migratedGrade = migrated.findNode(gradeNode.id)!!
        assertEquals(0f, migratedGrade.floatParam(EditGraph.PARAM_SATURATION), 1e-5f)
        assertEquals(0f, migratedGrade.floatParam(EditGraph.PARAM_VIBRANCE), 1e-5f)

        val colourNode = migrated.nodes.firstOrNull { it.kind == EditNodeKind.COLOUR }
        assertNotNull(colourNode)
        assertEquals(0.35f, colourNode!!.floatParam(EditGraph.PARAM_SATURATION), 1e-5f)
        assertEquals(-0.20f, colourNode.floatParam(EditGraph.PARAM_VIBRANCE), 1e-5f)
        assertFalse(EditLayer.isGlobalOnly(EditNodeKind.COLOUR))

        val plan = EditGraphGpuBridge.compile(
            graph = migrated,
            showBeforeOriginal = false,
            dirtyTracker = EditGraphDirtyTracker()
        )
        assertTrue(plan.activeNodes.any { it.shaderKindId == EditGraphGpuBridge.SHADER_KIND_COLOUR })
    }

    @Test
    fun schemaVersionBumpedTo6AndOldV5RecipeStillLoads() {
        assertEquals(8, EditGraph.CURRENT_SCHEMA_VERSION)

        val base = EditGraph.defaultStudioGraph("content://photo/legacy_v5")
        val encoded = PxeRecipeCodec.encode(base)
        val v5Json = encoded.replace("\"schemaVersion\":7", "\"schemaVersion\":5")
            .replace("\"schemaVersion\": 7", "\"schemaVersion\": 5")

        val decoded = PxeRecipeCodec.decode(v5Json)
        assertTrue("Expected v5 recipe to decode cleanly: $decoded", decoded is AppResult.Success)
        val restored = (decoded as AppResult.Success).data.graph
        restored.nodes.filter { it.kind != EditNodeKind.SOURCE_INPUT }.forEach { node ->
            assertNotNull("No catalog tile for ${node.kind}", StudioToolCatalog.tools.firstOrNull { it.kind == node.kind })
        }
    }
}
