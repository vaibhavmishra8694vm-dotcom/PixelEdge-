package com.example.ui.editor

import android.graphics.Bitmap
import android.net.Uri
import com.example.R
import com.example.core.common.AppResult
import com.example.core.common.ResourceLeaseManager
import com.example.core.graph.EditGraph
import com.example.core.graph.EditGraphHistoryManager
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import com.example.core.imaging.ChromaticAberrationEstimator
import com.example.core.imaging.lens.LensMatchQuery
import com.example.core.imaging.lens.LensProfileEntry
import com.example.core.imaging.lens.LensProfileRepository
import com.example.core.imaging.lens.LensProfileSource
import com.example.core.imaging.raw.DngOpticsCorrections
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
 * - Lens profile resolution in priority order:
 *   1. Embedded DNG opcodes (`WarpRectilinear` / `FixVignetteRadial`, honest `GainMap` reporting)
 *   2. User-imported Lensfun XML files (`filesDir/lens_profiles/`)
 *   3. Bundled official Lensfun database (`assets/lens_profiles/lensfun_db.xml.gz`, CC BY-SA 3.0)
 * - Synced Distortion Correction (`CROP_TRANSFORM.lensDistortion`) & Vignetting (`VIGNETTE_OPTICS.amount`)
 * - Deterministic undoable mutations saved in drafts, snapshots, and `.pxe` recipes.
 */
internal class EditorOpticsController(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<EditorUiState>,
    private val effects: MutableSharedFlow<EditorEffect>,
    private val historyManager: EditGraphHistoryManager,
    private val proxyBitmapLeases: ResourceLeaseManager<Bitmap>,
    private val syncHistoryToUiState: (scheduleAutoSave: Boolean) -> Unit,
    private val lensProfileRepository: LensProfileRepository? = null
) {
    private var caAnalysisJob: Job? = null
    private var lensMatchJob: Job? = null
    private var lensSearchJob: Job? = null

    fun refreshLensProfileMatch(force: Boolean = false) {
        val repo = lensProfileRepository ?: return
        val ready = uiState.value.canvasState as? EditorCanvasState.Ready ?: return
        val uriKey = uiState.value.uriString
        if (!force && uiState.value.lensProfileState.matchResolvedForUri == uriKey) return

        lensMatchJob?.cancel()
        uiState.update {
            it.copy(lensProfileState = it.lensProfileState.copy(isLoadingMatch = true))
        }
        lensMatchJob = scope.launch {
            val summary = repo.getSummary()
            val camInfo = ready.descriptor.rawCameraInfo
            val aspect = ready.descriptor.width.toFloat() /
                ready.descriptor.height.coerceAtLeast(1).toFloat()
            val query = LensMatchQuery(
                cameraMake = camInfo?.make,
                cameraModel = camInfo?.model,
                lensModel = camInfo?.lens,
                focalLengthMm = camInfo?.focalLengthMm,
                apertureFNumber = camInfo?.apertureFNumber,
                imageAspect = aspect
            )
            val result = repo.matchForPhoto(query, ready.descriptor.dngMetadata?.lensProfile)
            uiState.update {
                it.copy(
                    lensProfileState = it.lensProfileState.copy(
                        isLoadingMatch = false,
                        matchResolvedForUri = uriKey,
                        databaseSummary = summary,
                        autoMatchedLens = result.bestMatch?.lens,
                        autoMatchCandidates = result.candidates
                    )
                )
            }
        }
    }

    fun openLensProfilePicker() {
        val initialQuery = (uiState.value.canvasState as? EditorCanvasState.Ready)
            ?.descriptor?.rawCameraInfo?.lens.orEmpty()
        uiState.update {
            it.copy(
                lensProfileState = it.lensProfileState.copy(
                    isPickerOpen = true,
                    pickerQuery = initialQuery
                )
            )
        }
        refreshLensProfileMatch(force = false)
        searchLensProfiles(initialQuery)
    }

    fun dismissLensProfilePicker() {
        lensSearchJob?.cancel()
        uiState.update {
            it.copy(
                lensProfileState = it.lensProfileState.copy(
                    isPickerOpen = false,
                    isSearchingPicker = false
                )
            )
        }
    }

    fun searchLensProfiles(query: String) {
        val repo = lensProfileRepository ?: return
        uiState.update {
            it.copy(
                lensProfileState = it.lensProfileState.copy(
                    pickerQuery = query,
                    isSearchingPicker = true
                )
            )
        }
        lensSearchJob?.cancel()
        lensSearchJob = scope.launch {
            val matches = repo.searchLenses(query = query, limit = 40)
            uiState.update {
                it.copy(
                    lensProfileState = it.lensProfileState.copy(
                        pickerResults = matches,
                        isSearchingPicker = false
                    )
                )
            }
        }
    }

    fun selectLensProfile(entry: LensProfileEntry) {
        val ready = uiState.value.canvasState as? EditorCanvasState.Ready ?: return
        val camInfo = ready.descriptor.rawCameraInfo
        val aspect = ready.descriptor.width.toFloat() /
            ready.descriptor.height.coerceAtLeast(1).toFloat()
        val corr = entry.toOpticsCorrections(
            focalLengthMm = camInfo?.focalLengthMm,
            apertureFNumber = camInfo?.apertureFNumber,
            imageAspect = aspect
        )
        applyOpticsProfileDelta(
            enabled = true,
            corrections = corr,
            profileId = entry.id,
            profileSource = entry.source,
            profileLabel = entry.displayName,
            actionLabel = "Apply Lens Profile"
        )
        dismissLensProfilePicker()
        scope.launch {
            effects.emit(
                EditorEffect.ShowStringRes(
                    R.string.editor_optics_lensfun_applied_msg,
                    listOf(entry.displayName)
                )
            )
        }
    }

    fun clearLensProfileSelection() {
        applyOpticsProfileDelta(
            enabled = false,
            corrections = DngOpticsCorrections(),
            profileId = "",
            profileSource = LensProfileSource.NONE,
            profileLabel = "",
            actionLabel = "Clear Lens Profile"
        )
        dismissLensProfilePicker()
        scope.launch {
            effects.emit(EditorEffect.ShowStringRes(R.string.editor_optics_profile_cleared_msg))
        }
    }

    fun importLensProfileXml(uri: Uri) {
        val repo = lensProfileRepository ?: return
        uiState.update {
            it.copy(lensProfileState = it.lensProfileState.copy(isImportingXml = true))
        }
        scope.launch {
            when (val res = repo.importXmlFromUri(uri)) {
                is AppResult.Success -> {
                    uiState.update {
                        it.copy(lensProfileState = it.lensProfileState.copy(isImportingXml = false))
                    }
                    refreshLensProfileMatch(force = true)
                    if (uiState.value.lensProfileState.isPickerOpen) {
                        searchLensProfiles(uiState.value.lensProfileState.pickerQuery)
                    }
                    effects.emit(
                        EditorEffect.ShowStringRes(
                            R.string.editor_optics_import_success,
                            listOf(res.data.lenses.size, res.data.sourceLabel)
                        )
                    )
                }
                is AppResult.Error -> {
                    uiState.update {
                        it.copy(lensProfileState = it.lensProfileState.copy(isImportingXml = false))
                    }
                    effects.emit(EditorEffect.ShowMessage(res.message))
                }
                AppResult.Loading -> Unit
            }
        }
    }

    fun removeImportedLensProfile(fileName: String) {
        val repo = lensProfileRepository ?: return
        scope.launch {
            val removed = repo.removeImportedFile(fileName)
            if (removed) {
                refreshLensProfileMatch(force = true)
                if (uiState.value.lensProfileState.isPickerOpen) {
                    searchLensProfiles(uiState.value.lensProfileState.pickerQuery)
                }
                effects.emit(
                    EditorEffect.ShowStringRes(
                        R.string.editor_optics_import_removed,
                        listOf(fileName)
                    )
                )
            }
        }
    }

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

    /**
     * Toggles the best available lens profile using the honest priority order:
     * 1. Embedded DNG opcode (`WarpRectilinear` / `FixVignetteRadial`)
     * 2. Previously selected Lensfun profile stored on the node (re-resolved by ID)
     * 3. Auto-matched Lensfun profile (user-imported XML first, then bundled Lensfun DB)
     */
    fun toggleLensProfile(enabled: Boolean) {
        val ready = uiState.value.canvasState as? EditorCanvasState.Ready ?: return
        val dngProfile = ready.descriptor.dngMetadata?.lensProfile
        val lensState = uiState.value.lensProfileState
        val aspect = ready.descriptor.width.toFloat() /
            ready.descriptor.height.coerceAtLeast(1).toFloat()
        val camInfo = ready.descriptor.rawCameraInfo

        if (!enabled) {
            applyOpticsProfileDelta(
                enabled = false,
                corrections = DngOpticsCorrections(),
                profileId = "",
                profileSource = LensProfileSource.NONE,
                profileLabel = "",
                actionLabel = "Disable Lens Corrections"
            )
            scope.launch {
                effects.emit(EditorEffect.ShowStringRes(R.string.editor_optics_profile_cleared_msg))
            }
            return
        }

        if (dngProfile?.hasApplicableCorrections == true) {
            val corr = dngProfile.toOpticsCorrections(aspect)
            applyOpticsProfileDelta(
                enabled = true,
                corrections = corr,
                profileId = "embedded_dng",
                profileSource = LensProfileSource.EMBEDDED_DNG,
                profileLabel = "Embedded DNG opcode",
                actionLabel = "Enable Lens Corrections"
            )
            scope.launch {
                effects.emit(EditorEffect.ShowStringRes(R.string.editor_optics_profile_applied_msg))
            }
            return
        }

        val currentCa = historyManager.state().currentGraph.nodes
            .firstOrNull { it.kind == EditNodeKind.CHROMATIC_ABERRATION }
        val storedId = currentCa?.stringParam(EditGraph.PARAM_OPTICS_PROFILE_ID).orEmpty()

        val matched = lensState.autoMatchedLens
        if (matched != null && (storedId.isEmpty() || storedId == matched.id)) {
            selectLensProfile(matched)
            return
        }
        val repo = lensProfileRepository
        if (repo != null && storedId.isNotEmpty()) {
            scope.launch {
                val found = repo.findById(storedId)
                if (found != null) {
                    selectLensProfile(found)
                } else if (matched != null) {
                    selectLensProfile(matched)
                } else {
                    openLensProfilePicker()
                }
            }
            return
        }
        // No auto match yet -> open the searchable offline Lensfun picker
        openLensProfilePicker()
    }

    private fun applyOpticsProfileDelta(
        enabled: Boolean,
        corrections: DngOpticsCorrections,
        profileId: String,
        profileSource: LensProfileSource,
        profileLabel: String,
        actionLabel: String
    ) {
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

        val newProfDist = if (enabled) corrections.lensDistortion else 0f
        val newProfVig = if (enabled) corrections.vignetteAmount else 0f
        val newProfCaR = if (enabled) corrections.redCyanShift else 0f
        val newProfCaB = if (enabled) corrections.blueYellowShift else 0f

        var nextGraph = withCa.updateNode(caId) { node ->
            val curR = node.floatParam(EditGraph.PARAM_CA_RED_CYAN, 0f)
            val curB = node.floatParam(EditGraph.PARAM_CA_BLUE_YELLOW, 0f)
            val nextParams = node.parameters.toMutableMap().apply {
                put(EditGraph.PARAM_OPTICS_PROFILE_ENABLED, NodeParamValue.BoolValue(enabled))
                put(EditGraph.PARAM_OPTICS_PROFILE_DISTORTION, NodeParamValue.FloatValue(newProfDist))
                put(EditGraph.PARAM_OPTICS_PROFILE_VIGNETTE, NodeParamValue.FloatValue(newProfVig))
                put(EditGraph.PARAM_OPTICS_PROFILE_CA_R, NodeParamValue.FloatValue(newProfCaR))
                put(EditGraph.PARAM_OPTICS_PROFILE_CA_B, NodeParamValue.FloatValue(newProfCaB))
                put(EditGraph.PARAM_OPTICS_PROFILE_ID, NodeParamValue.StringValue(if (enabled) profileId else ""))
                put(
                    EditGraph.PARAM_OPTICS_PROFILE_SOURCE,
                    NodeParamValue.StringValue(if (enabled) profileSource.code else LensProfileSource.NONE.code)
                )
                put(EditGraph.PARAM_OPTICS_PROFILE_LABEL, NodeParamValue.StringValue(if (enabled) profileLabel else ""))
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

        historyManager.commit(nextGraph, actionLabel = actionLabel)
        syncHistoryToUiState(true)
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
        lensMatchJob?.cancel()
        lensMatchJob = null
        lensSearchJob?.cancel()
        lensSearchJob = null
        uiState.update { it.copy(isAnalyzingChromaticAberration = false) }
    }
}
