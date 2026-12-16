package com.example

import android.graphics.Bitmap
import android.graphics.Color
import com.example.core.imaging.HealingEngine
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HealingBitmapRobolectricTest {

    @Test
    fun autoSourceMatcherPrefersCleanMatchingRegionOverClutteredObstacle() {
        val w = 160
        val h = 160
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        // Smooth warm skin-tone background everywhere
        bmp.eraseColor(Color.rgb(210, 175, 150))

        // High-contrast noisy checkerboard obstacle on the right side of center (x in 92..135)
        for (y in 50..110) {
            for (x in 92..135) {
                val dark = ((x / 4 + y / 4) % 2) == 0
                bmp.setPixel(x, y, if (dark) Color.rgb(30, 30, 30) else Color.rgb(245, 245, 245))
            }
        }
        // Small dark blemish right at the center (80, 80)
        for (y in 77..83) {
            for (x in 77..83) {
                bmp.setPixel(x, y, Color.rgb(65, 40, 35))
            }
        }

        val (ox, oy) = HealingEngine.findBestSourceOffset(
            targetX = 0.50f,
            targetY = 0.50f,
            radius = 0.04f,
            bitmap = bmp
        )
        val chosenX = ((0.50f + ox) * w).toInt().coerceIn(0, w - 1)
        val chosenY = ((0.50f + oy) * h).toInt().coerceIn(0, h - 1)
        val chosenColor = bmp.getPixel(chosenX, chosenY)

        // Chosen source must land on the clean warm background, NOT inside the checkerboard obstacle
        assertTrue(
            "Auto-source should avoid high-variance obstacle (chosen=($chosenX,$chosenY))",
            Color.red(chosenColor) > 180 && Color.green(chosenColor) > 150 && chosenX < 92 || chosenY < 50 || chosenY > 110
        )
        bmp.recycle()
    }

    @Test
    fun autoDustDetectorFindsIsolatedSensorDustSpeckOnUniformSky() {
        val w = 200
        val h = 200
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.rgb(175, 200, 225))

        // Paint one crisp isolated dark dust speck around (100, 100)
        for (y in 97..103) {
            for (x in 97..103) {
                bmp.setPixel(x, y, Color.rgb(45, 50, 55))
            }
        }

        val detected = HealingEngine.detectAutoDustSpots(bmp, maxSpots = 5)
        assertTrue("Expected at least 1 detected dust spot", detected.isNotEmpty())
        val first = detected.first()
        assertTrue("Detected spot should be near (0.5, 0.5), got (${first.targetX}, ${first.targetY})",
            kotlin.math.abs(first.targetX - 0.5f) < 0.06f && kotlin.math.abs(first.targetY - 0.5f) < 0.06f
        )
        bmp.recycle()
    }
}
