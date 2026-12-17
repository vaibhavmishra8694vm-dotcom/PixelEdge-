package com.example.core.imaging

import com.example.core.graph.BlendMode
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue

/**
 * Categorized creative Style Packs for PixelEdge Looks & Custom Presets.
 */
enum class LookPackCategory(val label: String) {
    ALL("All"),
    FILM("Film Stock"),
    CINEMA("Cinema"),
    EDITORIAL("Studio"),
    CUSTOM("My Presets");

    companion object {
        fun fromStoredName(raw: String?): LookPackCategory =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: ALL
    }
}

/**
 * Compact 3-tone palette swatch rendered on look/preset cards.
 */
data class LookPreviewSwatch(
    val shadowArgb: Long,
    val midtoneArgb: Long,
    val highlightArgb: Long,
    val isMonochrome: Boolean = false
)

/**
 * Non-destructive target node configuration captured inside a [StudioLookPreset].
 * Only touches tone, color, detail, grain, and optical effects (never geometry, healing, or masks).
 */
data class LookNodeRecipe(
    val kind: EditNodeKind,
    val opacity: Float = 1f,
    val blendMode: BlendMode = BlendMode.NORMAL,
    val parameters: Map<String, NodeParamValue> = emptyMap()
) {
    fun sanitized(): LookNodeRecipe = copy(
        opacity = if (opacity.isFinite()) opacity.coerceIn(0f, 1f) else 1f
    )
}

/**
 * Immutable Film Simulation, Style Pack look, or user-authored Custom Preset.
 */
data class StudioLookPreset(
    val id: String,
    val name: String,
    val subtitle: String,
    val category: LookPackCategory,
    val isBuiltIn: Boolean,
    val swatch: LookPreviewSwatch,
    val nodeRecipes: Map<EditNodeKind, LookNodeRecipe>,
    val createdAtMillis: Long = 0L,
    val updatedAtMillis: Long = 0L
) {
    fun hasOverridesFor(kind: EditNodeKind): Boolean = nodeRecipes.containsKey(kind)
}

/**
 * Lightweight active look attribution stored cleanly alongside [com.example.core.graph.EditGraph]
 * and serialized optionally in `.pxe` recipes.
 */
data class ActiveLookMetadata(
    val lookId: String,
    val lookName: String,
    val strength: Float = 1.0f
) {
    fun sanitized(): ActiveLookMetadata = copy(
        lookId = lookId.ifBlank { "custom_look" },
        lookName = lookName.ifBlank { "Studio Look" },
        strength = if (strength.isFinite()) {
            strength.coerceIn(StudioLookEngine.MIN_LOOK_STRENGTH, StudioLookEngine.MAX_LOOK_STRENGTH)
        } else {
            StudioLookEngine.DEFAULT_LOOK_STRENGTH
        }
    )
}
