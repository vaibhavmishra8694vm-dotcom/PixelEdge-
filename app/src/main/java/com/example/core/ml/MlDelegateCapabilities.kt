package com.example.core.ml

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.example.core.gpu.GpuCapabilityProfile

enum class MlAccelerationDelegate(val label: String) {
    NNAPI_NPU("NNAPI / NPU"),
    GPU_DELEGATE("GPU Delegate"),
    CPU_XNNPACK("CPU XNNPACK")
}

data class MlCapabilityProfile(
    val nnapiAvailable: Boolean,
    val gpuDelegateCandidate: Boolean,
    val recommendedDelegate: MlAccelerationDelegate,
    val summary: String
)

interface MlDelegateDetectorContract {
    fun detect(gpuProfile: GpuCapabilityProfile): MlCapabilityProfile
}

class AndroidMlDelegateDetector(
    private val context: Context
) : MlDelegateDetectorContract {

    override fun detect(gpuProfile: GpuCapabilityProfile): MlCapabilityProfile {
        val nnapiAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1
        val gpuDelegateCandidate = gpuProfile.supportsGlEs32 || gpuProfile.vulkan.isSupported
        val hasHighPerfHint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_COMPUTE)
        } else {
            false
        }

        val recommended = when {
            gpuDelegateCandidate && hasHighPerfHint -> MlAccelerationDelegate.GPU_DELEGATE
            nnapiAvailable -> MlAccelerationDelegate.NNAPI_NPU
            gpuDelegateCandidate -> MlAccelerationDelegate.GPU_DELEGATE
            else -> MlAccelerationDelegate.CPU_XNNPACK
        }

        val summary = buildList {
            if (nnapiAvailable) add("NNAPI")
            if (gpuDelegateCandidate) add("GPU")
            add("CPU")
        }.joinToString(" • ")

        return MlCapabilityProfile(
            nnapiAvailable = nnapiAvailable,
            gpuDelegateCandidate = gpuDelegateCandidate,
            recommendedDelegate = recommended,
            summary = summary
        )
    }
}
