package com.enoogo.materiallong.engine

import com.enoogo.materiallong.engine.model.PixelSlice
import kotlin.math.abs

/**
 * Grid cells and text layers can be rasterised at adjacent integer offsets.
 * Use independent vertical edges to locate the overlap, then verify original
 * pixels. Never accept an offset from the gesture distance or a plain fill.
 */
internal class LocalMotionMatcher {
    private var votes = IntArray(0)
    private var support = IntArray(0)

    private fun diff(a: Int, b: Int) = maxOf(
        abs((a shr 16 and 255) - (b shr 16 and 255)),
        abs((a shr 8 and 255) - (b shr 8 and 255)),
        abs((a and 255) - (b and 255))
    )

    fun find(a: PixelSlice, b: PixelSlice, hint: Int?): MovingBandMatcher.Band? {
        val h = a.height
        if (h < 100) return null
        if (support.size != h) {
            votes = IntArray(2 * h)
            support = IntArray(h)
        }
        if (hint != null && hint > 0) validate(a, b, hint)?.let { return it }
        votes.fill(0)
        val stride = maxOf(2, h / 190)
        val left = a.width / 12
        val right = a.width - left
        // Sample a different set of columns on each row. A two-colour edge
        // plus a second point to its right is much less ambiguous than colour alone.
        val step = maxOf(3, (right - left) / 10)
        val dx = maxOf(2, a.width / 65)
        for (y in 2 until h - 2 step stride) {
            val start = left + ((y / stride * 17) % step)
            for (x in start until right - dx step step) {
                val p = a.getPixel(x, y)
                val q = a.getPixel(x, y - 2)
                if (diff(p, q) < 20 || diff(p, b.getPixel(x, y)) < 10) continue
                val r = a.getPixel(x + dx, y)
                for (row in 2 until h - 2) {
                    val v = b.getPixel(x, row)
                    if (diff(p, v) <= 9 && diff(q, b.getPixel(x, row - 2)) <= 9 &&
                        diff(r, b.getPixel(x + dx, row)) <= 9) votes[h + y - row]++
                }
            }
        }
        var peak = 0
        for (i in 1 until votes.size) if (votes[i] > votes[peak]) peak = i
        val d = peak - h
        if (d <= 0 || d == hint || votes[peak] < 10) return null
        for (i in 1 until votes.size) {
            if (abs(i - peak) > 1 && votes[i] * 10 >= votes[peak] * 9) return null
        }
        return validate(a, b, d)
    }

    private fun validate(a: PixelSlice, b: PixelSlice, delta: Int): MovingBandMatcher.Band? {
        val h = a.height
        if (delta !in 1..h - maxOf(32, h / 9)) return null
        val margin = a.width / 13
        val step = maxOf(1, (a.width - 2 * margin) / 72)
        val right = a.width - margin
        val window = (h / 40).coerceIn(8, 64)
        var first = -1
        var last = -1
        var rolling = 0
        var good = 0
        var strong = 0
        var exact = 0
        var adjacent = 0
        var lower = 0
        var higher = 0
        // A gallery can draw the clock over moving thumbnails, while a
        // translucent bottom bar slides across the other end. Keep both
        // out of the *evidence* window, never out of the output image.
        val guard = minOf(h / 10, (h - delta) / 5)
        for (y in delta + guard until h - guard) {
            val row = y - delta
            var features = 0
            var matches = 0
            var errors = 0
            for (x in margin until right step step) {
                val p = a.getPixel(x, y)
                val q = b.getPixel(x, row)
                val error = diff(p, q)
                val up = diff(p, b.getPixel(x, row - 1))
                val down = diff(p, b.getPixel(x, row + 1))
                val minimum = minOf(error, up, down)
                if (minimum > 13) errors++
                if (diff(p, b.getPixel(x, y)) < 12 || diff(p, a.getPixel(x, y - 1)) < 12) continue
                features++
                if (minimum > 10) continue
                matches++
                if (minimum == error) exact++ else {
                    adjacent++
                    if (up < down) higher++ else lower++
                }
            }
            val ok = matches >= 2 && matches * 4 >= features * 3 && errors * step < (right - margin) / 8
            support[y] = if (ok) 1 else 0
            if (ok) { good++; strong += matches }
            rolling += support[y]
            if (y - window >= delta + guard) rolling -= support[y - window]
            if (rolling >= maxOf(3, window / 10)) {
                var begin = maxOf(delta + guard, y - window + 1)
                while (support[begin] == 0) begin++
                if (first == -1) first = begin
                if (ok) last = y
            }
        }
        val overlap = last - first + 1
        if (first < 0 || overlap < maxOf(40, h / 9) || good < 12 || strong < maxOf(60, h / 14) ||
            exact * 3 < adjacent) return null
        // Do not truncate an interior conflict to get an apparently good seam.
        // Validate in small areas, discounting broad flat patches such as a
        // playing tile whose fill changes between frames.
        val shift = when {
            higher > exact -> delta + 1
            lower > exact && delta > 1 -> delta - 1
            else -> delta
        }
        var selected = -1
        var best = Int.MAX_VALUE
        val cell = maxOf(12, h / 45)
        val cols = 10
        val details = IntArray(cols)
        val conflicts = IntArray(cols)
        var compared = 0
        var wrong = 0
        var stableRows = 0
        var mismatchedRows = 0
        for (y in first..last) {
            val row = y - shift
            if (row < 1 || row >= h - 1) continue
            var cost = 0
            var rowErrors = 0
            for (x in margin until right - 1 step maxOf(1, step / 2)) {
                val p = a.getPixel(x, y)
                val q = b.getPixel(x, row)
                val error = diff(p, q)
                val bestError = if (error <= 8) error else minOf(error,
                    diff(p, b.getPixel(x, row - 1)), diff(p, b.getPixel(x, row + 1)))
                val edge = maxOf(diff(p, a.getPixel(x + 1, y)), diff(q, b.getPixel(x + 1, row)),
                    diff(p, a.getPixel(x, y - 1)), diff(q, b.getPixel(x, row - 1)))
                cost += minOf(error, 45) + minOf(edge, 18)
                if (bestError > 14) rowErrors++
                if (edge < 16) continue
                val c = (x - margin) * cols / (right - margin)
                compared++
                details[c]++
                if (bestError > 16) { conflicts[c]++; wrong++ }
            }
            if (rowErrors < 3) stableRows++ else mismatchedRows++
            if (y >= first + overlap / 5 && y < last - overlap / 5) {
                val score = cost + abs(y - first - overlap / 2) / 2
                if (score < best) { best = score; selected = y }
            }
            if ((y - first + 1) % cell == 0 || y == last) {
                for (i in details.indices) {
                    if (conflicts[i] >= 7 && conflicts[i] * 3 > details[i]) return null
                }
                details.fill(0)
                conflicts.fill(0)
            }
        }
        if (selected < 0 || compared < 80 || wrong * 100 > compared ||
            mismatchedRows > stableRows / 2) return null
        return MovingBandMatcher.Band(maxOf(0, first - shift - guard), minOf(h, last + 1 + guard), shift,
            wrong.toFloat() / compared, true, selected)
    }
}
