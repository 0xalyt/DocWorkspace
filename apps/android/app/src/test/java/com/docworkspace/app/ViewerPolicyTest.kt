package com.docworkspace.app

import com.docworkspace.app.core.ViewerPolicy
import org.junit.Assert.assertEquals
import org.junit.Test

class ViewerPolicyTest {
    @Test
    fun imageSamplingUsesPowerOfTwoWithoutNeedlessDetailLoss() {
        assertEquals(1, ViewerPolicy.imageSampleSize(1200, 800, 1600))
        assertEquals(2, ViewerPolicy.imageSampleSize(3200, 800, 1600))
        assertEquals(4, ViewerPolicy.imageSampleSize(6400, 800, 1600))
        assertEquals(1, ViewerPolicy.imageSampleSize(0, 800, 1600))
    }

    @Test
    fun pdfRenderWidthIsReadableAndBounded() {
        assertEquals(720, ViewerPolicy.pdfRenderWidth(360))
        assertEquals(1080, ViewerPolicy.pdfRenderWidth(1080))
        assertEquals(1800, ViewerPolicy.pdfRenderWidth(4000))
    }

    @Test
    fun pdfRenderSizePreservesAspectButBoundsExtremePages() {
        assertEquals(1080 to 540, ViewerPolicy.pdfRenderSize(2000, 1000, 1080))
        val extreme = ViewerPolicy.pdfRenderSize(100, 20_000, 1800)
        assertEquals(2400, maxOf(extreme.first, extreme.second))
        assertEquals(360, extreme.first)
    }
}
