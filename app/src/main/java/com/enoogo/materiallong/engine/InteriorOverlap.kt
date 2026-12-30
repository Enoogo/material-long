package com.enoogo.materiallong.engine

import com.enoogo.materiallong.engine.model.PixelSlice
import kotlin.math.abs

/**
 * A toolbar can shrink or change colour at both ends in the very same frame.
 * Recover the common document independently of either screen edge. This runs
 * only when the ordinary moving band failed to validate a translation.
 */
internal class InteriorOverlap(
    private val analyzer: ManualFrameAnalyzer,
    private val changingFill: (PixelSlice, PixelSlice, MovingBandMatcher.Band) -> MovingBandMatcher.Band?
) {
    private var first = IntArray(0)
    private var second = IntArray(0)
    private var heads = IntArray(0)
    private var next = IntArray(0)
    private var votes = IntArray(0)
    // A repeated paragraph can give a reverse offset almost as many votes.
    // This hint alone is never sufficient to commit a translation.
    var forwardHint: Int? = null
        private set

    fun find(a: PixelSlice, b: PixelSlice): MovingBandMatcher.Band? {
        val h = a.height
        if (first.size != h) {
            first = IntArray(h)
            second = IntArray(h)
            heads = IntArray(Integer.highestOneBit(h) * 4)
            next = IntArray(h)
            votes = IntArray(2 * h)
        }
        heads.fill(-1)
        votes.fill(0)
        // A repeated line may itself be useful. Vote at every plausible
        // alignment, not just the position of the last occurrence.
        signatures(a, first)
        signatures(b, second)
        val mask = heads.lastIndex
        for (y in 1 until h) {
            val key = first[y]
            if (key == first[y - 1] || key == second[y]) continue
            val slot = (key xor (key ushr 16)) and mask
            next[y] = heads[slot]
            heads[slot] = y
        }
        for (y in 1 until h) {
            val key = second[y]
            if (key == second[y - 1] || key == first[y]) continue
            var old = heads[(key xor (key ushr 16)) and mask]
            var checked = 0
            // Bound work on ruled tables and long periodic textures.
            while (old >= 0 && checked++ < 12) {
                if (first[old] == key && first[old - 1] == second[y - 1]) votes[h + old - y]++
                old = next[old]
            }
        }
        var peak = 0
        var forward = 0
        var runnerUp = 0
        for (i in 1 until votes.size) {
            if (i > h && votes[i] > votes[forward]) forward = i
            if (votes[i] > votes[peak]) {
                runnerUp = votes[peak]
                peak = i
            } else runnerUp = maxOf(runnerUp, votes[i])
        }
        forwardHint = (forward - h).takeIf {
            votes[forward] >= maxOf(10, h / 100) && votes[forward] * 5 >= votes[peak] * 4
        }
        // Include backwards candidates in the competition, but never use
        // one to append new rows. Keep the anchor if the direction is unclear.
        val shift = peak - h
        if (shift <= 0 || votes[peak] < maxOf(10, h / 100) ||
            votes[peak] < runnerUp + maxOf(4, runnerUp / 8)) return null

        // Find distributed evidence in the overlap. Only trim its outer edges.
        // Never skip a mismatching section heading in the middle of a page.
        var start = -1
        var end = -1
        var count = 0
        for (y in shift + 1 until h) {
            if (first[y] == first[y - 1] || first[y] == second[y]) continue
            if (first[y] != second[y - shift] || first[y - 1] != second[y - shift - 1]) continue
            if (start < 0) start = y - 1
            end = y + 1
            count++
        }
        val shared = end - start
        if (count < 10 || shared < maxOf(28, h / 12)) return null

        // The broad bounds keep the seam inside the verified document even
        // when header and footer heights differ. Check the original colours,
        // including flat fills that would not count as text features.
        var compared = 0
        var wrong = 0
        val margin = a.width / 16
        val step = maxOf(1, a.width / 48)
        for (y in start until end) {
            for (x in margin until a.width - margin step step) {
                val old = a.getPixel(x, y)
                val fresh = b.getPixel(x, y - shift)
                compared++
                if (abs((old and 255) - (fresh and 255)) > 8 ||
                    abs((old shr 8 and 255) - (fresh shr 8 and 255)) > 8 ||
                    abs((old shr 16 and 255) - (fresh shr 16 and 255)) > 8) wrong++
            }
        }
        val band = MovingBandMatcher.Band(start - shift, end, shift, wrong.toFloat() / compared, true)
        if (wrong > compared / 40 ||
            !analyzer.consistentStableFeatures(a, b, start - shift, end, shift, useMask = false)) {
            // A small final movement may expose only a few rows while a
            // changing panel dominates the difference between both screens.
            return changingFill(a, b, band)
        }
        return band
    }

    private fun signatures(frame: PixelSlice, dest: IntArray) {
        val inset = frame.width / 18
        val step = maxOf(1, frame.width / 128)
        for (y in dest.indices) {
            var value = 1
            for (x in inset until frame.width - inset step step) {
                value = value * 31 + frame.getPixel(x, y)
            }
            dest[y] = value
        }
    }
}
