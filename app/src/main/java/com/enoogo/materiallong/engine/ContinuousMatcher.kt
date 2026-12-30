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
    private val interior = InteriorOverlap(analyzer, ::changingFill)
    private val local = LocalMotionMatcher()

    fun find(a: PixelSlice, b: PixelSlice): MovingBandMatcher.Band? {
        val h = a.height
        lastShift = 0
        if (a.width != b.width || h != b.height || h < 48 || a == b) return null
        // Try full-width rows first. A blinking cursor or
        // animating edge can change every row, so also try independent lanes.
        val hint = signedShift(a, b, 1) ?: signedShift(a, b, 4)
        lastShift = hint ?: 0
        if (hint != null && hint > 0) verify(a, b, hint)?.let { return it }
        if (hint == null) local.find(a, b, null)?.let { lastShift = it.delta; return it }
        if (hint == null) verify(a, b, null)?.let { lastShift = it.delta; return it }
        val recovered = interior.find(a, b) ?: hint?.let { local.find(a, b, it) }
        if (recovered != null) return recovered.also { lastShift = it.delta }
        // Repeated captions can vote for the previous section. Accept an
        // independent offset only if the entire remaining overlap is identical.
        if (hint == null) return null
        val alternative = interior.forwardHint?.takeUnless { it == hint }
        if (alternative == null && hint > 0) return null
        val band = MovingBandMatcher.find(a, b, h * 4 / 5, null, candidate = alternative)
            ?: if (alternative != null && hint < 0) MovingBandMatcher.find(a, b, h * 4 / 5, null) else null
        if (band == null) return null
        // A fast swipe over repeated rows can leave more votes for a shorter
        // backwards step. Require exact pixels (including the small labels)
        // and reject the forward match if the reverse alignment also holds.
        if (hint < 0 && !band.trimmedTail && band.bottom - band.top - band.delta >= h / 5 &&
            identicalOverlap(a, b, band) && verify(b, a, -hint) == null) {
            lastShift = band.delta
            return band
        }
        return changingFill(a, b, band)?.also { lastShift = it.delta }
    }

    private fun identicalOverlap(a: PixelSlice, b: PixelSlice, band: MovingBandMatcher.Band): Boolean {
        val margin = a.width / 24
        for (y in band.top + band.delta until band.bottom) {
            for (x in margin until a.width - margin) {
                if (a.getPixel(x, y) != b.getPixel(x, y - band.delta)) return false
            }
        }
        return true
    }

    // The short spring-back at the end of a list can be obscured by a
    // pinned button just like a forward scroll. Require the same signed
    // displacement in both directions before adjusting any uncommitted rows.
    fun verifyBounce(a: PixelSlice, b: PixelSlice, delta: Int): MovingBandMatcher.Band? =
        verify(a, b, delta) ?: interior.find(a, b)?.takeIf { it.delta == delta }
            ?: local.find(a, b, delta)?.takeIf { it.delta == delta }

    private fun verify(a: PixelSlice, b: PixelSlice, hint: Int?): MovingBandMatcher.Band? {
        val limit = if (hint == null) a.height * 4 / 5 else a.height - maxOf(24, a.height / 12)
        val match = MovingBandMatcher.find(a, b, limit, null, candidate = hint) ?: return null
        if (!analyzer.consistentStableFeatures(a, b, match.top, match.bottom, match.delta, useMask = false))
            return changingFill(a, b, match)
        return match
    }

    // A playing placeholder or progress panel can change colour between
    // reads. Require one flat rectangle of identical shape in both frames
    // and exact agreement elsewhere. Never cut through the changing patch.
    private fun changingFill(a: PixelSlice, b: PixelSlice, band: MovingBandMatcher.Band): MovingBandMatcher.Band? {
        val start = band.top + band.delta
        val end = band.bottom
        if (end - start < a.height / 4) return null
        val inset = a.width / 24
        val step = maxOf(1, a.width / 256)
        var left = -1
        var right = -1
        var top = -1
        var bottom = -1
        var old = 0
        var fresh = 0
        for (y in start until end) {
            var from = -1
            var to = -1
            for (x in inset until a.width - inset step step) {
                val p = a.getPixel(x, y)
                val q = b.getPixel(x, y - band.delta)
                if (p == q) continue
                if (top < 0) { top = y; old = p; fresh = q }
                if (old != p || fresh != q || (to >= 0 && x != to + step)) return null
                if (from < 0) from = x
                to = x
            }
            if (from < 0) continue
            if (y == top) { left = from; right = to }
            else if (left != from || right != to || y != bottom + 1) return null
            bottom = y
        }
        if (right - left !in a.width / 10..a.width * 2 / 3 || bottom - top < 12 ||
            bottom - top > (end - start) / 2) return null
        val seam = if (top - start > end - bottom) (start + top) / 2 else (bottom + end) / 2
        return band.copy(seam = seam)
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
