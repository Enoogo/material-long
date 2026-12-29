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
    private var rows = IntArray(0)
    var lastShift: Int = 0
        private set
    private val interior = InteriorOverlap(analyzer)

    fun find(a: PixelSlice, b: PixelSlice): MovingBandMatcher.Band? {
        val h = a.height
        lastShift = 0
        if (a.width != b.width || h != b.height || h < 48 || a == b) return null
        // Try full-width rows first. A blinking cursor or
        // animating edge can change every row, so also try independent lanes.
        val hint = signedShift(a, b, 1) ?: signedShift(a, b, 4)
        lastShift = hint ?: 0
        if (hint == null || hint > 0) verify(a, b, hint)?.let { return it }
        return interior.find(a, b)?.also { lastShift = it.delta }
    }

    fun verify(a: PixelSlice, b: PixelSlice, hint: Int?): MovingBandMatcher.Band? {
        val limit = if (hint == null) a.height * 4 / 5 else a.height - maxOf(24, a.height / 12)
        val match = MovingBandMatcher.find(a, b, limit, null, candidate = hint) ?: return null
        if (!analyzer.consistentStableFeatures(a, b, match.top, match.bottom, match.delta, useMask = false))
            return null
        return match
    }

    private fun signedShift(a: PixelSlice, b: PixelSlice, lanes: Int): Int? {
        val h = a.height
        val size = Integer.highestOneBit(h) * 4
        if (slots.size != size) {
            slots = IntArray(size)
            keys = IntArray(size)
            votes = IntArray(size)
        }
        votes.fill(0)
        if (rows.size != h) rows = IntArray(h)
        val step = maxOf(1, a.width / 80)
        val margin = a.width / 24
        val width = a.width - 2 * margin
        fun index(frame: PixelSlice, lookup: Boolean, left: Int, right: Int) {
            for (y in 0 until h) {
                var key = 1
                for (x in left until right step step) {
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
        var peak = 0
        for (lane in 0 until lanes) {
            slots.fill(0)
            rows.fill(0)
            val left = margin + width * lane / lanes
            val right = margin + width * (lane + 1) / lanes
            index(a, false, left, right)
            index(b, true, left, right)
            for (y in rows.indices) {
                val next = rows[y] - 1
                if (next < 0 || next == y) continue
                val bin = h + y - next
                if (++votes[bin] > votes[peak]) peak = bin
            }
        }
        val required = if (lanes == 1) 6 else 16
        if (votes[peak] < required) return null
        for (i in 1 until 2 * h) {
            if (i != peak && votes[i] * 2 >= votes[peak]) return null
        }
        return peak - h
    }
}
