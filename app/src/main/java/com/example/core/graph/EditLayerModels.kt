package com.example.core.graph

import com.example.core.imaging.MaskEngine
import com.example.core.imaging.NodeMaskStack
import java.util.UUID

/**
 * Graph-level common layer that groups multiple non-destructive tool nodes under a single
 * shared region mask stack, visibility toggle, opacity multiplier, invert flag, and z-order.
 *
 * The built-in base layer ("Photo") is represented by `layerId == null` on [EditNode] and
 * has no layer mask.
 */
data class EditLayer(
    val id: String = "layer_${UUID.randomUUID().toString().take(8)}",
    val name: String,
    val maskStack: NodeMaskStack = NodeMaskStack(),
    val isVisible: Boolean = true,
    val opacity: Float = 1f,
    val inverted: Boolean = false,
    val order: Int = 0
) {
    val clampedOpacity: Float
        get() = if (opacity.isFinite()) opacity.coerceIn(0f, 1f) else 1f

    val hasActiveMask: Boolean
        get() = maskStack.hasActiveMask

    fun effectiveMaskStack(): NodeMaskStack? {
        val clean = maskStack.sanitized()
        if (!clean.hasActiveMask) return null
        return if (inverted) clean.copy(inverted = !clean.inverted) else clean
    }

    fun sanitized(): EditLayer = copy(
        id = id.trim().ifEmpty { "layer_${UUID.randomUUID().toString().take(8)}" },
        name = name.trim().ifEmpty { DEFAULT_LAYER_NAME }.take(MAX_NAME_LENGTH),
        maskStack = maskStack.sanitized(),
        opacity = clampedOpacity,
        order = order.coerceAtLeast(0)
    )

    companion object {
        const val MAX_LAYERS = 8
        const val MAX_NAME_LENGTH = 36
        const val DEFAULT_LAYER_NAME = "Layer"

        /**
         * Tools that modify global canvas geometry or whole-photo restoration and are
         * never scoped to a common layer (`layerId` is always `null`).
         */
        val GLOBAL_ONLY_NODE_KINDS: Set<EditNodeKind> = setOf(
            EditNodeKind.CROP_TRANSFORM,
            EditNodeKind.HEAL_RETOUCH,
            EditNodeKind.AI_RESTORE,
            EditNodeKind.SOURCE_INPUT,
            EditNodeKind.ML_MASK_REFINEMENT,
            EditNodeKind.FRAME_BORDER,
            EditNodeKind.TEXT_OVERLAY,
            EditNodeKind.CANVAS_EXPAND
        )

        fun isGlobalOnly(kind: EditNodeKind): Boolean = kind in GLOBAL_ONLY_NODE_KINDS

        fun normalizeOrder(layers: List<EditLayer>): List<EditLayer> =
            layers.sortedBy { it.order }.mapIndexed { idx, layer ->
                layer.sanitized().copy(order = idx)
            }

        fun computeLayerFingerprint(layer: EditLayer): Long {
            var h = 31L
            h = mixLong(h, layer.id.hashCode().toLong())
            h = mixLong(h, if (layer.isVisible) 1L else 0L)
            h = mixLong(h, layer.clampedOpacity.toBits().toLong())
            h = mixLong(h, if (layer.inverted) 1L else 0L)
            h = mixLong(h, layer.order.toLong())
            val eff = layer.effectiveMaskStack()
            h = mixLong(
                h,
                if (eff != null) MaskEngine.computeMaskStackFingerprint(eff) else 0L
            )
            return h
        }

        private fun mixLong(seed: Long, value: Long): Long {
            var x = seed xor (value + 0x9E3779B97F4A7C15UL.toLong() + (seed shl 6) + (seed ushr 2))
            x = (x xor (x ushr 30)) * -0x40a7b892e31b1a47L
            x = (x xor (x ushr 27)) * -0x6b2fb644ecceee15L
            return x xor (x ushr 31)
        }
    }
}
