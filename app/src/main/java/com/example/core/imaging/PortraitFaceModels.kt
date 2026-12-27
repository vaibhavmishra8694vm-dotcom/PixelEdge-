package com.example.core.imaging

import com.example.core.graph.EditGraph
import com.example.core.graph.EditNode
import com.example.core.graph.NodeParamValue
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Normalized 2D point in full-image UV coordinates `[0, 1] x [0, 1]`.
 */
data class NormPoint(
    val x: Float,
    val y: Float
) {
    fun sanitized(): NormPoint = NormPoint(
        x = if (x.isFinite()) x.coerceIn(0f, 1f) else 0.5f,
        y = if (y.isFinite()) y.coerceIn(0f, 1f) else 0.5f
    )
}

/**
 * Normalized axis-aligned bounding box in full-image UV coordinates.
 */
data class NormRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = (right - left).coerceAtLeast(0.001f)
    val height: Float get() = (bottom - top).coerceAtLeast(0.001f)
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f

    fun sanitized(): NormRect {
        val minSize = 0.005f
        val l = if (left.isFinite()) left.coerceIn(0f, 1f - minSize) else 0.25f
        val t = if (top.isFinite()) top.coerceIn(0f, 1f - minSize) else 0.25f
        val r = if (right.isFinite()) right.coerceIn((l + minSize).coerceAtMost(1f), 1f) else (l + 0.5f).coerceAtMost(1f)
        val b = if (bottom.isFinite()) bottom.coerceIn((t + minSize).coerceAtMost(1f), 1f) else (t + 0.5f).coerceAtMost(1f)
        return NormRect(left = l, top = t, right = r, bottom = b)
    }
}

/**
 * Detected face geometry stored in normalized full-image coordinates for `.pxe` persistence
 * and deterministic mask rasterization across preview and full-res tiled exports.
 */
data class PortraitFaceRegion(
    val bounds: NormRect,
    val headEulerZDeg: Float = 0f,
    val faceOval: List<NormPoint> = emptyList(),
    val leftEye: List<NormPoint> = emptyList(),
    val rightEye: List<NormPoint> = emptyList(),
    val leftEyebrow: List<NormPoint> = emptyList(),
    val rightEyebrow: List<NormPoint> = emptyList(),
    val mouthCavity: List<NormPoint> = emptyList(),
    val outerLips: List<NormPoint> = emptyList()
) {
    fun sanitized(): PortraitFaceRegion = PortraitFaceRegion(
        bounds = bounds.sanitized(),
        headEulerZDeg = if (headEulerZDeg.isFinite()) headEulerZDeg.coerceIn(-180f, 180f) else 0f,
        faceOval = faceOval.map { it.sanitized() },
        leftEye = leftEye.map { it.sanitized() },
        rightEye = rightEye.map { it.sanitized() },
        leftEyebrow = leftEyebrow.map { it.sanitized() },
        rightEyebrow = rightEyebrow.map { it.sanitized() },
        mouthCavity = mouthCavity.map { it.sanitized() },
        outerLips = outerLips.map { it.sanitized() }
    )
}

/**
 * Manual fallback ellipse when ML Kit detects no faces on the photo.
 */
data class ManualPortraitRegion(
    val centerX: Float = 0.5f,
    val centerY: Float = 0.44f,
    val radiusX: Float = 0.16f,
    val radiusY: Float = 0.22f,
    val rotationDeg: Float = 0f
) {
    fun sanitized(): ManualPortraitRegion = ManualPortraitRegion(
        centerX = if (centerX.isFinite()) centerX.coerceIn(0.05f, 0.95f) else 0.5f,
        centerY = if (centerY.isFinite()) centerY.coerceIn(0.05f, 0.95f) else 0.44f,
        radiusX = if (radiusX.isFinite()) radiusX.coerceIn(0.04f, 0.48f) else 0.16f,
        radiusY = if (radiusY.isFinite()) radiusY.coerceIn(0.04f, 0.48f) else 0.22f,
        rotationDeg = if (rotationDeg.isFinite()) {
            var r = rotationDeg % 360f
            if (r > 180f) r -= 360f
            if (r < -180f) r += 360f
            r
        } else 0f
    )

    /**
     * Synthesizes a conservative face oval + approximate eye/mouth regions for fallback retouching.
     */
    fun toApproximateFaceRegion(): PortraitFaceRegion {
        val c = sanitized()
        val rad = c.rotationDeg * Math.PI / 180.0
        val cosR = cos(rad).toFloat()
        val sinR = sin(rad).toFloat()
        fun pt(lx: Float, ly: Float): NormPoint = NormPoint(
            x = (c.centerX + lx * cosR - ly * sinR).coerceIn(0f, 1f),
            y = (c.centerY + lx * sinR + ly * cosR).coerceIn(0f, 1f)
        )
        val oval = List(20) { i ->
            val a = (i.toFloat() / 20f) * (2f * Math.PI.toFloat())
            pt(cos(a) * c.radiusX, sin(a) * c.radiusY)
        }
        val leftEye = List(8) { i ->
            val a = (i.toFloat() / 8f) * (2f * Math.PI.toFloat())
            pt(-c.radiusX * 0.36f + cos(a) * c.radiusX * 0.16f, -c.radiusY * 0.18f + sin(a) * c.radiusY * 0.075f)
        }
        val rightEye = List(8) { i ->
            val a = (i.toFloat() / 8f) * (2f * Math.PI.toFloat())
            pt(c.radiusX * 0.36f + cos(a) * c.radiusX * 0.16f, -c.radiusY * 0.18f + sin(a) * c.radiusY * 0.075f)
        }
        val mouth = List(10) { i ->
            val a = (i.toFloat() / 10f) * (2f * Math.PI.toFloat())
            pt(cos(a) * c.radiusX * 0.28f, c.radiusY * 0.36f + sin(a) * c.radiusY * 0.08f)
        }
        val bounds = NormRect(
            left = (c.centerX - c.radiusX).coerceIn(0f, 1f),
            top = (c.centerY - c.radiusY).coerceIn(0f, 1f),
            right = (c.centerX + c.radiusX).coerceIn(0f, 1f),
            bottom = (c.centerY + c.radiusY).coerceIn(0f, 1f)
        )
        return PortraitFaceRegion(
            bounds = bounds,
            headEulerZDeg = c.rotationDeg,
            faceOval = oval,
            leftEye = leftEye,
            rightEye = rightEye,
            mouthCavity = mouth,
            outerLips = mouth
        )
    }
}

/**
 * Original built-in Portrait style presets.
 */
data class PortraitStylePreset(
    val id: String,
    val label: String,
    val skinSmoothing: Float,
    val textureKeep: Float,
    val faceLight: Float,
    val skinTone: Float,
    val eyeClarity: Float,
    val eyeBrighten: Float,
    val teethWhitening: Float
)

object PortraitStyleCatalog {
    const val ID_NATURAL = "portrait_natural"
    const val ID_SMOOTH = "portrait_smooth"
    const val ID_POP = "portrait_pop"
    const val ID_FAIR = "portrait_fair"
    const val ID_GLOW = "portrait_glow"

    val presets: List<PortraitStylePreset> = listOf(
        PortraitStylePreset(
            id = ID_SMOOTH,
            label = "Smooth",
            skinSmoothing = 0.58f,
            textureKeep = 0.36f,
            faceLight = 0.20f,
            skinTone = 0.06f,
            eyeClarity = 0.25f,
            eyeBrighten = 0.16f,
            teethWhitening = 0.18f
        ),
        PortraitStylePreset(
            id = ID_POP,
            label = "Pop",
            skinSmoothing = 0.38f,
            textureKeep = 0.55f,
            faceLight = 0.28f,
            skinTone = 0.08f,
            eyeClarity = 0.62f,
            eyeBrighten = 0.34f,
            teethWhitening = 0.28f
        ),
        PortraitStylePreset(
            id = ID_FAIR,
            label = "Fair",
            skinSmoothing = 0.48f,
            textureKeep = 0.42f,
            faceLight = 0.46f,
            skinTone = -0.10f,
            eyeClarity = 0.32f,
            eyeBrighten = 0.28f,
            teethWhitening = 0.36f
        ),
        PortraitStylePreset(
            id = ID_GLOW,
            label = "Glow",
            skinSmoothing = 0.52f,
            textureKeep = 0.40f,
            faceLight = 0.36f,
            skinTone = 0.24f,
            eyeClarity = 0.40f,
            eyeBrighten = 0.24f,
            teethWhitening = 0.22f
        ),
        PortraitStylePreset(
            id = ID_NATURAL,
            label = "Natural",
            skinSmoothing = 0.24f,
            textureKeep = 0.68f,
            faceLight = 0.16f,
            skinTone = 0.04f,
            eyeClarity = 0.30f,
            eyeBrighten = 0.14f,
            teethWhitening = 0.15f
        )
    )

    fun byId(id: String?): PortraitStylePreset =
        presets.firstOrNull { it.id == id } ?: presets.last()
}

/**
 * Full non-destructive parameter model for the Portrait tool (`EditNodeKind.PORTRAIT_RETOUCH`).
 */
data class PortraitRetouchParams(
    val styleId: String = PortraitStyleCatalog.ID_NATURAL,
    val skinSmoothing: Float = 0f,
    val textureKeep: Float = 0.5f,
    val faceLight: Float = 0f,
    val skinTone: Float = 0f,
    val eyeClarity: Float = 0f,
    val eyeBrighten: Float = 0f,
    val teethWhitening: Float = 0f,
    val selectedFaceIndex: Int = ALL_FACES,
    val faces: List<PortraitFaceRegion> = emptyList(),
    val useManualRegion: Boolean = false,
    val manualRegion: ManualPortraitRegion = ManualPortraitRegion()
) {
    fun sanitized(): PortraitRetouchParams {
        val cleanFaces = faces.take(MAX_FACES).map { it.sanitized() }
        val cleanIdx = if (selectedFaceIndex == ALL_FACES) {
            ALL_FACES
        } else if (cleanFaces.isNotEmpty()) {
            selectedFaceIndex.coerceIn(0, cleanFaces.lastIndex)
        } else {
            ALL_FACES
        }
        return copy(
            styleId = PortraitStyleCatalog.presets.firstOrNull { it.id == styleId }?.id
                ?: PortraitStyleCatalog.ID_NATURAL,
            skinSmoothing = clamp(skinSmoothing, 0f, 1f, 0f),
            textureKeep = clamp(textureKeep, 0f, 1f, 0.5f),
            faceLight = clamp(faceLight, -0.5f, 1f, 0f),
            skinTone = clamp(skinTone, -1f, 1f, 0f),
            eyeClarity = clamp(eyeClarity, 0f, 1f, 0f),
            eyeBrighten = clamp(eyeBrighten, 0f, 1f, 0f),
            teethWhitening = clamp(teethWhitening, 0f, 1f, 0f),
            selectedFaceIndex = cleanIdx,
            faces = cleanFaces,
            manualRegion = manualRegion.sanitized()
        )
    }

    /** Active target regions taking `selectedFaceIndex` and manual fallback into account. */
    fun activeRegions(): List<PortraitFaceRegion> {
        val s = sanitized()
        if (s.useManualRegion) {
            return listOf(s.manualRegion.toApproximateFaceRegion())
        }
        if (s.faces.isEmpty()) return emptyList()
        return if (s.selectedFaceIndex == ALL_FACES) {
            s.faces
        } else {
            s.faces.getOrNull(s.selectedFaceIndex)?.let { listOf(it) } ?: s.faces
        }
    }

    fun hasActiveRegion(): Boolean = useManualRegion || faces.isNotEmpty()

    fun hasEffect(): Boolean {
        val s = sanitized()
        return s.skinSmoothing > EPS ||
            abs(s.faceLight) > EPS ||
            abs(s.skinTone) > EPS ||
            s.eyeClarity > EPS ||
            s.eyeBrighten > EPS ||
            s.teethWhitening > EPS
    }

    fun isNeutral(): Boolean = !hasEffect() || !hasActiveRegion()

    /** Deterministic fingerprint of the rasterized mask geometry (independent of slider values). */
    fun maskGeometryFingerprint(): Long {
        var h = 1125899906842597L
        h = h * 31L + if (useManualRegion) 1L else 0L
        h = h * 31L + selectedFaceIndex.toLong()
        if (useManualRegion) {
            val m = manualRegion.sanitized()
            h = mixFloat(h, m.centerX)
            h = mixFloat(h, m.centerY)
            h = mixFloat(h, m.radiusX)
            h = mixFloat(h, m.radiusY)
            h = mixFloat(h, m.rotationDeg)
        } else {
            for (f in faces.take(MAX_FACES)) {
                h = mixFloat(h, f.bounds.left)
                h = mixFloat(h, f.bounds.top)
                h = mixFloat(h, f.bounds.right)
                h = mixFloat(h, f.bounds.bottom)
                h = mixFloat(h, f.headEulerZDeg)
                h = mixPoints(h, f.faceOval)
                h = mixPoints(h, f.leftEye)
                h = mixPoints(h, f.rightEye)
                h = mixPoints(h, f.leftEyebrow)
                h = mixPoints(h, f.rightEyebrow)
                h = mixPoints(h, f.mouthCavity)
                h = mixPoints(h, f.outerLips)
            }
        }
        return h
    }

    fun withStyle(preset: PortraitStylePreset): PortraitRetouchParams = copy(
        styleId = preset.id,
        skinSmoothing = preset.skinSmoothing,
        textureKeep = preset.textureKeep,
        faceLight = preset.faceLight,
        skinTone = preset.skinTone,
        eyeClarity = preset.eyeClarity,
        eyeBrighten = preset.eyeBrighten,
        teethWhitening = preset.teethWhitening
    ).sanitized()

    fun toNodeParameters(): Map<String, NodeParamValue> {
        val s = sanitized()
        return mapOf(
            EditGraph.PARAM_STYLE_ID to NodeParamValue.StringValue(s.styleId),
            EditGraph.PARAM_PORTRAIT_SKIN_SMOOTH to NodeParamValue.FloatValue(s.skinSmoothing),
            EditGraph.PARAM_PORTRAIT_TEXTURE_KEEP to NodeParamValue.FloatValue(s.textureKeep),
            EditGraph.PARAM_PORTRAIT_FACE_LIGHT to NodeParamValue.FloatValue(s.faceLight),
            EditGraph.PARAM_PORTRAIT_SKIN_TONE to NodeParamValue.FloatValue(s.skinTone),
            EditGraph.PARAM_PORTRAIT_EYE_CLARITY to NodeParamValue.FloatValue(s.eyeClarity),
            EditGraph.PARAM_PORTRAIT_EYE_BRIGHTEN to NodeParamValue.FloatValue(s.eyeBrighten),
            EditGraph.PARAM_PORTRAIT_TEETH_WHITE to NodeParamValue.FloatValue(s.teethWhitening),
            EditGraph.PARAM_PORTRAIT_SELECTED_FACE to NodeParamValue.IntValue(s.selectedFaceIndex),
            EditGraph.PARAM_PORTRAIT_FACES_DATA to NodeParamValue.StringValue(PortraitFaceCodec.encodeFaces(s.faces)),
            EditGraph.PARAM_PORTRAIT_USE_MANUAL to NodeParamValue.BoolValue(s.useManualRegion),
            EditGraph.PARAM_PORTRAIT_MANUAL_DATA to NodeParamValue.StringValue(PortraitFaceCodec.encodeManual(s.manualRegion))
        )
    }

    companion object {
        const val ALL_FACES = -1
        const val MAX_FACES = 12
        const val MASK_ASSET_PREFIX = "__portrait_mask__:"
        private const val EPS = 0.0005f

        private fun clamp(v: Float, lo: Float, hi: Float, def: Float): Float =
            if (v.isFinite()) v.coerceIn(lo, hi) else def

        private fun mixFloat(seed: Long, v: Float): Long =
            seed * 31L + (v * 10000f).roundToInt().toLong()

        private fun mixPoints(seed: Long, pts: List<NormPoint>): Long {
            var h = seed * 31L + pts.size.toLong()
            for (p in pts) {
                h = mixFloat(h, p.x)
                h = mixFloat(h, p.y)
            }
            return h
        }

        fun maskKey(fingerprint: Long): String = MASK_ASSET_PREFIX + fingerprint.toString(16)

        fun isPortraitMaskKey(assetId: String?): Boolean =
            assetId != null && assetId.startsWith(MASK_ASSET_PREFIX)

        fun fromNode(node: EditNode): PortraitRetouchParams = PortraitRetouchParams(
            styleId = node.stringParam(EditGraph.PARAM_STYLE_ID, PortraitStyleCatalog.ID_NATURAL),
            skinSmoothing = node.floatParam(EditGraph.PARAM_PORTRAIT_SKIN_SMOOTH, 0f),
            textureKeep = node.floatParam(EditGraph.PARAM_PORTRAIT_TEXTURE_KEEP, 0.5f),
            faceLight = node.floatParam(EditGraph.PARAM_PORTRAIT_FACE_LIGHT, 0f),
            skinTone = node.floatParam(EditGraph.PARAM_PORTRAIT_SKIN_TONE, 0f),
            eyeClarity = node.floatParam(EditGraph.PARAM_PORTRAIT_EYE_CLARITY, 0f),
            eyeBrighten = node.floatParam(EditGraph.PARAM_PORTRAIT_EYE_BRIGHTEN, 0f),
            teethWhitening = node.floatParam(EditGraph.PARAM_PORTRAIT_TEETH_WHITE, 0f),
            selectedFaceIndex = node.intParam(EditGraph.PARAM_PORTRAIT_SELECTED_FACE, ALL_FACES),
            faces = PortraitFaceCodec.decodeFaces(node.stringParam(EditGraph.PARAM_PORTRAIT_FACES_DATA, "")),
            useManualRegion = node.boolParam(EditGraph.PARAM_PORTRAIT_USE_MANUAL, false),
            manualRegion = PortraitFaceCodec.decodeManual(node.stringParam(EditGraph.PARAM_PORTRAIT_MANUAL_DATA, ""))
        ).sanitized()
    }
}

/**
 * Zero-dependency compact string codec for storing normalized face contours and manual ellipse
 * regions inside `.pxe` recipe node parameters (no extra JSON library required).
 *
 * Format per face:
 *   `l,t,r,b,rot|oval|le|re|lb|rb|mouth|lips`
 * where each contour is `x,y;x,y;...` quantized to 4 decimal places.
 * Faces are separated by `~`.
 */
object PortraitFaceCodec {
    private const val FACE_SEP = "~"
    private const val FIELD_SEP = "|"
    private const val PT_SEP = ";"

    fun encodeFaces(faces: List<PortraitFaceRegion>): String {
        if (faces.isEmpty()) return ""
        return faces.take(PortraitRetouchParams.MAX_FACES).joinToString(FACE_SEP) { f ->
            val s = f.sanitized()
            val header = listOf(
                fmt(s.bounds.left),
                fmt(s.bounds.top),
                fmt(s.bounds.right),
                fmt(s.bounds.bottom),
                fmt(s.headEulerZDeg)
            ).joinToString(",")
            listOf(
                header,
                encPts(s.faceOval),
                encPts(s.leftEye),
                encPts(s.rightEye),
                encPts(s.leftEyebrow),
                encPts(s.rightEyebrow),
                encPts(s.mouthCavity),
                encPts(s.outerLips)
            ).joinToString(FIELD_SEP)
        }
    }

    fun decodeFaces(raw: String): List<PortraitFaceRegion> {
        if (raw.isBlank()) return emptyList()
        return raw.split(FACE_SEP).take(PortraitRetouchParams.MAX_FACES).mapNotNull { entry ->
            val fields = entry.split(FIELD_SEP)
            if (fields.size < 8) return@mapNotNull null
            val hdr = fields[0].split(",")
            if (hdr.size < 5) return@mapNotNull null
            val l = hdr[0].toFloatOrNull() ?: return@mapNotNull null
            val t = hdr[1].toFloatOrNull() ?: return@mapNotNull null
            val r = hdr[2].toFloatOrNull() ?: return@mapNotNull null
            val b = hdr[3].toFloatOrNull() ?: return@mapNotNull null
            val rot = hdr[4].toFloatOrNull() ?: 0f
            PortraitFaceRegion(
                bounds = NormRect(l, t, r, b),
                headEulerZDeg = rot,
                faceOval = decPts(fields[1]),
                leftEye = decPts(fields[2]),
                rightEye = decPts(fields[3]),
                leftEyebrow = decPts(fields[4]),
                rightEyebrow = decPts(fields[5]),
                mouthCavity = decPts(fields[6]),
                outerLips = decPts(fields[7])
            ).sanitized()
        }
    }

    fun encodeManual(region: ManualPortraitRegion): String {
        val m = region.sanitized()
        return listOf(fmt(m.centerX), fmt(m.centerY), fmt(m.radiusX), fmt(m.radiusY), fmt(m.rotationDeg)).joinToString(",")
    }

    fun decodeManual(raw: String): ManualPortraitRegion {
        if (raw.isBlank()) return ManualPortraitRegion()
        val parts = raw.split(",")
        if (parts.size < 5) return ManualPortraitRegion()
        return ManualPortraitRegion(
            centerX = parts[0].toFloatOrNull() ?: 0.5f,
            centerY = parts[1].toFloatOrNull() ?: 0.44f,
            radiusX = parts[2].toFloatOrNull() ?: 0.16f,
            radiusY = parts[3].toFloatOrNull() ?: 0.22f,
            rotationDeg = parts[4].toFloatOrNull() ?: 0f
        ).sanitized()
    }

    private fun encPts(pts: List<NormPoint>): String =
        pts.joinToString(PT_SEP) { "${fmt(it.x)},${fmt(it.y)}" }

    private fun decPts(raw: String): List<NormPoint> {
        if (raw.isBlank()) return emptyList()
        return raw.split(PT_SEP).mapNotNull { pair ->
            val xy = pair.split(",")
            if (xy.size != 2) return@mapNotNull null
            val x = xy[0].toFloatOrNull() ?: return@mapNotNull null
            val y = xy[1].toFloatOrNull() ?: return@mapNotNull null
            NormPoint(x, y).sanitized()
        }
    }

    private fun fmt(v: Float): String {
        val q = (v * 10000f).roundToInt() / 10000f
        return q.toString()
    }
}
