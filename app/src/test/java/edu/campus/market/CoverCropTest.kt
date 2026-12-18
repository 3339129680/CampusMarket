package edu.campus.market

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverCropTest {
    private fun near(expected: Float, actual: Float) = assertEquals(expected, actual, .001f)

    @Test fun portraitCanShowTopOrBottomAndReset() {
        val crop = CoverCrop(900, 1600)
        near(400f, crop.height)
        near(600f, crop.top)
        crop.adjust(dx = 5f, dy = 4f)
        near(0f, crop.top)
        near(0f, crop.left)
        crop.adjust(dy = -4f)
        near(1200f, crop.top)
        crop.reset()
        near(600f, crop.top)
    }

    @Test fun panoramaCanReachBothEnds() {
        val crop = CoverCrop(1800, 400)
        near(450f, crop.left)
        crop.adjust(dx = .5f)
        near(0f, crop.left)
        crop.adjust(dx = -1f)
        near(900f, crop.left)
    }

    @Test fun pinchKeepsThePointUnderTheFingersAndCopyIsIndependent() {
        val original = CoverCrop(900, 800)
        val crop = original.copy()
        crop.adjust(scale = 2f, x = .35f, y = .75f, dx = .1f)
        near(original.left + original.width * .25f, crop.left + crop.width * .35f)
        near(original.top + original.height * .75f, crop.top + crop.height * .75f)
        near(1f, original.zoom)
        near(200f, original.top)
    }

    @Test fun zoomAndPanNeverRevealEmptyEdges() {
        for ((w, h) in listOf(1001 to 1500, 2048 to 513, 900 to 400, 1 to 1)) {
            val crop = CoverCrop(w, h)
            for (scale in listOf(8f, 1.5f, 2.9f, .2f)) {
                for (delta in listOf(-3f, .3f, 10f)) {
                    crop.adjust(scale, .1f, .8f, delta, -delta)
                    near(scale.coerceIn(1f, 4f), crop.zoom)
                    near(2.25f, crop.width / crop.height)
                    assertTrue(crop.left >= 0 && crop.top >= 0)
                    assertTrue(crop.left + crop.width <= w + .001f && crop.top + crop.height <= h + .001f)
                }
            }
        }
    }
}
