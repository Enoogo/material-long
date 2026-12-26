package com.enoogo.materiallong.engine

import com.enoogo.materiallong.engine.model.PixelSlice
import kotlin.math.abs

/** A screenshot can contain translucent controls at both ends. A matching displacement
 * tells us how far the page moved, but not which copy of those rows is unobscured. */
internal object ImportedImageMatcher {
    data class Seam(val endFirst: Int, val startSecond: Int)

    fun find(first: PixelSlice, second: PixelSlice, start: Int = 0): Seam? {
        val height = minOf(first.height, second.height, 6144)
        if (height < 48 || first.width != second.width) return null
        val offset = first.height - height
        val a = first.crop(offset, height)
        val b = second.crop(0, height)
        val band = MovingBandMatcher.find(a, b, height, expected = null)
        if (band != null) return insideBand(a, b, band, offset, start)

        // Look for moving detail in the interior even when neither outer edge matches.
        val overlap = interiorOverlap(a, b)
        if (overlap != null) {
            val d = overlap.shift
            val y = cut(a, b, d, overlap.span, start - offset - d) ?: return null
            return Seam(offset + d + y, y)
        }

        // Preserve the short suffix/prefix search for nearly disjoint captures.
        val short = height / 3
        if (short < 48) return null
        val tail = first.crop(first.height - short, short)
        val head = second.crop(0, short)
        val small = MovingBandMatcher.find(tail, head, short, expected = null) ?: return null
        return insideBand(tail, head, small, first.height - short, start)
    }

    private fun insideBand(a: PixelSlice, b: PixelSlice, band: MovingBandMatcher.Band,
                           offset: Int, start: Int): Seam? {
        val d = band.delta
        val end = band.bottom - d
        val minimum = start - offset - d
        val verified = sharedDetail(a, b, d, band.top, end)?.span
        // A short scroll can leave a preferred seam above the previous cut.
        // Stay inside the known moving band without rewinding committed rows.
        val span = verified?.takeIf { it.last >= minimum } ?: (band.top until end)
        val y = cut(a, b, d, span, minimum) ?: return null
        return Seam(offset + d + y, y)
    }

    /** Record the positions and polarity of vertical transitions at 64 columns. Flat
     * margins, solid dividers and identical background pixels give no evidence. */
    private class Edges(frame: PixelSlice) {
        val rising = LongArray(frame.height)
        val falling = LongArray(frame.height)
        val active = IntArray(frame.height)
        var count = 0

        init {
            val xs = IntArray(64) { frame.width * (it + 2) / 67 }
            for (y in 2 until frame.height - 2) {
                var up = 0L
                var down = 0L
                for (i in xs.indices) {
                    val delta = luma(frame.getPixel(xs[i], y + 2)) - luma(frame.getPixel(xs[i], y - 2))
                    if (delta >= 18) up = up or (1L shl i)
                    if (delta <= -18) down = down or (1L shl i)
                }
                if ((up or down).countOneBits() < 2 || maxOf(up.countOneBits(), down.countOneBits()) > 56) continue
                rising[y] = up
                falling[y] = down
                active[count++] = y
            }
        }
    }

    private data class Overlap(val shift: Int, val span: IntRange, val support: Int)

    private fun interiorOverlap(a: PixelSlice, b: PixelSlice): Overlap? {
        val first = Edges(a)
        val second = Edges(b)
        val scores = IntArray(a.height)
        for (i in 0 until first.count) {
            val y = first.active[i]
            val up = first.rising[y]
            val down = first.falling[y]
            for (j in 0 until second.count) {
                val z = second.active[j]
                if (z >= y) break
                val common = ((up and second.rising[z]) or (down and second.falling[z])).countOneBits()
                val total = (up or down or second.rising[z] or second.falling[z]).countOneBits()
                if (common >= 2 && common * 4 >= total * 3) scores[y - z] += minOf(common, 16)
            }
        }
        // A title or a repeated icon can cast many votes for a wrong shift. Check
        // the strongest distinct peaks in RGB before deciding between them.
        val threshold = maxOf(48, scores.max() / 3)
        var best: Overlap? = null
        var runnerUp = 0
        for (attempt in 1..8) {
            val d = scores.indices.maxBy { scores[it] }
            if (scores[d] < threshold) break
            scores.fill(0, maxOf(0, d - 3), minOf(scores.size, d + 4))
            val match = sharedDetail(a, b, d, 0, a.height - d) ?: continue
            if (contradictsBody(a, b, match)) continue
            val previous = best
            if (previous == null || match.support > previous.support) {
                runnerUp = previous?.support ?: 0
                best = match
            } else runnerUp = maxOf(runnerUp, match.support)
        }
        return best?.takeIf { runnerUp < it.support * .8f }
    }

    /** Check for a mismatched heading hidden between repeated paragraphs.
     * Inspect the first through last supporting lines, including rows which
     * contributed no votes. A few antialiased pixels are harmless. */
    private fun contradictsBody(a: PixelSlice, b: PixelSlice, match: Overlap): Boolean {
        val margin = a.width / 40
        val step = maxOf(1, a.width / 360)
        var conflicts = 0
        for (y in match.span) {
            var different = 0
            for (x in margin until a.width - margin step step) {
                if (distance(a.getPixel(x, y + match.shift), b.getPixel(x, y)) > 24) different++
            }
            if (different >= 2) conflicts++
        }
        return conflicts > maxOf(2, match.span.count() / 50)
    }

    /** Highest-support interval in second-image coordinates. Blank gaps can connect
     * two lines of text but cannot establish a match. Penalize disagreement at either
     * end so a fading status bar or floating toolbar stays outside the interval. */
    private fun sharedDetail(a: PixelSlice, b: PixelSlice, d: Int, from: Int, end: Int): Overlap? {
        var start = -1
        var score = 0
        var rows = 0
        var best = 0
        var span: IntRange? = null
        val margin = a.width / 40
        val step = maxOf(1, a.width / 128)
        val minSpan = (a.height / 20).coerceIn(24, 128)
        for (y in from until end) {
            var detail = 0
            var conflicts = 0
            var moving = false
            var prevA = a.getPixel(margin, y + d)
            var prevB = b.getPixel(margin, y)
            for (x in margin until a.width - margin step step) {
                val p = a.getPixel(x, y + d)
                val q = b.getPixel(x, y)
                if (distance(p, q) > 14) {
                    conflicts++
                } else {
                    if (distance(prevA, prevB) <= 14 && minOf(distance(p, prevA), distance(q, prevB)) >= 16) detail++
                    if (!moving && distance(a.getPixel(x, y), q) >= 20) moving = true
                }
                prevA = p
                prevB = q
            }
            if (conflicts > detail / 5) {
                score -= minOf(24, conflicts * 4)
                if (score <= 0) {
                    score = 0
                    start = -1
                    rows = 0
                }
            } else if (moving && detail >= 2) {
                if (start < 0) start = y
                score += minOf(detail, 12)
                rows++
                if (score > best && score >= 64 && rows >= 12 && y - start >= minSpan) {
                    best = score
                    span = start..y
                }
            }
        }
        return span?.let { Overlap(d, it, best) }
    }

    /** Prefer a quiet row near the center of the verified overlap, away from text
     * and edge effects. The previous pair may already have committed some rows. */
    private fun cut(a: PixelSlice, b: PixelSlice, d: Int, span: IntRange, minimum: Int): Int? {
        val start = maxOf(span.first, minimum, 1)
        if (start > span.last) return null
        val middle = (start + span.last) / 2
        val radius = minOf(96, (span.last - start) / 4)
        return (middle - radius..middle + radius).minBy { y ->
            var cost = abs(y - middle)
            for (x in 0 until a.width step maxOf(1, a.width / 256)) {
                val p = a.getPixel(x, y + d)
                val q = b.getPixel(x, y)
                cost += 4 * distance(p, q) + distance(q, b.getPixel(x, y - 1))
            }
            cost
        }
    }

    private fun luma(c: Int): Int =
        ((c shr 16 and 255) * 77 + (c shr 8 and 255) * 150 + (c and 255) * 29) shr 8

    private fun distance(p: Int, q: Int): Int = maxOf(
        abs((p shr 16 and 255) - (q shr 16 and 255)),
        abs((p shr 8 and 255) - (q shr 8 and 255)),
        abs((p and 255) - (q and 255))
    )
}
