package com.enoogo.materiallong.engine

import com.enoogo.materiallong.engine.model.PixelSlice
import kotlin.math.abs

/**
 * Discover the moving viewport from two frames. Score only pixels that would
 * distinguish translation from staying still. A white margin, pinned header or
 * identical list divider cannot vote for a displacement by itself.
 */
internal object MovingBandMatcher {
    data class Band(val top: Int, val bottom: Int, val delta: Int, val error: Float, val trimmedTail: Boolean,
                    val seam: Int? = null)
    private const val COLS = 32

    private fun distance(a: Int, b: Int): Int = maxOf(
        abs((a shr 16 and 255) - (b shr 16 and 255)),
        abs((a shr 8 and 255) - (b shr 8 and 255)),
        abs((a and 255) - (b and 255))
    )

    fun find(first: PixelSlice, second: PixelSlice, limit: Int, expected: Int?, candidate: Int? = null): Band? {
        val h = first.height
        if (h < 48 || second.height != h || first.width != second.width) return null
        val a = IntArray(h * COLS)
        val b = IntArray(a.size)
        val changes = IntArray(h)
        val xs = IntArray(COLS) { first.width * (it + 1) / (COLS + 1) }
        for (y in 0 until h) {
            var mask = 0
            for (x in xs.indices) {
                val i = y * COLS + x
                a[i] = first.getPixel(xs[x], y)
                b[i] = second.getPixel(xs[x], y)
                if (distance(a[i], b[i]) >= 9) mask = mask or (1 shl x)
            }
            changes[y] = mask
        }
        // Require a cluster of changes. Ignore isolated timer / scrollbar pixels.
        fun edge(reverse: Boolean): Int {
            var count = 0
            val window = (h / 32).coerceIn(8, 48)
            fun active(i: Int) = Integer.bitCount(changes[if (reverse) h - 1 - i else i]) >= 2
            for (i in 0 until h) {
                if (active(i)) count++
                if (i >= window && active(i - window)) count--
                if (count >= window / 3) {
                    var j = maxOf(0, i - window + 1)
                    while (!active(j)) j++
                    return j
                }
            }
            return h
        }
        val firstChange = edge(false)
        val bottom = h - edge(true)
        if (bottom <= firstChange) return null

        // A changing clock or video above the pinned panel must not expand the
        // search area across a large stationary gap. Try the list below it first.
        var gap = 0
        var longest = h / 9
        var lower = firstChange
        for (y in firstChange until bottom) {
            if (Integer.bitCount(changes[y]) < 2) {
                gap++
            } else {
                if (gap > longest && y > h / 3 && bottom - y >= h / 6) {
                    lower = y
                    longest = gap
                }
                gap = 0
            }
        }
        if (lower != firstChange) {
            search(a, b, changes, lower, bottom, limit, expected, candidate)?.let { return it }
        }
        return search(a, b, changes, firstChange, bottom, limit, expected, candidate)
    }

    private fun search(a: IntArray, b: IntArray, changes: IntArray, top: Int, bottom: Int,
                       limit: Int, expected: Int?, candidate: Int?): Band? {
        val span = bottom - top
        // Only an independently voted offset can use a short overlap. Blind
        // searches retain the larger evidence window for repeated content.
        val minShared = maxOf(24, if (candidate == null) span / 7 else span / 12)
        val maxShift = minOf(limit, span - minShared)
        if (maxShift < 1) return null
        val coarseStep = maxOf(1, span / 160)
        val scores = FloatArray(if (candidate == null) maxShift + 1 else 1)
        val errors = FloatArray(scores.size)
        val cuts = IntArray(scores.size) { bottom }
        fun score(d: Int, step: Int) {
            val index = if (candidate == null) d else 0
            cuts[index] = bottom
            scores[index] = 0f
            var samples = 0
            var good = 0
            var inlierRows = 0
            var firstGood = bottom
            var lastGood = 0
            var residual = 0
            // A footer can slide away with the first swipe. It then changes at zero
            // shift AND at the true shift. Track a supported prefix of the overlap
            // before that conflicting tail, without ignoring any interior rows.
            val earliestCut = maxOf(bottom - changes.size / 3, top + d + minShared)
            var bestSupport = 0
            var prefixScore = 0f
            var prefixError = 0f
            var prefixEnd = bottom
            var prefixSamples = 0
            var prefixGood = 0
            for (y in top + d until bottom step step) {
                var mask = changes[y] or changes[y - d]
                if (mask == 0) continue
                val start = good
                val count = Integer.bitCount(mask)
                samples += count
                while (mask != 0) {
                    val x = Integer.numberOfTrailingZeros(mask)
                    mask = mask and (mask - 1)
                    val diff = distance(a[y * COLS + x], b[(y - d) * COLS + x])
                    if (diff <= 6) {
                        good++
                        residual += diff
                    }
                }
                if (good - start >= maxOf(2, count * 3 / 4)) {
                    firstGood = minOf(firstGood, y)
                    lastGood = y
                    inlierRows++
                    if (y + 1 >= earliestCut && inlierRows >= 6 && lastGood - firstGood >= minShared / 2 &&
                        good >= 32 && good >= samples * 0.92f) {
                        // Prefer a longer consensus over a short accidental perfect match.
                        val support = good - 4 * (samples - good)
                        if (support > bestSupport) {
                            bestSupport = support
                            prefixEnd = y + 1
                            prefixSamples = samples
                            prefixGood = good
                            prefixError = residual.toFloat() / good
                            prefixScore = good.toFloat() / samples - prefixError * 0.012f
                        }
                    }
                }
            }
            val tailSamples = samples - prefixSamples
            if (prefixEnd < bottom && tailSamples >= 8 && (good - prefixGood) * 4 < tailSamples * 3) {
                cuts[index] = prefixEnd
                errors[index] = prefixError
                scores[index] = prefixScore
                return
            }
            if (inlierRows < 6 || lastGood - firstGood < minShared / 2 ||
                good < 32 || good < samples * 0.80f) return
            errors[index] = residual.toFloat() / good
            scores[index] = good.toFloat() / samples - errors[index] * 0.012f
        }
        fun result(delta: Int, index: Int): Band {
            val end = cuts[index]
            val seam = if (end == bottom) end else end - (end - top - delta) / 8
            return Band(top, seam, delta, errors[index], end < bottom)
        }
        if (candidate != null) {
            if (candidate !in 1..maxShift) return null
            score(candidate, 1)
            return if (scores[0] >= .8f) result(candidate, 0) else null
        }
        for (d in 1..maxShift) score(d, coarseStep)
        // A coarse stride can step right over a one-pixel divider or a glyph
        // edge. Recheck every credible offset at native vertical resolution
        // before using the stroke distance to disambiguate repeated items.
        if (coarseStep > 1) {
            for (d in 1..maxShift) if (scores[d] > 0f) score(d, 1)
        }
        val peak = scores.maxOrNull() ?: return null
        if (peak < 0.8f) return null
        var best = 0
        for (d in 1..maxShift) {
            if (scores[d] < peak - 0.003f) continue
            if (best == 0) best = d
            else if (expected != null && abs(expected - d) < abs(expected - best)) best = d
            else if (expected == null && d - best > 3) return null
        }
        // A skipped row pitch and an actual partial final step can look identical.
        // A distant tie without a credible stroke prior is unsafe.
        for (d in 1..maxShift) {
            if (abs(d - best) > 4 && scores[d] >= peak - 0.003f &&
                (expected == null || abs(best - expected) > maxOf(24, expected / 8))) return null
        }
        // Cut inside the shared body rather than on a possible footer shadow.
        // The engine holds the remaining rows back and emits the LAST frame's
        // tail once. This also restores the content exposed by a disappearing bar.
        return result(best, best)
    }
}
