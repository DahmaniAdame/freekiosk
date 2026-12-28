package com.freekiosk

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import kotlin.math.ln
import kotlin.math.min
import kotlin.random.Random

/** When each cell of the picture drops in. Fast at first, then slower, as nobody knows how long the app takes. */
object PixelBuild {
    const val DROP_MS = 380L
    const val FINISH_MS = 500L
    /** Not finished yet; far away, yet safe to add to. */
    const val NEVER = Long.MAX_VALUE / 2
    private const val PACE_MS = 2600.0
    private const val JITTER_ROWS = 7.0

    /** Cells from the bottom row up, loosely mixed so the edge looks like falling pixels. */
    fun order(cells: List<Int>, columns: Int, random: Random = Random(7)): List<Int> =
        cells.map { it to it / columns - random.nextDouble() * JITTER_ROWS }.sortedByDescending { it.second }.map { it.first }

    fun startOf(position: Int, count: Int): Long = (-PACE_MS * ln(1 - 0.97 * position / count)).toLong()

    /** Cells still missing when the video is ready follow within [FINISH_MS]. */
    fun startOf(position: Int, count: Int, finishAt: Long): Long =
        min(startOf(position, count), finishAt + FINISH_MS * position / count)
}

/** Loading screen: builds the pixel icon of the tapped service, the one on its home tile. */
class PixelLoaderView(context: Context) : View(context) {
    private var cells = IntArray(0)
    private var order = emptyList<Int>()
    private var settled = 0
    private var startedAt = 0L
    private var finishAt = PixelBuild.NEVER
    private val picture = Bitmap.createBitmap(COLUMNS, COLUMNS, Bitmap.Config.ARGB_8888)
    private val area = Rect()
    private val crisp = Paint().apply { isFilterBitmap = false }
    private val paint = Paint()

    fun start(icon: Int) {
        val source = BitmapFactory.decodeResource(resources, icon, BitmapFactory.Options().apply { inScaled = false })
        val step = source.width / COLUMNS
        cells = IntArray(COLUMNS * COLUMNS) { source.getPixel(it % COLUMNS * step, it / COLUMNS * step) }
        order = PixelBuild.order(cells.indices.filter { Color.alpha(cells[it]) != 0 }, COLUMNS)
        picture.eraseColor(Color.TRANSPARENT)
        settled = 0
        startedAt = SystemClock.uptimeMillis()
        finishAt = if (ValueAnimator.areAnimatorsEnabled()) PixelBuild.NEVER else -PixelBuild.FINISH_MS - PixelBuild.DROP_MS
        invalidate()
    }

    /** The video is there: complete the picture before the screen opens. */
    fun finish() {
        if (finishAt == PixelBuild.NEVER) finishAt = SystemClock.uptimeMillis() - startedAt
    }

    override fun onDraw(canvas: Canvas) {
        if (order.isEmpty()) return
        val now = SystemClock.uptimeMillis() - startedAt
        val cell = (min(width, height) * SCREEN_SHARE / COLUMNS).toInt().coerceAtLeast(1)
        val left = (width - cell * COLUMNS) / 2
        val top = (height - cell * COLUMNS) / 2
        while (settled < order.size &&
            now >= PixelBuild.startOf(settled, order.size, finishAt) + PixelBuild.DROP_MS) {
            val index = order[settled++]
            picture.setPixel(index % COLUMNS, index / COLUMNS, cells[index])
        }
        area.set(left, top, left + cell * COLUMNS, top + cell * COLUMNS)
        canvas.drawBitmap(picture, null, area, crisp)
        for (position in settled until order.size) {
            val age = now - PixelBuild.startOf(position, order.size, finishAt)
            if (age < 0) break
            val rest = 1 - min(1f, age / PixelBuild.DROP_MS.toFloat())
            val index = order[position]
            val x = left + index % COLUMNS * cell
            val y = top + index / COLUMNS * cell - (rest * rest * DROP_CELLS * cell).toInt()
            paint.color = cells[index]
            paint.alpha = ((1 - rest) * 255).toInt()
            canvas.drawRect(x.toFloat(), y.toFloat(), (x + cell).toFloat(), (y + cell).toFloat(), paint)
        }
        if (settled < order.size) postInvalidateOnAnimation()
    }

    private companion object {
        const val COLUMNS = 35
        const val SCREEN_SHARE = 0.4f
        const val DROP_CELLS = 5
    }
}
