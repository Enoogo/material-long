package com.enoogo.materiallong.engine

import com.enoogo.materiallong.engine.model.PixelSlice

/**
 * Index distinct rows on both sides of a live frame pair. Only rows occurring
 * once in each image vote. Thus identical paragraphs don't outvote their line
 * numbers, and a backwards drag can't look like a longer forward displacement.
 * A vote is only a search hint. Validate the actual pixels before committing.
 */
internal class ContinuousMatcher(private val analyzer: ManualFrameAnalyzer) {
    private var slots = IntArray(0)
    private var keys = IntArray(0)
    private var votes = IntArray(0)

    fun find(a: PixelSlice, b: PixelSlice): MovingBandMatcher.Band? {
        val h = a.height
        if (a.width != b.width || h != b.height || h < 48 || a == b) return null
        val limit = h * 4 / 5
        val hint = signedShift(a, b)
        if (hint != null && hint !in 1..limit) return null
        val match = MovingBandMatcher.find(a, b, limit, null, candidate = hint) ?: return null
        if (!analyzer.consistentStableFeatures(a, b, match.top, match.bottom, match.delta, useMask = false))
            return null
        return match
    }

    private fun signedShift(a: PixelSlice, b: PixelSlice): Int? {
        val h = a.height
        val size = Integer.highestOneBit(h) * 4
        if (slots.size != size) {
            slots = IntArray(size)
            keys = IntArray(size)
            votes = IntArray(size)
        }
        votes.fill(0)
        slots.fill(0)
        val rows = IntArray(h)
        fun index(frame: PixelSlice, lookup: Boolean) {
            val step = maxOf(1, frame.width / 80)
            val margin = frame.width / 24
            for (y in 0 until h) {
                var key = 1
                for (x in margin until frame.width - margin step step) {
                    key = key * 31 + frame.getPixel(x, y)
                }
                var slot = (key xor (key ushr 16)) and (size - 1)
                while (slots[slot] != 0 && keys[slot] != key) slot = (slot + 1) and (size - 1)
                if (lookup) {
                    val prev = slots[slot] - 1
                    if (prev >= 0) rows[prev] = if (rows[prev] == 0) y + 1 else -1
                } else {
                    keys[slot] = key
                    slots[slot] = if (slots[slot] == 0) y + 1 else -1
                }
            }
        }
        index(a, false)
        index(b, true)
        var peak = 0
        for (y in rows.indices) {
            val next = rows[y] - 1
            if (next < 0 || next == y) continue
            val bin = h + y - next
            if (++votes[bin] > votes[peak]) peak = bin
        }
        if (votes[peak] < 6) return null
        for (i in 1 until 2 * h) {
            if (i != peak && votes[i] * 2 >= votes[peak]) return null
        }
        return peak - h
    }
}
