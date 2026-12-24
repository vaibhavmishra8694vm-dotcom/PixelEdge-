package com.example.core.imaging.lens

import com.example.core.imaging.raw.DngLensProfile
import com.example.core.imaging.raw.DngOpticsCorrections
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import javax.xml.XMLConstants
import javax.xml.parsers.SAXParserFactory
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler

/**
 * Honest origin label for any applied or detected lens profile.
 */
enum class LensProfileSource(val code: String) {
    EMBEDDED_DNG("embedded_dng"),
    LENSFUN_USER_IMPORTED("lensfun_user"),
    LENSFUN_BUNDLED("lensfun_bundled"),
    NONE("none");

    companion object {
        fun fromCode(code: String?): LensProfileSource =
            entries.firstOrNull { it.code == code } ?: NONE
    }
}

enum class LensDistortionModel {
    POLY3,
    POLY5,
    PTLENS
}

enum class LensTcaModel {
    LINEAR,
    POLY3
}

data class LensMountEntry(
    val name: String,
    val compatMounts: List<String> = emptyList()
)

data class LensCameraEntry(
    val maker: String,
    val model: String,
    val mount: String,
    val cropFactor: Float
) {
    val displayName: String
        get() = listOf(maker.trim(), model.trim())
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(" ")
}

data class LensDistortionEntry(
    val model: LensDistortionModel,
    val focalMm: Float,
    val a: Float = 0f,
    val b: Float = 0f,
    val c: Float = 0f,
    val k1: Float = 0f,
    val k2: Float = 0f
)

data class LensTcaEntry(
    val model: LensTcaModel,
    val focalMm: Float,
    val kr: Float = 1f,
    val kb: Float = 1f,
    val vr: Float = 1f,
    val vb: Float = 1f,
    val cr: Float = 0f,
    val cb: Float = 0f,
    val br: Float = 0f,
    val bb: Float = 0f
)

data class LensVignettingEntry(
    val focalMm: Float,
    val aperture: Float,
    val distanceM: Float,
    val k1: Float,
    val k2: Float = 0f,
    val k3: Float = 0f
)

data class LensProfileEntry(
    val id: String,
    val maker: String,
    val model: String,
    val mounts: List<String>,
    val cropFactor: Float,
    val aspectRatio: Float = 1.5f,
    val source: LensProfileSource = LensProfileSource.LENSFUN_BUNDLED,
    val distortions: List<LensDistortionEntry> = emptyList(),
    val tcas: List<LensTcaEntry> = emptyList(),
    val vignettings: List<LensVignettingEntry> = emptyList(),
    val sourceFileName: String? = null
) {
    val displayName: String
        get() = listOf(maker.trim(), model.trim())
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(" ")

    val hasDistortion: Boolean get() = distortions.isNotEmpty()
    val hasTca: Boolean get() = tcas.isNotEmpty()
    val hasVignetting: Boolean get() = vignettings.isNotEmpty()
    val hasApplicableCorrections: Boolean
        get() = hasDistortion || hasTca || hasVignetting

    fun summaryParts(): List<String> = buildList {
        if (hasDistortion) {
            val modelTag = distortions.first().model.name.lowercase(Locale.US)
            add("Distortion ($modelTag)")
        }
        if (hasTca) {
            val modelTag = tcas.first().model.name.lowercase(Locale.US)
            add("TCA ($modelTag)")
        }
        if (hasVignetting) {
            add("Vignetting (pa)")
        }
    }

    /**
     * Converts calibrated Lensfun polynomial models at the requested [focalLengthMm],
     * [apertureFNumber], and [imageAspect] into PixelEdge's existing non-destructive GPU node
     * parameters (`CROP_TRANSFORM.lensDistortion`, `CHROMATIC_ABERRATION`, `VIGNETTE_OPTICS`).
     *
     * Formulas match Lensfun's `libs/lensfun/mod-coord.cpp` and `libs/lensfun/mod-color.cpp`
     * and PixelEdge's `StudioShaders.kt` / `StudioOpticalShaders.kt`:
     * - `GeometryTransformEngine`: `lensK1 = lensDistortion * 0.34`, `radialScale = 1 + lensK1 * r_major^2`
     * - `StudioOpticalShaders.applyVignetteOptics`: `gain = exp2(amount * 1.85 * mask)` (positive brightens corners)
     * - `StudioOpticalShaders.applyChromaticAberration`: positive shift samples outward
     */
    fun toOpticsCorrections(
        focalLengthMm: Float? = null,
        apertureFNumber: Float? = null,
        distanceM: Float = DEFAULT_FOCUS_DISTANCE_M,
        imageAspect: Float = 1.5f
    ): DngOpticsCorrections {
        val safeAspect = if (imageAspect.isFinite() && imageAspect > 0.1f) imageAspect else 1.5f
        val lensDistortion = evaluateDistortionParam(focalLengthMm, safeAspect)
        val (redCyan, blueYellow) = evaluateTcaParams(focalLengthMm)
        val vignetteAmount = evaluateVignetteParam(focalLengthMm, apertureFNumber, distanceM)
        return DngOpticsCorrections(
            lensDistortion = lensDistortion,
            redCyanShift = redCyan,
            blueYellowShift = blueYellow,
            vignetteAmount = vignetteAmount
        )
    }

    private fun evaluateDistortionParam(focalLengthMm: Float?, imageAspect: Float): Float {
        if (distortions.isEmpty()) return 0f
        val targetFocal = focalLengthMm?.takeIf { it.isFinite() && it > 0.5f }
            ?: distortions.map { it.focalMm }.sorted()[distortions.size / 2]

        // Prefer matching model type when interpolating between neighbors
        val preferredModel = distortions.minByOrNull { abs(it.focalMm - targetFocal) }?.model ?: return 0f
        val sameModel = distortions.filter { it.model == preferredModel }.sortedBy { it.focalMm }
        if (sameModel.isEmpty()) return 0f

        val (lo, hi, t) = bracketByFocal(sameModel, targetFocal) { it.focalMm }
        val majorToHalfShort = if (imageAspect >= 1f) imageAspect else (1f / imageAspect)
        // Match DngLensProfile reference radius at r = 0.75 of the half-major axis
        val rMajor = 0.75
        val rMajor2 = rMajor * rMajor
        val rShort = (rMajor * majorToHalfShort.toDouble()).coerceIn(0.1, 3.0)

        val scale = when (preferredModel) {
            LensDistortionModel.POLY3 -> {
                val k1 = lerp(lo.k1, hi.k1, t).toDouble()
                val d = (1.0 - k1).takeIf { abs(it) > 0.05 } ?: 1.0
                val k1Scaled = k1 / (d * d * d)
                1.0 + k1Scaled * rShort * rShort
            }
            LensDistortionModel.POLY5 -> {
                val k1 = lerp(lo.k1, hi.k1, t).toDouble()
                val k2 = lerp(lo.k2, hi.k2, t).toDouble()
                val r2 = rShort * rShort
                1.0 + k1 * r2 + k2 * r2 * r2
            }
            LensDistortionModel.PTLENS -> {
                val a = lerp(lo.a, hi.a, t).toDouble()
                val b = lerp(lo.b, hi.b, t).toDouble()
                val c = lerp(lo.c, hi.c, t).toDouble()
                val d = (1.0 - a - b - c).takeIf { abs(it) > 0.05 } ?: 1.0
                val aS = a / d.pow(4.0)
                val bS = b / d.pow(3.0)
                val cS = c / (d * d)
                aS * rShort.pow(3.0) + bS * rShort * rShort + cS * rShort + 1.0
            }
        }
        val effectiveK1 = (scale - 1.0) / rMajor2
        return (effectiveK1 / 0.34).toFloat().takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f
    }

    private fun evaluateTcaParams(focalLengthMm: Float?): Pair<Float, Float> {
        if (tcas.isEmpty()) return 0f to 0f
        val targetFocal = focalLengthMm?.takeIf { it.isFinite() && it > 0.5f }
            ?: tcas.map { it.focalMm }.sorted()[tcas.size / 2]

        val preferredModel = tcas.minByOrNull { abs(it.focalMm - targetFocal) }?.model ?: return 0f to 0f
        val sameModel = tcas.filter { it.model == preferredModel }.sortedBy { it.focalMm }
        if (sameModel.isEmpty()) return 0f to 0f

        val (lo, hi, t) = bracketByFocal(sameModel, targetFocal) { it.focalMm }
        // Evaluate at normalized edge radius r = 1.0 (half-shorter-side)
        val (rScale, bScale) = when (preferredModel) {
            LensTcaModel.LINEAR -> {
                lerp(lo.kr, hi.kr, t).toDouble() to lerp(lo.kb, hi.kb, t).toDouble()
            }
            LensTcaModel.POLY3 -> {
                val vr = lerp(lo.vr, hi.vr, t).toDouble()
                val cr = lerp(lo.cr, hi.cr, t).toDouble()
                val br = lerp(lo.br, hi.br, t).toDouble()
                val vb = lerp(lo.vb, hi.vb, t).toDouble()
                val cb = lerp(lo.cb, hi.cb, t).toDouble()
                val bb = lerp(lo.bb, hi.bb, t).toDouble()
                val r = 1.0
                (br * r * r + cr * r + vr) to (bb * r * r + cb * r + vb)
            }
        }
        val dR = (rScale - 1.0) * 80.0
        val dB = (bScale - 1.0) * 80.0
        val redCyan = dR.toFloat().takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f
        val blueYellow = dB.toFloat().takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f
        return redCyan to blueYellow
    }

    private fun evaluateVignetteParam(
        focalLengthMm: Float?,
        apertureFNumber: Float?,
        distanceM: Float
    ): Float {
        if (vignettings.isEmpty()) return 0f
        val targetFocal = focalLengthMm?.takeIf { it.isFinite() && it > 0.5f }
            ?: vignettings.map { it.focalMm }.sorted()[vignettings.size / 2]
        val targetAperture = apertureFNumber?.takeIf { it.isFinite() && it > 0.5f }
            ?: vignettings.minByOrNull { abs(it.focalMm - targetFocal) }?.aperture
            ?: return 0f
        val targetDist = if (distanceM.isFinite() && distanceM > 0.1f) distanceM else DEFAULT_FOCUS_DISTANCE_M

        // Weighted inverse-distance interpolation over the closest calibrated entries
        val ranked = vignettings.map { entry ->
            val df = abs(ln(max(entry.focalMm, 0.5f) / max(targetFocal, 0.5f)))
            val da = abs(ln(max(entry.aperture, 0.5f) / max(targetAperture, 0.5f))) * 1.35f
            val dd = abs(ln(max(entry.distanceM, 0.2f) / max(targetDist, 0.2f))) * 0.25f
            val dist = sqrt(df * df + da * da + dd * dd)
            entry to dist
        }.sortedBy { it.second }

        val best = ranked.first()
        val (k1, k2, k3) = if (best.second < 1e-4f || ranked.size == 1) {
            Triple(best.first.k1.toDouble(), best.first.k2.toDouble(), best.first.k3.toDouble())
        } else {
            val top = ranked.take(4)
            var wSum = 0.0
            var wk1 = 0.0
            var wk2 = 0.0
            var wk3 = 0.0
            for ((entry, d) in top) {
                val w = 1.0 / max(d.toDouble() * d.toDouble(), 1e-6)
                wSum += w
                wk1 += entry.k1 * w
                wk2 += entry.k2 * w
                wk3 += entry.k3 * w
            }
            Triple(wk1 / wSum, wk2 / wSum, wk3 / wSum)
        }

        // Lensfun PA model: V(r) = 1 + k1*r^2 + k2*r^4 + k3*r^6, where r=1.0 at corner
        // Correcting vignetting multiplies corners by 1 / V(1.0).
        val cornerFalloff = (1.0 + k1 + k2 + k3).coerceIn(0.20, 4.0)
        val correctionGain = 1.0 / cornerFalloff
        val ev = ln(correctionGain) / LN2
        return (ev / 1.85).toFloat().takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f
    }

    private fun <T> bracketByFocal(
        sorted: List<T>,
        target: Float,
        focalOf: (T) -> Float
    ): Triple<T, T, Float> {
        if (sorted.size == 1) return Triple(sorted[0], sorted[0], 0f)
        if (target <= focalOf(sorted.first())) return Triple(sorted.first(), sorted.first(), 0f)
        if (target >= focalOf(sorted.last())) return Triple(sorted.last(), sorted.last(), 0f)
        for (i in 0 until sorted.lastIndex) {
            val a = sorted[i]
            val b = sorted[i + 1]
            val fa = focalOf(a)
            val fb = focalOf(b)
            if (target in fa..fb) {
                val span = fb - fa
                val t = if (span > 1e-4f) ((target - fa) / span).coerceIn(0f, 1f) else 0f
                return Triple(a, b, t)
            }
        }
        return Triple(sorted.last(), sorted.last(), 0f)
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    companion object {
        const val DEFAULT_FOCUS_DISTANCE_M = 10f
        private const val LN2 = 0.6931471805599453
    }
}

data class LensfunDatabase(
    val mounts: List<LensMountEntry> = emptyList(),
    val cameras: List<LensCameraEntry> = emptyList(),
    val lenses: List<LensProfileEntry> = emptyList(),
    val sourceLabel: String = "Lensfun DB"
) {
    val isEmpty: Boolean get() = lenses.isEmpty()

    companion object {
        const val BUNDLED_ASSET_PATH = "lens_profiles/lensfun_db.xml.gz"
        const val BUNDLED_COMMIT_SHA = "4305b30012fc9fff7fe167dafd140116837be698"
        const val BUNDLED_SHA256 = "afe583f1665377f292710b30a37dae31fc830dad082fb3820240515a13eb8d48"
        const val BUNDLED_EXPECTED_BYTES = 527_425L
        const val BUNDLED_LICENSE_BADGE = "CC BY-SA 3.0"
        val EMPTY = LensfunDatabase(sourceLabel = "Empty")
    }
}

data class LensMatchQuery(
    val cameraMake: String? = null,
    val cameraModel: String? = null,
    val lensModel: String? = null,
    val focalLengthMm: Float? = null,
    val apertureFNumber: Float? = null,
    val imageAspect: Float = 1.5f
) {
    val hasUsefulMetadata: Boolean
        get() = !cameraMake.isNullOrBlank() ||
            !cameraModel.isNullOrBlank() ||
            !lensModel.isNullOrBlank()
}

data class LensMatchCandidate(
    val lens: LensProfileEntry,
    val score: Int,
    val matchedCamera: LensCameraEntry? = null
)

data class LensMatchResult(
    val activeSource: LensProfileSource,
    val bestMatch: LensMatchCandidate? = null,
    val candidates: List<LensMatchCandidate> = emptyList(),
    val embeddedDngProfile: DngLensProfile? = null
)

/**
 * Pure-Kotlin, XXE-safe Lensfun XML parser (`SAXParserFactory`).
 * Runs identically on Android ART and local JVM unit tests.
 */
object LensfunXmlParser {
    private const val MAX_XML_BYTES = 16 * 1024 * 1024 // 16 MiB safety cap
    private const val MAX_ENTRIES = 10_000

    fun parseBytes(
        bytes: ByteArray,
        source: LensProfileSource = LensProfileSource.LENSFUN_USER_IMPORTED,
        sourceFileName: String? = null
    ): Result<LensfunDatabase> {
        if (bytes.isEmpty()) {
            return Result.failure(IllegalArgumentException("Lensfun XML file is empty."))
        }
        if (bytes.size > MAX_XML_BYTES) {
            return Result.failure(IllegalArgumentException("Lensfun XML exceeds 16 MiB safety limit."))
        }
        return parseStream(
            inputStream = ByteArrayInputStream(bytes),
            source = source,
            sourceFileName = sourceFileName
        )
    }

    fun parseStream(
        inputStream: InputStream,
        source: LensProfileSource = LensProfileSource.LENSFUN_BUNDLED,
        sourceFileName: String? = null
    ): Result<LensfunDatabase> = runCatching {
        val factory = SAXParserFactory.newInstance().apply {
            isNamespaceAware = false
            isValidating = false
            runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
        }
        val handler = LensfunSaxHandler(source = source, sourceFileName = sourceFileName)
        val parser = factory.newSAXParser()
        val xmlReader = parser.xmlReader
        // Block any external entity resolution unconditionally
        xmlReader.setEntityResolver { _, _ -> InputSource(ByteArrayInputStream(ByteArray(0))) }
        xmlReader.contentHandler = handler
        xmlReader.parse(InputSource(inputStream))

        if (!handler.sawLensDatabaseRoot) {
            throw IllegalArgumentException("Not a valid Lensfun XML file (missing <lensdatabase> root).")
        }
        LensfunDatabase(
            mounts = handler.mounts,
            cameras = handler.cameras,
            lenses = handler.lenses,
            sourceLabel = sourceFileName ?: when (source) {
                LensProfileSource.LENSFUN_BUNDLED -> "Lensfun DB"
                LensProfileSource.LENSFUN_USER_IMPORTED -> "Imported XML"
                else -> "Lensfun"
            }
        )
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return buildString(digest.size * 2) {
            for (b in digest) {
                append(String.format(Locale.US, "%02x", b.toInt() and 0xFF))
            }
        }
    }

    private class LensfunSaxHandler(
        private val source: LensProfileSource,
        private val sourceFileName: String?
    ) : DefaultHandler() {
        var sawLensDatabaseRoot = false
        val mounts = mutableListOf<LensMountEntry>()
        val cameras = mutableListOf<LensCameraEntry>()
        val lenses = mutableListOf<LensProfileEntry>()

        private val textBuf = StringBuilder()

        private var inMount = false
        private var inCamera = false
        private var inLens = false
        private var inCalibration = false
        private var currentLang: String? = null

        // Mount fields
        private var mountName = ""
        private val mountCompats = mutableListOf<String>()

        // Camera fields
        private var camMaker = ""
        private var camModel = ""
        private var camModelEn = ""
        private var camMount = ""
        private var camCrop = 1f

        // Lens fields
        private var lensMaker = ""
        private var lensModel = ""
        private var lensModelEn = ""
        private val lensMounts = mutableListOf<String>()
        private var lensCrop = 1f
        private var lensAspect = 1.5f
        private val lensDistortions = mutableListOf<LensDistortionEntry>()
        private val lensTcas = mutableListOf<LensTcaEntry>()
        private val lensVignettings = mutableListOf<LensVignettingEntry>()

        override fun startElement(uri: String?, localName: String?, qName: String, attrs: Attributes) {
            textBuf.setLength(0)
            val tag = qName.lowercase(Locale.US)
            currentLang = attrs.getValue("lang")?.lowercase(Locale.US)
            when (tag) {
                "lensdatabase" -> sawLensDatabaseRoot = true
                "mount" -> {
                    if (!inCamera && !inLens) {
                        inMount = true
                        mountName = ""
                        mountCompats.clear()
                    }
                }
                "camera" -> {
                    inCamera = true
                    camMaker = ""
                    camModel = ""
                    camModelEn = ""
                    camMount = ""
                    camCrop = 1f
                }
                "lens" -> {
                    inLens = true
                    lensMaker = ""
                    lensModel = ""
                    lensModelEn = ""
                    lensMounts.clear()
                    lensCrop = 1f
                    lensAspect = 1.5f
                    lensDistortions.clear()
                    lensTcas.clear()
                    lensVignettings.clear()
                }
                "calibration" -> if (inLens) inCalibration = true
                "distortion" -> if (inLens && inCalibration) parseDistortion(attrs)
                "tca" -> if (inLens && inCalibration) parseTca(attrs)
                "vignetting" -> if (inLens && inCalibration) parseVignetting(attrs)
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (textBuf.length < 512) {
                textBuf.append(ch, start, length)
            }
        }

        override fun endElement(uri: String?, localName: String?, qName: String) {
            val tag = qName.lowercase(Locale.US)
            val value = textBuf.toString().trim()
            when {
                inMount -> when (tag) {
                    "name" -> if (mountName.isEmpty()) mountName = value
                    "compat" -> if (value.isNotEmpty()) mountCompats.add(value)
                    "mount" -> {
                        if (mountName.isNotEmpty() && mounts.size < MAX_ENTRIES) {
                            mounts.add(LensMountEntry(mountName, mountCompats.toList()))
                        }
                        inMount = false
                    }
                }
                inCamera -> when (tag) {
                    "maker" -> if (camMaker.isEmpty()) camMaker = value
                    "model" -> if (currentLang == "en") camModelEn = value else if (camModel.isEmpty()) camModel = value
                    "mount" -> if (camMount.isEmpty()) camMount = value
                    "cropfactor" -> value.toFloatOrNull()?.takeIf { it.isFinite() && it > 0.1f }?.let { camCrop = it }
                    "camera" -> {
                        val finalModel = camModelEn.ifEmpty { camModel }
                        if (finalModel.isNotEmpty() && cameras.size < MAX_ENTRIES) {
                            cameras.add(LensCameraEntry(camMaker, finalModel, camMount, camCrop))
                        }
                        inCamera = false
                    }
                }
                inLens -> when (tag) {
                    "calibration" -> inCalibration = false
                    "maker" -> if (!inCalibration && lensMaker.isEmpty()) lensMaker = value
                    "model" -> if (!inCalibration) {
                        if (currentLang == "en") lensModelEn = value else if (lensModel.isEmpty()) lensModel = value
                    }
                    "mount" -> if (!inCalibration && value.isNotEmpty()) lensMounts.add(value)
                    "cropfactor" -> if (!inCalibration) {
                        value.toFloatOrNull()?.takeIf { it.isFinite() && it > 0.1f }?.let { lensCrop = it }
                    }
                    "aspect-ratio" -> if (!inCalibration) {
                        lensAspect = parseAspectRatio(value) ?: lensAspect
                    }
                    "lens" -> {
                        val finalModel = lensModelEn.ifEmpty { lensModel }
                        if (finalModel.isNotEmpty() && lenses.size < MAX_ENTRIES) {
                            val id = buildLensId(source, lensMaker, finalModel, lensMounts.firstOrNull())
                            lenses.add(
                                LensProfileEntry(
                                    id = id,
                                    maker = lensMaker,
                                    model = finalModel,
                                    mounts = lensMounts.toList(),
                                    cropFactor = lensCrop,
                                    aspectRatio = lensAspect,
                                    source = source,
                                    distortions = lensDistortions.toList(),
                                    tcas = lensTcas.toList(),
                                    vignettings = lensVignettings.toList(),
                                    sourceFileName = sourceFileName
                                )
                            )
                        }
                        inLens = false
                        inCalibration = false
                    }
                }
            }
            textBuf.setLength(0)
            currentLang = null
        }

        private fun parseDistortion(attrs: Attributes) {
            val focal = attrs.getValue("focal")?.toFloatOrNull()?.takeIf { it.isFinite() && it > 0f } ?: return
            when (attrs.getValue("model")?.lowercase(Locale.US)) {
                "poly3" -> {
                    val k1 = attrs.getValue("k1")?.toFloatOrNull()?.takeIf { it.isFinite() } ?: return
                    lensDistortions.add(LensDistortionEntry(LensDistortionModel.POLY3, focal, k1 = k1))
                }
                "poly5" -> {
                    val k1 = attrs.getValue("k1")?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 0f
                    val k2 = attrs.getValue("k2")?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 0f
                    lensDistortions.add(LensDistortionEntry(LensDistortionModel.POLY5, focal, k1 = k1, k2 = k2))
                }
                "ptlens" -> {
                    val a = attrs.getValue("a")?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 0f
                    val b = attrs.getValue("b")?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 0f
                    val c = attrs.getValue("c")?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 0f
                    lensDistortions.add(LensDistortionEntry(LensDistortionModel.PTLENS, focal, a = a, b = b, c = c))
                }
            }
        }

        private fun parseTca(attrs: Attributes) {
            val focal = attrs.getValue("focal")?.toFloatOrNull()?.takeIf { it.isFinite() && it > 0f } ?: return
            when (attrs.getValue("model")?.lowercase(Locale.US)) {
                "linear" -> {
                    val kr = attrs.getValue("kr")?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 1f
                    val kb = attrs.getValue("kb")?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 1f
                    lensTcas.add(LensTcaEntry(LensTcaModel.LINEAR, focal, kr = kr, kb = kb))
                }
                "poly3" -> {
                    val vr = attrs.getValue("vr")?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 1f
                    val vb = attrs.getValue("vb")?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 1f
                    val cr = attrs.getValue("cr")?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 0f
                    val cb = attrs.getValue("cb")?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 0f
                    val br = attrs.getValue("br")?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 0f
                    val bb = attrs.getValue("bb")?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 0f
                    lensTcas.add(
                        LensTcaEntry(
                            model = LensTcaModel.POLY3,
                            focalMm = focal,
                            vr = vr, vb = vb,
                            cr = cr, cb = cb,
                            br = br, bb = bb
                        )
                    )
                }
            }
        }

        private fun parseVignetting(attrs: Attributes) {
            val model = attrs.getValue("model")?.lowercase(Locale.US)
            if (model != null && model != "pa") return
            val focal = attrs.getValue("focal")?.toFloatOrNull()?.takeIf { it.isFinite() && it > 0f } ?: return
            val aperture = attrs.getValue("aperture")?.toFloatOrNull()?.takeIf { it.isFinite() && it > 0f } ?: return
            val distance = attrs.getValue("distance")?.toFloatOrNull()?.takeIf { it.isFinite() && it > 0f } ?: 1000f
            val k1 = attrs.getValue("k1")?.toFloatOrNull()?.takeIf { it.isFinite() } ?: return
            val k2 = attrs.getValue("k2")?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 0f
            val k3 = attrs.getValue("k3")?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 0f
            lensVignettings.add(
                LensVignettingEntry(
                    focalMm = focal,
                    aperture = aperture,
                    distanceM = distance,
                    k1 = k1,
                    k2 = k2,
                    k3 = k3
                )
            )
        }

        private fun parseAspectRatio(raw: String): Float? {
            if (raw.contains(':')) {
                val parts = raw.split(':')
                if (parts.size == 2) {
                    val w = parts[0].trim().toFloatOrNull()
                    val h = parts[1].trim().toFloatOrNull()
                    if (w != null && h != null && w > 0f && h > 0f) return (w / h).coerceIn(0.25f, 4f)
                }
            }
            return raw.toFloatOrNull()?.takeIf { it.isFinite() && it in 0.25f..4f }
        }

        private fun buildLensId(
            source: LensProfileSource,
            maker: String,
            model: String,
            primaryMount: String?
        ): String {
            val slug = listOfNotNull(maker, model, primaryMount)
                .joinToString("_")
                .lowercase(Locale.US)
                .replace(Regex("[^a-z0-9]+"), "_")
                .trim('_')
                .take(96)
            return "${source.code}:$slug"
        }
    }
}

/**
 * Ranks Lensfun camera + lens entries against EXIF/LibRaw metadata while enforcing the
 * priority order: Embedded DNG opcodes -> User-imported Lensfun XML -> Bundled Lensfun DB.
 */
object LensProfileMatcher {
    private const val MIN_AUTO_MATCH_SCORE = 55

    fun resolve(
        query: LensMatchQuery,
        embeddedDngProfile: DngLensProfile?,
        userDatabases: List<LensfunDatabase>,
        bundledDatabase: LensfunDatabase?
    ): LensMatchResult {
        if (embeddedDngProfile?.hasApplicableCorrections == true) {
            return LensMatchResult(
                activeSource = LensProfileSource.EMBEDDED_DNG,
                embeddedDngProfile = embeddedDngProfile
            )
        }
        val allUserLenses = userDatabases.flatMap { it.lenses }
        val allCameras = userDatabases.flatMap { it.cameras } + bundledDatabase?.cameras.orEmpty()
        val allMounts = userDatabases.flatMap { it.mounts } + bundledDatabase?.mounts.orEmpty()

        val matchedCam = matchCamera(query, allCameras)
        val compatMounts = expandMounts(matchedCam?.mount, allMounts)

        val userCandidates = rankLenses(query, allUserLenses, matchedCam, compatMounts)
        val bundledCandidates = if (bundledDatabase != null) {
            rankLenses(query, bundledDatabase.lenses, matchedCam, compatMounts)
        } else {
            emptyList()
        }

        val combined = (userCandidates + bundledCandidates)
            .sortedWith(
                compareByDescending<LensMatchCandidate> { it.score }
                    .thenBy { if (it.lens.source == LensProfileSource.LENSFUN_USER_IMPORTED) 0 else 1 }
            )
            .take(15)

        val best = combined.firstOrNull()?.takeIf { it.score >= MIN_AUTO_MATCH_SCORE }
        return LensMatchResult(
            activeSource = best?.lens?.source ?: LensProfileSource.NONE,
            bestMatch = best,
            candidates = combined,
            embeddedDngProfile = embeddedDngProfile
        )
    }

    fun search(
        queryText: String,
        userDatabases: List<LensfunDatabase>,
        bundledDatabase: LensfunDatabase?,
        limit: Int = 30
    ): List<LensProfileEntry> {
        val allLenses = userDatabases.flatMap { it.lenses } + bundledDatabase?.lenses.orEmpty()
        val applicable = allLenses.filter { it.hasApplicableCorrections }
        val clean = normalize(queryText)
        if (clean.isEmpty()) {
            return applicable
                .sortedWith(
                    compareBy<LensProfileEntry> {
                        if (it.source == LensProfileSource.LENSFUN_USER_IMPORTED) 0 else 1
                    }.thenBy { it.displayName }
                )
                .take(limit)
        }
        val tokens = tokenize(clean)
        return applicable.mapNotNull { entry ->
            val hay = normalize("${entry.maker} ${entry.model} ${entry.mounts.joinToString(" ")}")
            val score = when {
                hay == clean -> 100
                hay.contains(clean) -> 80 + tokens.size * 3
                else -> {
                    val matched = tokens.count { tok -> hay.contains(tok) }
                    if (matched == 0) return@mapNotNull null
                    matched * 20 - (tokens.size - matched) * 8
                }
            }
            entry to score
        }
            .sortedWith(
                compareByDescending<Pair<LensProfileEntry, Int>> { it.second }
                    .thenBy { if (it.first.source == LensProfileSource.LENSFUN_USER_IMPORTED) 0 else 1 }
                    .thenBy { it.first.displayName }
            )
            .take(limit)
            .map { it.first }
    }

    private fun matchCamera(query: LensMatchQuery, cameras: List<LensCameraEntry>): LensCameraEntry? {
        val modelNorm = normalize(query.cameraModel)
        val makeNorm = normalize(query.cameraMake)
        if (modelNorm.isEmpty() && makeNorm.isEmpty()) return null
        val modelTokens = tokenize(modelNorm)

        return cameras.mapNotNull { cam ->
            val camMake = normalize(cam.maker)
            val camModel = normalize(cam.model)
            var score = 0
            if (makeNorm.isNotEmpty() && (camMake.contains(makeNorm) || makeNorm.contains(camMake))) {
                score += 20
            }
            if (modelNorm.isNotEmpty()) {
                when {
                    camModel == modelNorm -> score += 80
                    camModel.contains(modelNorm) || modelNorm.contains(camModel) -> score += 55
                    else -> {
                        val camTokens = tokenize(camModel)
                        val overlap = modelTokens.intersect(camTokens).size
                        if (overlap == 0) return@mapNotNull null
                        score += (overlap * 40) / max(modelTokens.size, camTokens.size)
                    }
                }
            }
            if (score < 40) null else cam to score
        }.maxByOrNull { it.second }?.first
    }

    private fun expandMounts(primaryMount: String?, mounts: List<LensMountEntry>): Set<String> {
        if (primaryMount.isNullOrBlank()) return emptySet()
        val result = linkedSetOf(primaryMount.lowercase(Locale.US))
        val entry = mounts.firstOrNull { it.name.equals(primaryMount, ignoreCase = true) }
        entry?.compatMounts?.forEach { result.add(it.lowercase(Locale.US)) }
        return result
    }

    private fun rankLenses(
        query: LensMatchQuery,
        lenses: List<LensProfileEntry>,
        matchedCamera: LensCameraEntry?,
        compatMounts: Set<String>
    ): List<LensMatchCandidate> {
        val rawLens = query.lensModel?.trim().orEmpty()
        if (rawLens.isEmpty()) return emptyList()

        val lensNorm = normalize(rawLens)
        val lensTokens = tokenize(lensNorm)
        val focal = query.focalLengthMm?.takeIf { it.isFinite() && it > 0.5f }
        val makeNorm = normalize(query.cameraMake)

        return lenses.mapNotNull { entry ->
            if (!entry.hasApplicableCorrections) return@mapNotNull null
            val entryNameNorm = normalize("${entry.maker} ${entry.model}")
            val entryModelNorm = normalize(entry.model)
            val entryTokens = tokenize(entryNameNorm)

            var score = 0
            when {
                entryModelNorm == lensNorm || entryNameNorm == lensNorm -> score += 85
                entryModelNorm.contains(lensNorm) || lensNorm.contains(entryModelNorm) -> score += 62
                else -> {
                    val overlap = lensTokens.intersect(entryTokens).size
                    if (overlap == 0) return@mapNotNull null
                    val ratio = overlap.toFloat() / max(lensTokens.size, 1).toFloat()
                    if (ratio < 0.4f) return@mapNotNull null
                    score += (ratio * 58f).toInt()
                }
            }

            if (compatMounts.isNotEmpty() && entry.mounts.any { it.lowercase(Locale.US) in compatMounts }) {
                score += 18
            } else if (makeNorm.isNotEmpty() && normalize(entry.maker).contains(makeNorm)) {
                score += 8
            }

            if (focal != null) {
                val allFocals = entry.distortions.map { it.focalMm } +
                    entry.tcas.map { it.focalMm } +
                    entry.vignettings.map { it.focalMm }
                val minF = allFocals.minOrNull()
                val maxF = allFocals.maxOrNull()
                if (minF != null && maxF != null) {
                    if (focal in (minF * 0.92f)..(maxF * 1.08f)) {
                        score += 12
                    } else if (min(abs(focal - minF), abs(focal - maxF)) > max(12f, focal * 0.35f)) {
                        score -= 18
                    }
                }
            }

            if (entry.source == LensProfileSource.LENSFUN_USER_IMPORTED) {
                score += 6 // Prefer user-supplied calibration on ties
            }
            if (score < 32) null else LensMatchCandidate(entry, score, matchedCamera)
        }.sortedByDescending { it.score }
            .take(12)
    }

    internal fun normalize(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw.lowercase(Locale.US)
            .replace(Regex("f/"), "f")
            .replace(Regex("[^a-z0-9.]+"), " ")
            .trim()
    }

    private fun tokenize(normalized: String): Set<String> =
        normalized.split(' ')
            .filter { it.isNotEmpty() && it !in STOP_WORDS }
            .toSet()

    private val STOP_WORDS = setOf("mm", "f", "lens", "the", "for", "with")
}
