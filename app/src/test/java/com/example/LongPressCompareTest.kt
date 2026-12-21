package com.example

import com.example.core.graph.EditNodeKind
import com.example.ui.editor.EditorGestureEngine
import com.example.ui.editor.EditorInteractionMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LongPressCompareTest {

    @Test
    fun longPressActivatesAfterDelayAndDeactivatesOnRelease() {
        val tracker = EditorGestureEngine.LongPressCompareTracker(delayMs = 300L, slopPx = 18f)
        tracker.onDown(x = 200f, y = 300f, timeMs = 1_000L, allowed = true)

        assertFalse("Should not trigger before 300ms", tracker.onCheckTimer(1_250L))
        assertFalse(tracker.isHoldingOriginal)

        assertTrue("Should trigger at 300ms", tracker.onCheckTimer(1_300L))
        assertTrue(tracker.isHoldingOriginal)
        assertFalse("Should not trigger twice", tracker.onCheckTimer(1_500L))

        assertTrue("Release should report deactivation", tracker.onRelease())
        assertFalse(tracker.isHoldingOriginal)
        assertFalse("Second release should be a no-op", tracker.onRelease())
    }

    @Test
    fun movementBefore300msCancelsLongPress() {
        val tracker = EditorGestureEngine.LongPressCompareTracker(delayMs = 300L, slopPx = 18f)
        tracker.onDown(x = 100f, y = 100f, timeMs = 500L, allowed = true)

        // Small jitter inside slop keeps hold armed
        tracker.onMove(x = 106f, y = 105f)
        assertTrue(tracker.armed)

        // Drag past slop cancels hold before timer fires
        tracker.onMove(x = 140f, y = 100f)
        assertFalse(tracker.armed)
        assertFalse("Timer must not activate after drag", tracker.onCheckTimer(900L))
        assertFalse(tracker.isHoldingOriginal)
    }

    @Test
    fun multiTouchCancelsPendingAndActiveLongPress() {
        val pending = EditorGestureEngine.LongPressCompareTracker(delayMs = 300L, slopPx = 18f)
        pending.onDown(x = 100f, y = 100f, timeMs = 0L, allowed = true)
        assertFalse(pending.onMultiTouch())
        assertFalse(pending.onCheckTimer(400L))

        val active = EditorGestureEngine.LongPressCompareTracker(delayMs = 300L, slopPx = 18f)
        active.onDown(x = 100f, y = 100f, timeMs = 0L, allowed = true)
        assertTrue(active.onCheckTimer(350L))
        assertTrue("Multi-touch should deactivate active hold", active.onMultiTouch())
        assertFalse(active.isHoldingOriginal)
    }

    @Test
    fun longPressDisabledInBrushMaskCropHealSelectiveModes() {
        // Allowed in normal view, Tune Image, Inspect mode
        assertTrue(
            EditorGestureEngine.shouldAllowLongPressCompare(
                isMaskEditingMode = false,
                isComparingSnapshot = false,
                isGeneratingSmartMask = false,
                isAiRestoreRunning = false,
                interactionMode = EditorInteractionMode.TUNE,
                selectedNodeKind = EditNodeKind.EXPOSURE_TONE
            )
        )
        assertTrue(
            EditorGestureEngine.shouldAllowLongPressCompare(
                isMaskEditingMode = false,
                isComparingSnapshot = false,
                isGeneratingSmartMask = false,
                isAiRestoreRunning = false,
                interactionMode = EditorInteractionMode.INSPECT,
                selectedNodeKind = EditNodeKind.CROP_TRANSFORM
            )
        )

        // Disabled during mask/brush editing
        assertFalse(
            EditorGestureEngine.shouldAllowLongPressCompare(
                isMaskEditingMode = true,
                isComparingSnapshot = false,
                isGeneratingSmartMask = false,
                isAiRestoreRunning = false,
                interactionMode = EditorInteractionMode.TUNE,
                selectedNodeKind = EditNodeKind.EXPOSURE_TONE
            )
        )

        // Disabled in Crop, Heal/Clone, and Selective Points while in TUNE mode
        listOf(
            EditNodeKind.CROP_TRANSFORM,
            EditNodeKind.HEAL_RETOUCH,
            EditNodeKind.SELECTIVE_POINTS
        ).forEach { kind ->
            assertFalse(
                "Long-press compare must be disabled for $kind",
                EditorGestureEngine.shouldAllowLongPressCompare(
                    isMaskEditingMode = false,
                    isComparingSnapshot = false,
                    isGeneratingSmartMask = false,
                    isAiRestoreRunning = false,
                    interactionMode = EditorInteractionMode.TUNE,
                    selectedNodeKind = kind
                )
            )
        }
    }
}
