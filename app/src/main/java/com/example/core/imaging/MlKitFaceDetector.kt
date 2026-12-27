package com.example.core.imaging

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceContour
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Ensures async task-owned resources (such as ML Kit detectors and temporary bitmaps)
 * are released exactly once when the underlying task completes or fails to start.
 */
internal class CompletionResourceReleaser(
    private val onRelease: () -> Unit
) {
    private val released = AtomicBoolean(false)

    fun releaseOnce() {
        if (released.compareAndSet(false, true)) {
            onRelease()
        }
    }
}

/**
 * Fully offline bundled ML Kit Face Detection runner (`com.google.mlkit:face-detection:16.1.7`).
 *
 * Extracts normalized face bounds and real facial contours (oval, eyes, eyebrows, lips)
 * on a downscaled copy of the photo on [Dispatchers.Default], with per-photo caching and
 * clean coroutine cancellation. Zero network calls, zero extra permissions.
 */
object MlKitFaceDetector {

    private const val MAX_DETECT_DIM = 1024
    private const val MAX_CACHE_PHOTOS = 12

    private val faceCache = object : LinkedHashMap<String, List<PortraitFaceRegion>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<PortraitFaceRegion>>?): Boolean =
            size > MAX_CACHE_PHOTOS
    }

    fun getCached(photoKey: String): List<PortraitFaceRegion>? =
        synchronized(faceCache) { faceCache[photoKey] }

    fun clearCache() {
        synchronized(faceCache) { faceCache.clear() }
    }

    suspend fun detectFaces(
        source: Bitmap,
        photoKey: String? = null
    ): List<PortraitFaceRegion> = withContext(Dispatchers.Default) {
        if (!photoKey.isNullOrEmpty()) {
            getCached(photoKey)?.let { return@withContext it }
        }
        if (source.isRecycled || source.width < 16 || source.height < 16) {
            return@withContext emptyList()
        }

        val scaled = downscaleForDetection(source)
        val w = scaled.width.toFloat().coerceAtLeast(1f)
        val h = scaled.height.toFloat().coerceAtLeast(1f)
        val options = FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
            .setContourMode(FaceDetectorOptions.CONTOUR_MODE_ALL)
            .setMinFaceSize(0.08f)
            .build()

        val detector = FaceDetection.getClient(options)
        val releaser = CompletionResourceReleaser {
            runCatching { detector.close() }
            if (scaled !== source && !scaled.isRecycled) {
                runCatching { scaled.recycle() }
            }
        }
        var taskStarted = false
        try {
            val image = InputImage.fromBitmap(scaled, 0)
            val detected = suspendCancellableCoroutine<List<Face>> { cont ->
                val task = detector.process(image)
                task.addOnSuccessListener { faces ->
                    if (cont.isActive) cont.resume(faces ?: emptyList())
                }
                    .addOnFailureListener {
                        if (cont.isActive) cont.resume(emptyList())
                    }
                    .addOnCanceledListener {
                        if (cont.isActive) cont.resume(emptyList())
                    }
                    .addOnCompleteListener {
                        releaser.releaseOnce()
                    }
                taskStarted = true
            }
            val regions = detected
                .sortedByDescending { it.boundingBox.width() * it.boundingBox.height() }
                .take(PortraitRetouchParams.MAX_FACES)
                .map { face -> mapFaceToRegion(face, w, h) }
            if (!photoKey.isNullOrEmpty()) {
                synchronized(faceCache) { faceCache[photoKey] = regions }
            }
            regions
        } catch (t: Throwable) {
            if (!taskStarted) {
                releaser.releaseOnce()
            }
            throw t
        }
    }

    private fun downscaleForDetection(src: Bitmap): Bitmap {
        val longest = max(src.width, src.height)
        if (longest <= MAX_DETECT_DIM) return src
        val ratio = MAX_DETECT_DIM.toFloat() / longest.toFloat()
        val dw = (src.width * ratio).roundToInt().coerceAtLeast(64)
        val dh = (src.height * ratio).roundToInt().coerceAtLeast(64)
        return Bitmap.createScaledBitmap(src, dw, dh, true)
    }

    private fun mapFaceToRegion(face: Face, imgW: Float, imgH: Float): PortraitFaceRegion {
        val bb = face.boundingBox
        val bounds = NormRect(
            left = (bb.left / imgW).coerceIn(0f, 1f),
            top = (bb.top / imgH).coerceIn(0f, 1f),
            right = (bb.right / imgW).coerceIn(0f, 1f),
            bottom = (bb.bottom / imgH).coerceIn(0f, 1f)
        )
        fun contour(type: Int): List<NormPoint> =
            face.getContour(type)?.points?.map { p ->
                NormPoint(
                    x = (p.x / imgW).coerceIn(0f, 1f),
                    y = (p.y / imgH).coerceIn(0f, 1f)
                )
            } ?: emptyList()

        // Build closed eyebrow polygons by combining top & reversed bottom contours
        val leftBrow = contour(FaceContour.LEFT_EYEBROW_TOP) + contour(FaceContour.LEFT_EYEBROW_BOTTOM).asReversed()
        val rightBrow = contour(FaceContour.RIGHT_EYEBROW_TOP) + contour(FaceContour.RIGHT_EYEBROW_BOTTOM).asReversed()
        // Inner mouth cavity (teeth region) = lower edge of upper lip + reversed upper edge of lower lip
        val upperBottom = contour(FaceContour.UPPER_LIP_BOTTOM)
        val lowerTop = contour(FaceContour.LOWER_LIP_TOP)
        val mouthCavity = if (upperBottom.size >= 2 && lowerTop.size >= 2) {
            upperBottom + lowerTop.asReversed()
        } else {
            emptyList()
        }
        val outerLips = contour(FaceContour.UPPER_LIP_TOP) + contour(FaceContour.LOWER_LIP_BOTTOM).asReversed()

        return PortraitFaceRegion(
            bounds = bounds,
            headEulerZDeg = face.headEulerAngleZ,
            faceOval = contour(FaceContour.FACE),
            leftEye = contour(FaceContour.LEFT_EYE),
            rightEye = contour(FaceContour.RIGHT_EYE),
            leftEyebrow = leftBrow,
            rightEyebrow = rightBrow,
            mouthCavity = mouthCavity,
            outerLips = outerLips
        ).sanitized()
    }
}
