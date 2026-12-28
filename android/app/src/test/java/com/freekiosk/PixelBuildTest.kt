package com.freekiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PixelBuildTest {
    @Test
    fun buildsEveryCellOnceFromTheBottom() {
        val cells = (0 until 35 * 35).toList()
        val order = PixelBuild.order(cells, 35)
        assertEquals(cells, order.sorted())
        assertTrue(order.first() / 35 >= 27)
        assertTrue(order.last() / 35 <= 7)
    }

    @Test
    fun cellsFollowInOrderAndCompleteSoonAfterTheVideoStarts() {
        val starts = (0 until 1000).map { PixelBuild.startOf(it, 1000, 3000) }
        assertEquals(starts.sorted(), starts)
        assertTrue(starts.last() <= 3000 + PixelBuild.FINISH_MS)
        assertTrue(PixelBuild.startOf(999, 1000, PixelBuild.NEVER) in 5000L..15000L)
    }
}
