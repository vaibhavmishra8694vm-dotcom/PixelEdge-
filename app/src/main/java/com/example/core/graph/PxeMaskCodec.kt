package com.example.core.graph

import com.example.core.imaging.MaskBrushPoint
import com.example.core.imaging.MaskBrushStroke
import com.example.core.imaging.MaskCombineMode
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.MaskRefinementParams
import com.example.core.imaging.MaskShapeKind
import com.example.core.imaging.NodeMaskStack
import com.example.core.imaging.SelectionMaskEngine
import com.example.core.imaging.SubjectMaskTarget
import com.example.core.imaging.SubjectSegmentationEngine

/**
 * Structured backward-compatible `.pxe` JSON encoder/decoder for [NodeMaskStack],
 * supporting radial gradients, linear gradients, resolution-independent freehand brush/eraser
 * strokes, luminance ranges, color ranges, boolean combine modes, edge-aware refinement,
 * and global invert/opacity.
 */
internal object PxeMaskCodec {

    fun encodeMaskStack(stack: NodeMaskStack): Map<String, Any?> {
        val clean = stack.sanitized()
        val out = linkedMapOf<String, Any?>(
            "inverted" to clean.inverted,
            "opacity" to clean.clampedOpacity.toDouble(),
            "components" to clean.components.map { encodeComponent(it) }
        )
        if (!clean.refinement.isNeutral()) {
            val r = clean.refinement
            out["refinement"] = linkedMapOf<String, Any?>(
                "edgeSnap" to r.edgeSnap.toDouble(),
                "featherRadius" to r.featherRadius.toDouble(),
                "shiftEdge" to r.shiftEdge.toDouble(),
                "density" to r.density.toDouble()
            )
        }
        return out
    }

    fun decodeMaskStack(raw: Map<*, *>): NodeMaskStack? {
        val inverted = raw["inverted"] as? Boolean ?: false
        val opacity = (raw["opacity"] as? Number)?.toFloat() ?: 1f
        if (!opacity.isFinite()) return null
        val rawComps = raw["components"] as? List<*> ?: return null
        val comps = ArrayList<MaskComponent>(rawComps.size)
        for (item in rawComps) {
            val map = item as? Map<*, *> ?: return null
            val comp = decodeComponent(map) ?: return null
            comps.add(comp)
        }
        val refinement = when (val rawRef = raw["refinement"]) {
            null -> MaskRefinementParams()
            is Map<*, *> -> {
                val edgeSnap = readFiniteFloat(rawRef, "edgeSnap", MaskRefinementParams.DEFAULT_EDGE_SNAP) ?: return null
                val featherRadius = readFiniteFloat(rawRef, "featherRadius", MaskRefinementParams.DEFAULT_FEATHER) ?: return null
                val shiftEdge = readFiniteFloat(rawRef, "shiftEdge", MaskRefinementParams.DEFAULT_SHIFT_EDGE) ?: return null
                val density = readFiniteFloat(rawRef, "density", MaskRefinementParams.DEFAULT_DENSITY) ?: return null
                MaskRefinementParams(
                    edgeSnap = edgeSnap,
                    featherRadius = featherRadius,
                    shiftEdge = shiftEdge,
                    density = density
                ).sanitized()
            }
            else -> return null
        }
        return NodeMaskStack(
            components = comps,
            inverted = inverted,
            opacity = opacity.coerceIn(0f, 1f),
            refinement = refinement
        ).sanitized()
    }

    private fun encodeComponent(comp: MaskComponent): Map<String, Any?> {
        val base = linkedMapOf<String, Any?>(
            "id" to comp.id,
            "label" to comp.label,
            "isEnabled" to comp.isEnabled,
            "combineMode" to comp.combineMode.name,
            "inverted" to comp.inverted,
            "opacity" to comp.opacity.toDouble()
        )
        when (comp) {
            is MaskComponent.RadialGradient -> {
                base["type"] = "radial"
                base["cx"] = comp.centerX.toDouble()
                base["cy"] = comp.centerY.toDouble()
                base["rx"] = comp.radiusX.toDouble()
                base["ry"] = comp.radiusY.toDouble()
                base["rotDeg"] = comp.rotationDeg.toDouble()
                base["feather"] = comp.feather.toDouble()
            }
            is MaskComponent.LinearGradient -> {
                base["type"] = "linear"
                base["x1"] = comp.startX.toDouble()
                base["y1"] = comp.startY.toDouble()
                base["x2"] = comp.endX.toDouble()
                base["y2"] = comp.endY.toDouble()
                base["feather"] = comp.feather.toDouble()
            }
            is MaskComponent.BrushLayer -> {
                base["type"] = "brush"
                base["strokes"] = comp.strokes.map { stroke ->
                    val flatPts = ArrayList<Double>(stroke.points.size * 2)
                    for (pt in stroke.points) {
                        flatPts.add(pt.x.toDouble())
                        flatPts.add(pt.y.toDouble())
                    }
                    linkedMapOf<String, Any?>(
                        "id" to stroke.id,
                        "size" to stroke.size.toDouble(),
                        "feather" to stroke.feather.toDouble(),
                        "flow" to stroke.flow.toDouble(),
                        "opacity" to stroke.opacity.toDouble(),
                        "isEraser" to stroke.isEraser,
                        "pts" to flatPts
                    )
                }
            }
            is MaskComponent.LuminanceRange -> {
                base["type"] = "luma"
                base["targetHighlights"] = comp.targetHighlights
                base["feather"] = comp.feather.toDouble()
                base["minLuminance"] = comp.minLuminance.toDouble()
                base["maxLuminance"] = comp.maxLuminance.toDouble()
                base["lowFeather"] = comp.lowFeather.toDouble()
                base["highFeather"] = comp.highFeather.toDouble()
            }
            is MaskComponent.ColorRange -> {
                base["type"] = "colorRange"
                base["sampleX"] = comp.sampleX.toDouble()
                base["sampleY"] = comp.sampleY.toDouble()
                base["targetR"] = comp.targetR.toDouble()
                base["targetG"] = comp.targetG.toDouble()
                base["targetB"] = comp.targetB.toDouble()
                base["colorTolerance"] = comp.colorTolerance.toDouble()
                base["smoothness"] = comp.smoothness.toDouble()
                base["lumaWeight"] = comp.lumaWeight.toDouble()
            }
            is MaskComponent.SubjectSegmentation -> {
                base["type"] = "subject"
                base["target"] = comp.target.name
                base["maskWidth"] = comp.maskWidth
                base["maskHeight"] = comp.maskHeight
                base["confidence"] = comp.confidence.toDouble()
                base["isFallback"] = comp.isFallback
                if (comp.engineLabel.isNotBlank()) {
                    base["engineLabel"] = comp.engineLabel
                }
                if (comp.usedMlModel) {
                    base["usedMlModel"] = true
                }
                if (comp.alphaB64.isNotBlank()) {
                    base["alphaB64"] = comp.alphaB64
                }
            }
            is MaskComponent.Lasso -> {
                base["type"] = "lasso"
                base["feather"] = comp.feather.toDouble()
                base["isPolygonMode"] = comp.isPolygonMode
                val flatPts = ArrayList<Double>(comp.points.size * 2)
                for (pt in comp.points) {
                    flatPts.add(pt.x.toDouble())
                    flatPts.add(pt.y.toDouble())
                }
                base["pts"] = flatPts
            }
            is MaskComponent.Shape -> {
                base["type"] = "shape"
                base["shapeKind"] = comp.shapeKind.name
                base["cx"] = comp.centerX.toDouble()
                base["cy"] = comp.centerY.toDouble()
                base["hw"] = comp.halfWidth.toDouble()
                base["hh"] = comp.halfHeight.toDouble()
                base["rotDeg"] = comp.rotationDeg.toDouble()
                base["feather"] = comp.feather.toDouble()
                base["cornerRadius"] = comp.cornerRadius.toDouble()
            }
            is MaskComponent.MagicWand -> {
                base["type"] = "magicWand"
                base["seedX"] = comp.seedX.toDouble()
                base["seedY"] = comp.seedY.toDouble()
                base["tolerance"] = comp.tolerance.toDouble()
                base["contiguous"] = comp.contiguous
                base["feather"] = comp.feather.toDouble()
                base["maskWidth"] = comp.maskWidth
                base["maskHeight"] = comp.maskHeight
                if (comp.alphaB64.isNotBlank()) {
                    base["alphaB64"] = comp.alphaB64
                }
            }
        }
        return base
    }

    private fun decodeComponent(map: Map<*, *>): MaskComponent? {
        val type = map["type"] as? String ?: return null
        val id = (map["id"] as? String)?.takeIf { it.isNotBlank() } ?: return null
        val label = (map["label"] as? String)?.takeIf { it.isNotBlank() } ?: "Mask"
        val isEnabled = map["isEnabled"] as? Boolean ?: true
        val combineStr = map["combineMode"] as? String ?: MaskCombineMode.ADD.name
        val combineMode = runCatching { MaskCombineMode.valueOf(combineStr) }.getOrNull() ?: return null
        val inverted = map["inverted"] as? Boolean ?: false
        val opacity = readFiniteFloat(map, "opacity", 1f) ?: return null

        return when (type) {
            "radial" -> {
                val cx = readFiniteFloat(map, "cx", 0.5f) ?: return null
                val cy = readFiniteFloat(map, "cy", 0.5f) ?: return null
                val rx = readFiniteFloat(map, "rx", 0.34f) ?: return null
                val ry = readFiniteFloat(map, "ry", 0.26f) ?: return null
                val rotDeg = readFiniteFloat(map, "rotDeg", 0f) ?: return null
                val feather = readFiniteFloat(map, "feather", 0.55f) ?: return null
                MaskComponent.RadialGradient(
                    id = id,
                    label = label,
                    isEnabled = isEnabled,
                    combineMode = combineMode,
                    inverted = inverted,
                    opacity = opacity,
                    centerX = cx,
                    centerY = cy,
                    radiusX = rx,
                    radiusY = ry,
                    rotationDeg = rotDeg,
                    feather = feather
                ).sanitized()
            }
            "linear" -> {
                val x1 = readFiniteFloat(map, "x1", 0.5f) ?: return null
                val y1 = readFiniteFloat(map, "y1", 0.18f) ?: return null
                val x2 = readFiniteFloat(map, "x2", 0.5f) ?: return null
                val y2 = readFiniteFloat(map, "y2", 0.72f) ?: return null
                val feather = readFiniteFloat(map, "feather", 0.65f) ?: return null
                MaskComponent.LinearGradient(
                    id = id,
                    label = label,
                    isEnabled = isEnabled,
                    combineMode = combineMode,
                    inverted = inverted,
                    opacity = opacity,
                    startX = x1,
                    startY = y1,
                    endX = x2,
                    endY = y2,
                    feather = feather
                ).sanitized()
            }
            "brush" -> {
                val rawStrokes = map["strokes"] as? List<*> ?: emptyList<Any?>()
                val strokeCountCap = minOf(rawStrokes.size, MaskBrushStroke.MAX_STROKES_PER_LAYER)
                val strokes = ArrayList<MaskBrushStroke>(strokeCountCap)
                for (stItem in rawStrokes) {
                    if (strokes.size >= MaskBrushStroke.MAX_STROKES_PER_LAYER) break
                    val stMap = stItem as? Map<*, *> ?: return null
                    val stId = (stMap["id"] as? String)?.takeIf { it.isNotBlank() } ?: "stroke"
                    val size = readFiniteFloat(stMap, "size", MaskBrushStroke.DEFAULT_BRUSH_SIZE) ?: return null
                    val feather = readFiniteFloat(stMap, "feather", MaskBrushStroke.DEFAULT_BRUSH_FEATHER) ?: return null
                    val flow = readFiniteFloat(stMap, "flow", MaskBrushStroke.DEFAULT_BRUSH_FLOW) ?: return null
                    val stOp = readFiniteFloat(stMap, "opacity", MaskBrushStroke.DEFAULT_BRUSH_OPACITY) ?: return null
                    val isEraser = stMap["isEraser"] as? Boolean ?: false
                    val rawPts = stMap["pts"] as? List<*> ?: return null
                    if (rawPts.size < 2 || rawPts.size % 2 != 0) return null
                    val ptCap = minOf(rawPts.size / 2, MaskBrushStroke.MAX_POINTS_PER_STROKE)
                    val pts = ArrayList<MaskBrushPoint>(ptCap)
                    var i = 0
                    while (i + 1 < rawPts.size && pts.size < MaskBrushStroke.MAX_POINTS_PER_STROKE) {
                        val px = (rawPts[i] as? Number)?.toFloat() ?: return null
                        val py = (rawPts[i + 1] as? Number)?.toFloat() ?: return null
                        if (!px.isFinite() || !py.isFinite()) return null
                        pts.add(MaskBrushPoint(px, py))
                        i += 2
                    }
                    strokes.add(
                        MaskBrushStroke(
                            id = stId,
                            points = pts,
                            size = size,
                            feather = feather,
                            flow = flow,
                            opacity = stOp,
                            isEraser = isEraser
                        ).sanitized()
                    )
                }
                MaskComponent.BrushLayer(
                    id = id,
                    label = label,
                    isEnabled = isEnabled,
                    combineMode = combineMode,
                    inverted = inverted,
                    opacity = opacity,
                    strokes = strokes
                ).sanitized()
            }
            "luma" -> {
                val targetHighlights = map["targetHighlights"] as? Boolean ?: true
                val feather = readFiniteFloat(map, "feather", 0.5f) ?: return null
                val minL = readFiniteFloat(
                    map,
                    "minLuminance",
                    MaskComponent.LuminanceRange.defaultMinLuminance(targetHighlights, feather)
                ) ?: return null
                val maxL = readFiniteFloat(
                    map,
                    "maxLuminance",
                    MaskComponent.LuminanceRange.defaultMaxLuminance(targetHighlights, feather)
                ) ?: return null
                val lowF = readFiniteFloat(
                    map,
                    "lowFeather",
                    MaskComponent.LuminanceRange.defaultLowFeather(targetHighlights, feather)
                ) ?: return null
                val highF = readFiniteFloat(
                    map,
                    "highFeather",
                    MaskComponent.LuminanceRange.defaultHighFeather(targetHighlights, feather)
                ) ?: return null
                MaskComponent.LuminanceRange(
                    id = id,
                    label = label,
                    isEnabled = isEnabled,
                    combineMode = combineMode,
                    inverted = inverted,
                    opacity = opacity,
                    targetHighlights = targetHighlights,
                    feather = feather,
                    minLuminance = minL,
                    maxLuminance = maxL,
                    lowFeather = lowF,
                    highFeather = highF
                ).sanitized()
            }
            "colorRange" -> {
                val sampleX = readFiniteFloat(map, "sampleX", 0.5f) ?: return null
                val sampleY = readFiniteFloat(map, "sampleY", 0.5f) ?: return null
                val targetR = readFiniteFloat(map, "targetR", 0.14f) ?: return null
                val targetG = readFiniteFloat(map, "targetG", 0.38f) ?: return null
                val targetB = readFiniteFloat(map, "targetB", 0.82f) ?: return null
                val tol = readFiniteFloat(map, "colorTolerance", MaskComponent.DEFAULT_COLOR_TOLERANCE) ?: return null
                val smooth = readFiniteFloat(map, "smoothness", MaskComponent.DEFAULT_COLOR_SMOOTHNESS) ?: return null
                val lumaW = readFiniteFloat(map, "lumaWeight", MaskComponent.DEFAULT_LUMA_WEIGHT) ?: return null
                MaskComponent.ColorRange(
                    id = id,
                    label = label,
                    isEnabled = isEnabled,
                    combineMode = combineMode,
                    inverted = inverted,
                    opacity = opacity,
                    sampleX = sampleX,
                    sampleY = sampleY,
                    targetR = targetR,
                    targetG = targetG,
                    targetB = targetB,
                    colorTolerance = tol,
                    smoothness = smooth,
                    lumaWeight = lumaW
                ).sanitized()
            }
            "subject" -> {
                val targetStr = map["target"] as? String ?: SubjectMaskTarget.SUBJECT.name
                val target = runCatching { SubjectMaskTarget.valueOf(targetStr) }.getOrNull() ?: return null
                val maskWLong = (map["maskWidth"] as? Number)?.toLong() ?: SubjectSegmentationEngine.FALLBACK_GRID_SIZE.toLong()
                val maskHLong = (map["maskHeight"] as? Number)?.toLong() ?: SubjectSegmentationEngine.FALLBACK_GRID_SIZE.toLong()
                if (!isValidMaskDimensions(maskWLong, maskHLong)) return null
                val maskW = maskWLong.toInt()
                val maskH = maskHLong.toInt()
                val confidence = readFiniteFloat(map, "confidence", 0f) ?: return null
                val isFallback = map["isFallback"] as? Boolean ?: false
                val engineLabel = (map["engineLabel"] as? String).orEmpty()
                val usedMlModel = map["usedMlModel"] as? Boolean ?: false
                val rawB64 = (map["alphaB64"] as? String).orEmpty()
                val validB64 = if (rawB64.isNotBlank() &&
                    SubjectSegmentationEngine.decodeAlphaB64(rawB64, maskW, maskH) != null
                ) {
                    rawB64
                } else {
                    ""
                }
                MaskComponent.SubjectSegmentation(
                    id = id,
                    label = label,
                    isEnabled = isEnabled,
                    combineMode = combineMode,
                    inverted = inverted,
                    opacity = opacity,
                    target = target,
                    maskWidth = maskW,
                    maskHeight = maskH,
                    alphaB64 = validB64,
                    confidence = confidence,
                    isFallback = isFallback,
                    engineLabel = engineLabel,
                    usedMlModel = usedMlModel
                ).sanitized()
            }
            "lasso" -> {
                val feather = readFiniteFloat(map, "feather", 0.08f) ?: return null
                val isPolygonMode = map["isPolygonMode"] as? Boolean ?: false
                val rawPts = map["pts"] as? List<*> ?: emptyList<Any?>()
                if (rawPts.size % 2 != 0) return null
                val pts = ArrayList<MaskBrushPoint>(minOf(rawPts.size / 2, SelectionMaskEngine.MAX_LASSO_POINTS))
                var i = 0
                while (i + 1 < rawPts.size && pts.size < SelectionMaskEngine.MAX_LASSO_POINTS) {
                    val px = (rawPts[i] as? Number)?.toFloat() ?: return null
                    val py = (rawPts[i + 1] as? Number)?.toFloat() ?: return null
                    if (!px.isFinite() || !py.isFinite()) return null
                    pts.add(MaskBrushPoint(px, py))
                    i += 2
                }
                MaskComponent.Lasso(
                    id = id,
                    label = label,
                    isEnabled = isEnabled,
                    combineMode = combineMode,
                    inverted = inverted,
                    opacity = opacity,
                    points = pts,
                    feather = feather,
                    isPolygonMode = isPolygonMode
                ).sanitized()
            }
            "shape" -> {
                val kindStr = map["shapeKind"] as? String ?: MaskShapeKind.RECTANGLE.name
                val kind = runCatching { MaskShapeKind.valueOf(kindStr) }.getOrNull() ?: return null
                val cx = readFiniteFloat(map, "cx", 0.5f) ?: return null
                val cy = readFiniteFloat(map, "cy", 0.5f) ?: return null
                val hw = readFiniteFloat(map, "hw", 0.28f) ?: return null
                val hh = readFiniteFloat(map, "hh", 0.22f) ?: return null
                val rotDeg = readFiniteFloat(map, "rotDeg", 0f) ?: return null
                val feather = readFiniteFloat(map, "feather", 0.08f) ?: return null
                val cornerRadius = readFiniteFloat(map, "cornerRadius", 0f) ?: return null
                MaskComponent.Shape(
                    id = id,
                    label = label,
                    isEnabled = isEnabled,
                    combineMode = combineMode,
                    inverted = inverted,
                    opacity = opacity,
                    shapeKind = kind,
                    centerX = cx,
                    centerY = cy,
                    halfWidth = hw,
                    halfHeight = hh,
                    rotationDeg = rotDeg,
                    feather = feather,
                    cornerRadius = cornerRadius
                ).sanitized()
            }
            "magicWand" -> {
                val seedX = readFiniteFloat(map, "seedX", 0.5f) ?: return null
                val seedY = readFiniteFloat(map, "seedY", 0.5f) ?: return null
                val tol = readFiniteFloat(map, "tolerance", MaskComponent.DEFAULT_WAND_TOLERANCE) ?: return null
                val contiguous = map["contiguous"] as? Boolean ?: true
                val feather = readFiniteFloat(map, "feather", 0f) ?: return null
                val maskWLong = (map["maskWidth"] as? Number)?.toLong() ?: 64L
                val maskHLong = (map["maskHeight"] as? Number)?.toLong() ?: 64L
                if (!isValidMaskDimensions(maskWLong, maskHLong)) return null
                val maskW = maskWLong.toInt()
                val maskH = maskHLong.toInt()
                val rawB64 = (map["alphaB64"] as? String).orEmpty()
                val validB64 = if (rawB64.isNotBlank() &&
                    SubjectSegmentationEngine.decodeAlphaB64(rawB64, maskW, maskH) != null
                ) {
                    rawB64
                } else {
                    ""
                }
                MaskComponent.MagicWand(
                    id = id,
                    label = label,
                    isEnabled = isEnabled,
                    combineMode = combineMode,
                    inverted = inverted,
                    opacity = opacity,
                    seedX = seedX,
                    seedY = seedY,
                    tolerance = tol,
                    contiguous = contiguous,
                    feather = feather,
                    maskWidth = maskW,
                    maskHeight = maskH,
                    alphaB64 = validB64
                ).sanitized()
            }
            else -> null
        }
    }

    private fun isValidMaskDimensions(width: Long, height: Long): Boolean =
        width > 0L && height > 0L && width <= MAX_MASK_PIXELS && height <= MAX_MASK_PIXELS &&
            width * height <= MAX_MASK_PIXELS

    private const val MAX_MASK_PIXELS = 262_144L

    private fun readFiniteFloat(map: Map<*, *>, key: String, default: Float): Float? {
        val raw = map[key] ?: return default
        val num = (raw as? Number)?.toFloat() ?: return null
        return if (num.isFinite()) num else null
    }
}
