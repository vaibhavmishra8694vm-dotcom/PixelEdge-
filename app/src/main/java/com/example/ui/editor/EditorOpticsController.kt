package com.example.ui.editor

import android.graphics.Bitmap
import com.example.core.common.ResourceLeaseManager
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphHistoryManager
import com.example.core.graph.EditNodeId
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import com.example.core.imaging.ChromaticAberrationEstimator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs

/**
 * Coordinates the global "Optics" tool:
 * - One-shot cancellable automatic lateral Chromatic Aberration analysis (`ChromaticAberrationEstimator`)
 * - Embedded DNG lens profile toggle (`WarpRectilinear` / `FixVignetteRadial`, honest `GainMap` reporting)
 * - Synced Distortion Correction (`CROP_TRANSFORM.lensDistortion`) & Vignetting (`VIGNETTE_OPTICS.amount`)
 * - Deterministic undoable mutations and clean Reset.
 */
internal class EditorOpticsController(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<EditorUiState>,
    private val effects: MutableSharedFlow<EditorEffect>,
    private val historyManager: EditGraphHistoryManager,
    private val proxyBitmapLeases: ResourceLeaseManager<Bitmap>,
    private val syncHistoryToUiState: (scheduleAutoSave: Boolean) -> Unit
) {
    private var caAnalysisJob: Job? = null

    fun toggleAutoChromaticAberration(enabled: Boolean) {
        if (!enabled) {
            cancelAnalysis()
            val current = historyManager.state().currentGraph
            val (ensured, caId) = EditorGraphMutations.selectOrInsertToolNode(
                current,
                EditNodeKind.CHROMATIC_ABERRATION
            )
            val updated = ensured.updateNode(caId) { node ->
                val autoR = node.floatParam(EditGraph.PARAM_OPTICS_AUTO_RED_CYAN, 0f)
                val autoB = node.floatParam(EditGraph.PARAM_OPTICS_AUTO_BLUE_YELLOW, 0f)
                val autoD = node.floatParam(EditGraph.PARAM_OPTICS_AUTO_DEFRINGE, 0f)
                val curR = node.floatParam(EditGraph.PARAM_CA_RED_CYAN, 0f)
                val curB = node.floatParam(EditGraph.PARAM_CA_BLUE_YELLOW, 0f)
                val curD = node.floatParam(EditGraph.PARAM_CA_DEFRINGE, 0f)
                val nextParams = node.parameters.toMutableMap().apply {
                    put(EditGraph.PARAM_CA_AUTO_ENABLED, NodeParamValue.BoolValue(false))
                    put(EditGraph.PARAM_CA_RED_CYAN, NodeParamValue.FloatValue((curR - autoR).coerceIn(-1f, 1f)))
                    put(EditGraph.PARAM_CA_BLUE_YELLOW, NodeParamValue.FloatValue((curB - autoB).coerceIn(-1f, 1f)))
                    put(EditGraph.PARAM_CA_DEFRINGE, NodeParamValue.FloatValue((curD - autoD).coerceIn(0f, 1f)))
                    put(EditGraph.PARAM_OPTICS_AUTO_RED_CYAN, NodeParamValue.FloatValue(0f))
                    put(EditGraph.PARAM_OPTICS_AUTO_BLUE_YELLOW, NodeParamValue.FloatValue(0f))
                    put(EditGraph.PARAM_OPTICS_AUTO_DEFRINGE, NodeParamValue.FloatValue(0f))
                }
                node.copy(parameters = nextParams)
            }
            historyManager.commit(updated, actionLabel = "Disable Auto CA")
            syncHistoryToUiState(true)
            return
        }

        if (uiState.value.canvasState !is EditorCanvasState.Ready) return
        val lease = proxyBitmapLeases.acquireLease() ?: return
        if (lease.value.isRecycled) {
            proxyBitmapLeases.releaseLease(lease)
            return
        }
        cancelAnalysis()
        uiState.update { it.copy(isAnalyzingChromaticAberration = true) }

        caAnalysisJob = scope.launch {
            try {
                val estimate = withContext(Dispatchers.Default) {
                    ChromaticAberrationEstimator.estimateFromBitmap(
                        bitmap = lease.value,
                        isCancelled = { caAnalysisJob?.isCancelled == true }
                    )
                }
                val current = historyManager.state().currentGraph
                val (ensured, caId) = EditorGraphMutations.selectOrInsertToolNode(
                    current,
                    EditNodeKind.CHROMATIC_ABERRATION
                )
                val updated = ensured.updateNode(caId) { node ->
                    val prevAutoR = node.floatParam(EditGraph.PARAM_OPTICS_AUTO_RED_CYAN, 0f)
                    val prevAutoB = node.floatParam(EditGraph.PARAM_OPTICS_AUTO_BLUE_YELLOW, 0f)
                    val prevAutoD = node.floatParam(EditGraph.PARAM_OPTICS_AUTO_DEFRINGE, 0f)
                    val profileR = node.floatParam(EditGraph.PARAM_OPTICS_PROFILE_CA_R, 0f)
                    val profileB = node.floatParam(EditGraph.PARAM_OPTICS_PROFILE_CA_B, 0f)
                    val baseR = (node.floatParam(EditGraph.PARAM_CA_RED_CYAN, 0f) - prevAutoR)
                    val baseB = (node.floatParam(EditGraph.PARAM_CA_BLUE_YELLOW, 0f) - prevAutoB)
                    val baseD = (node.floatParam(EditGraph.PARAM_CA_DEFRINGE, 0f) - prevAutoD)
                    val finalR = (if (abs(baseR - profileR) < 0.001f) profileR else baseR) + estimate.redCyanShift
                    val finalB = (if (abs(baseB - profileB) < 0.001f) profileB else baseB) + estimate.blueYellowShift
                    val finalD = baseD.coerceAtLeast(0f) + estimate.defringeAmount
                    val nextParams = node.parameters.toMutableMap().apply {
                        put(EditGraph.PARAM_CA_AUTO_ENABLED, NodeParamValue.BoolValue(true))
                        put(EditGraph.PARAM_OPTICS_AUTO_RED_CYAN, NodeParamValue.FloatValue(estimate.redCyanShift))
                        put(EditGraph.PARAM_OPTICS_AUTO_BLUE_YELLOW, NodeParamValue.FloatValue(estimate.blueYellowShift))
                        put(EditGraph.PARAM_OPTICS_AUTO_DEFRINGE, NodeParamValue.FloatValue(estimate.defringeAmount))
                        put(EditGraph.PARAM_CA_RED_CYAN, NodeParamValue.FloatValue(finalR.coerceIn(-1f, 1f)))
                        put(EditGraph.PARAM_CA_BLUE_YELLOW, NodeParamValue.FloatValue(finalB.coerceIn(-1f, 1f)))
                        put(EditGraph.PARAM_CA_DEFRINGE, NodeParamValue.FloatValue(finalD.coerceIn(0f, 1f)))
                    }
                    node.copy(isEnabled = true, parameters = nextParams)
                }
                historyManager.commit(updated, actionLabel = "Auto Chromatic Aberration")
                syncHistoryToUiState(true)
                val hasCorrection = abs(estimate.redCyanShift) > 0.001f ||
                    abs(estimate.blueYellowShift) > 0.001f ||
                    estimate.defringeAmount > 0.001f
                val msg = if (hasCorrection) {
                    String.format(
                        Locale.US,
                        "Auto CA applied (R/C %+.0f, B/Y %+.0f, Defringe %.0f)",
                        estimate.redCyanShift * 100f,
                        estimate.blueYellowShift * 100f,
                        estimate.defringeAmount * 100f
                    )
                } else {
                    "No significant color fringing detected"
                }
                effects.emit(EditorEffect.ShowMessage(msg))
            } catch (_: CancellationException) {
                // User toggled off, reset, or left screen; keep state clean.
            } finally {
                proxyBitmapLeases.releaseLease(lease)
                uiState.update { it.copy(isAnalyzingChromaticAberration = false) }
            }
        }
    }

    fun setOpticsCaParam(key: String, value: Float) {
        val current = historyManager.state().currentGraph
        val (ensured, caId) = EditorGraphMutations.selectOrInsertToolNode(
            current,
            EditNodeKind.CHROMATIC_ABERRATION
        )
        val clamped = if (key == EditGraph.PARAM_CA_DEFRINGE) {
            value.coerceIn(0f, 1f)
        } else {
            value.coerceIn(-1f, 1f)
        }
        val updated = ensured.updateParameter(caId, key, NodeParamValue.FloatValue(clamped))
        historyManager.commit(updated, actionLabel = "Optics Adjust", coalesceSameAction = true)
        syncHistoryToUiState(true)
    }

    fun toggleEmbeddedLensProfile(enabled: Boolean) {
        val ready = uiState.value.canvasState as? EditorCanvasState.Ready ?: return
        val profile = ready.descriptor.dngMetadata?.lensProfile
        if (enabled && (profile == null || !profile.hasApplicableCorrections)) {
            return
        }

        val current = historyManager.state().currentGraph
        val (withCa, caId) = EditorGraphMutations.selectOrInsertToolNode(
            current,
            EditNodeKind.CHROMATIC_ABERRATION
        )
        val caNode = withCa.findNode(caId) ?: return
        val oldProfDist = caNode.floatParam(EditGraph.PARAM_OPTICS_PROFILE_DISTORTION, 0f)
        val oldProfVig = caNode.floatParam(EditGraph.PARAM_OPTICS_PROFILE_VIGNETTE, 0f)
        val oldProfCaR = caNode.floatParam(EditGraph.PARAM_OPTICS_PROFILE_CA_R, 0f)
        val oldProfCaB = caNode.floatParam(EditGraph.PARAM_OPTICS_PROFILE_CA_B, 0f)

        val aspect = ready.descriptor.width.toFloat() /
            ready.descriptor.height.coerceAtLeast(1).toFloat()
        val corr = if (enabled && profile != null) {
            profile.toOpticsCorrections(aspect)
        } else {
            null
        }
        val newProfDist = corr?.lensDistortion ?: 0f
        val newProfVig = corr?.vignetteAmount ?: 0f
        val newProfCaR = corr?.redCyanShift ?: 0f
        val newProfCaB = corr?.blueYellowShift ?: 0f

        var nextGraph = withCa.updateNode(caId) { node ->
            val curR = node.floatParam(EditGraph.PARAM_CA_RED_CYAN, 0f)
            val curB = node.floatParam(EditGraph.PARAM_CA_BLUE_YELLOW, 0f)
            val nextParams = node.parameters.toMutableMap().apply {
                put(EditGraph.PARAM_OPTICS_PROFILE_ENABLED, NodeParamValue.BoolValue(enabled))
                put(EditGraph.PARAM_OPTICS_PROFILE_DISTORTION, NodeParamValue.FloatValue(newProfDist))
                put(EditGraph.PARAM_OPTICS_PROFILE_VIGNETTE, NodeParamValue.FloatValue(newProfVig))
                put(EditGraph.PARAM_OPTICS_PROFILE_CA_R, NodeParamValue.FloatValue(newProfCaR))
                put(EditGraph.PARAM_OPTICS_PROFILE_CA_B, NodeParamValue.FloatValue(newProfCaB))
                put(
                    EditGraph.PARAM_CA_RED_CYAN,
                    NodeParamValue.FloatValue((curR - oldProfCaR + newProfCaR).coerceIn(-1f, 1f))
                )
                put(
                    EditGraph.PARAM_CA_BLUE_YELLOW,
                    NodeParamValue.FloatValue((curB - oldProfCaB + newProfCaB).coerceIn(-1f, 1f))
                )
            }
            node.copy(isEnabled = true, parameters = nextParams)
        }

        // Apply delta to CROP_TRANSFORM.lensDistortion (reuse existing geometry node)
        val distDelta = newProfDist - oldProfDist
        if (abs(distDelta) > 0.0001f) {
            val (withCrop, cropId) = EditorGraphMutations.selectOrInsertToolNode(
                nextGraph,
                EditNodeKind.CROP_TRANSFORM
            )
            nextGraph = EditorGraphMutations.updateGeometryParams(withCrop, cropId) { geom ->
                geom.copy(lensDistortion = (geom.lensDistortion + distDelta).coerceIn(-1f, 1f))
            }
        }

        // Apply delta to VIGNETTE_OPTICS.amount (reuse existing vignette node)
        val vigDelta = newProfVig - oldProfVig
        if (abs(vigDelta) > 0.0001f) {
            val (withVig, vigId) = EditorGraphMutations.selectOrInsertToolNode(
                nextGraph,
                EditNodeKind.VIGNETTE_OPTICS
            )
            nextGraph = withVig.updateNode(vigId) { vig ->
                val curAmt = vig.floatParam(EditGraph.PARAM_VIGNETTE_AMOUNT, 0f)
                val nextParams = vig.parameters.toMutableMap().apply {
                    put(
                        EditGraph.PARAM_VIGNETTE_AMOUNT,
                        NodeParamValue.FloatValue((curAmt + vigDelta).coerceIn(-1f, 1f))
                    )
                }
                vig.copy(isEnabled = true, parameters = nextParams)
            }
        }

        historyManager.commit(
            nextGraph,
            actionLabel = if (enabled) "Enable Lens Corrections" else "Disable Lens Corrections"
        )
        syncHistoryToUiState(true)
        scope.launch {
            effects.emit(
                EditorEffect.ShowMessage(
                    if (enabled) "Embedded DNG lens profile applied" else "Embedded DNG lens profile turned off"
                )
            )
        }
    }

    fun setLensDistortion(value: Float) {
        val current = historyManager.state().currentGraph
        val (withCrop, cropId) = EditorGraphMutations.selectOrInsertToolNode(
            current,
            EditNodeKind.CROP_TRANSFORM
        )
        val next = EditorGraphMutations.updateGeometryParams(withCrop, cropId) { geom ->
            geom.copy(lensDistortion = value.coerceIn(-1f, 1f))
        }
        historyManager.commit(next, actionLabel = "Distortion Correction", coalesceSameAction = true)
        syncHistoryToUiState(true)
    }

    fun setOpticsVignette(value: Float) {
        val current = historyManager.state().currentGraph
        val (withVig, vigId) = EditorGraphMutations.selectOrInsertToolNode(
            current,
            EditNodeKind.VIGNETTE_OPTICS
        )
        val next = withVig.updateNode(vigId) { vig ->
            val nextParams = vig.parameters.toMutableMap().apply {
                put(
                    EditGraph.PARAM_VIGNETTE_AMOUNT,
                    NodeParamValue.FloatValue(value.coerceIn(-1f, 1f))
                )
            }
            vig.copy(isEnabled = true, parameters = nextParams)
        }
        historyManager.commit(next, actionLabel = "Vignetting Correction", coalesceSameAction = true)
        syncHistoryToUiState(true)
    }

    fun resetOptics() {
        cancelAnalysis()
        val current = historyManager.state().currentGraph
        val caNode = current.nodes.firstOrNull { it.kind == EditNodeKind.CHROMATIC_ABERRATION }
        val oldProfDist = caNode?.floatParam(EditGraph.PARAM_OPTICS_PROFILE_DISTORTION, 0f) ?: 0f
        val oldProfVig = caNode?.floatParam(EditGraph.PARAM_OPTICS_PROFILE_VIGNETTE, 0f) ?: 0f

        var nextGraph = current
        if (caNode != null) {
            nextGraph = nextGraph.updateNode(caNode.id) { node ->
                EditGraph.defaultNodeForKind(EditNodeKind.CHROMATIC_ABERRATION, node.id)
            }
        }
        if (abs(oldProfDist) > 0.0001f) {
            nextGraph.nodes.firstOrNull { it.kind == EditNodeKind.CROP_TRANSFORM }?.let { crop ->
                nextGraph = EditorGraphMutations.updateGeometryParams(nextGraph, crop.id) { geom ->
                    geom.copy(lensDistortion = (geom.lensDistortion - oldProfDist).coerceIn(-1f, 1f))
                }
            }
        }
        if (abs(oldProfVig) > 0.0001f) {
            nextGraph.nodes.firstOrNull { it.kind == EditNodeKind.VIGNETTE_OPTICS }?.let { vig ->
                nextGraph = nextGraph.updateNode(vig.id) { node ->
                    val curAmt = node.floatParam(EditGraph.PARAM_VIGNETTE_AMOUNT, 0f)
                    val nextParams = node.parameters.toMutableMap().apply {
                        put(
                            EditGraph.PARAM_VIGNETTE_AMOUNT,
                            NodeParamValue.FloatValue((curAmt - oldProfVig).coerceIn(-1f, 1f))
                        )
                    }
                    node.copy(parameters = nextParams)
                }
            }
        }
        if (nextGraph != current) {
            historyManager.commit(nextGraph, actionLabel = "Reset Optics")
            syncHistoryToUiState(true)
            scope.launch { effects.emit(EditorEffect.ShowMessage("Optics reset")) }
        }
    }

    fun cancelAnalysis() {
        caAnalysisJob?.cancel()
        caAnalysisJob = null
        uiState.update { it.copy(isAnalyzingChromaticAberration = false) }
    }
}
