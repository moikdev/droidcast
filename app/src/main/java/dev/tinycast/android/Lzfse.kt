package dev.tinycast.android

/**
 * Decodes one complete LZFSE stream into a buffer of known size.
 *
 * Android has no LZFSE decoder. This follows Apple's reference decoder (github.com/lzfse/lzfse,
 * Copyright (c) 2015-2016 Apple Inc., BSD 3-Clause, bundled as LZFSE-LICENSE) for the blocks Apple's
 * encoder writes: raw, LZVN and LZFSE v2.
 */
internal object Lzfse {
    private const val RAW = 0x2d787662
    private const val LZVN = 0x6e787662
    private const val V1 = 0x31787662
    private const val V2 = 0x32787662
    private const val END = 0x24787662
    private const val MAX_LITERALS = 40_000
    private const val MAX_MATCHES = 10_000

    private val lengthBits = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2, 3, 5, 8)
    private val matchBits = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 3, 5, 8, 11)
    private val distanceBits = IntArray(64) { it / 4 }
    // Each symbol starts where the previous one's range ends.
    private val lengthBase = bases(lengthBits)
    private val matchBase = bases(matchBits)
    private val distanceBase = bases(distanceBits)
    private fun bases(bits: IntArray): IntArray {
        var next = 0
        return IntArray(bits.size) { symbol -> next.also { next += 1 shl bits[symbol] } }
    }

    fun decode(source: ByteArray, size: Int): ByteArray = try {
        Decoder(source, ByteArray(size)).run()
    } catch (_: IndexOutOfBoundsException) {
        // Every read and write goes through a checked array, so a corrupt offset lands here.
        damaged()
    }

    private class Decoder(private val src: ByteArray, private val dst: ByteArray) {
        private var at = 0
        private var out = 0

        private fun u8(index: Int) = src[index].toInt() and 0xff
        private fun u16(index: Int) = u8(index) or (u8(index + 1) shl 8)
        private fun int32(index: Int) = u16(index) or (u16(index + 2) shl 16)
        private fun long64(index: Int) = (int32(index).toLong() and 0xffffffffL) or (int32(index + 4).toLong() shl 32)

        fun run(): ByteArray {
            while (true) when (int32(at).also { if (Thread.currentThread().isInterrupted) throw InterruptedException() }) {
                END -> {
                    if (out != dst.size || at + 4 != src.size) damaged()
                    return dst
                }
                RAW -> {
                    val count = int32(at + 4)
                    at += 8
                    if (count < 0) damaged()
                    literal(at, count)
                    at += count
                }
                LZVN -> lzvn()
                V2 -> v2()
                V1 -> throw ImportFailure(KeptText(R.string.backup_this_file_uses_an_lzfse_variant_droidcast))
                else -> damaged()
            }
        }

        private fun literal(from: Int, count: Int) {
            System.arraycopy(src, from, dst, out, count)
            out += count
        }

        private fun match(count: Int, distance: Int) {
            if (distance <= 0 || distance > out || count > dst.size - out) damaged()
            // Byte by byte: a match may overlap the bytes it is producing.
            repeat(count) { dst[out] = dst[out - distance]; out++ }
        }

        private fun lzvn() {
            val end = out + int32(at + 4)
            val sourceEnd = at + 12 + int32(at + 8)
            at += 12
            var distance = 0
            while (true) {
                val op = u8(at)
                var length = op shr 6
                var match = (op shr 3 and 7) + 3
                when {
                    op == 0x06 -> {
                        at += 8
                        if (at != sourceEnd || out != end) damaged()
                        return
                    }
                    op == 0x0e || op == 0x16 -> { at++; continue }
                    op >= 0xf0 -> { // match only, at the previous distance
                        length = 0
                        if (op == 0xf0) { match = u8(at + 1) + 16; at += 2 } else { match = op and 15; at++ }
                    }
                    op >= 0xe0 -> { // literal only
                        match = 0
                        if (op == 0xe0) { length = u8(at + 1) + 16; at += 2 } else { length = op and 15; at++ }
                    }
                    op in 0x70..0x7f || op in 0xd0..0xdf -> damaged()
                    op in 0xa0..0xbf -> {
                        val rest = u16(at + 1)
                        length = op shr 3 and 3
                        match = ((op and 7 shl 2) or (rest and 3)) + 3
                        distance = rest shr 2
                        at += 3
                    }
                    op and 7 == 7 -> { distance = u16(at + 1); at += 3 }
                    op and 7 == 6 -> { if (op < 0x40) damaged(); at++ }
                    else -> { distance = (op and 7 shl 8) or u8(at + 1); at += 2 }
                }
                literal(at, length)
                at += length
                if (match > 0) match(match, distance)
            }
        }

        private fun v2() {
            val end = out + int32(at + 4)
            val counts = long64(at + 8)
            val literalStates = long64(at + 16)
            val states = long64(at + 24)
            fun field(value: Long, offset: Int, bits: Int) = (value ushr offset and ((1L shl bits) - 1)).toInt()
            val literalCount = field(counts, 0, 20)
            val literalBytes = field(counts, 20, 20)
            val matchCount = field(counts, 40, 20)
            val payload = at + states.toInt()
            if (literalCount > MAX_LITERALS || literalCount % 4 != 0 || matchCount > MAX_MATCHES || payload < at + 32) damaged()

            val frequencies = frequencies(at + 32, payload)
            val lengths = Table(64, frequencies, 0, lengthBits, lengthBase)
            val matches = Table(64, frequencies, 20, matchBits, matchBase)
            val distances = Table(256, frequencies, 40, distanceBits, distanceBase)
            val literalTable = Table(1024, frequencies, 104, IntArray(256), IntArray(256) { it })

            val literalEnd = payload + literalBytes
            val bits = Bits(literalEnd, field(counts, 60, 3) - 7)
            val state = IntArray(4) { field(literalStates, it * 10, 10) }
            val literals = ByteArray(literalCount)
            for (index in literals.indices) {
                if (index and 3 == 0) bits.fill()
                literals[index] = literalTable.next(state, index and 3, bits).toByte()
            }

            at = literalEnd + field(literalStates, 40, 20)
            val lmd = Bits(at, field(literalStates, 60, 3) - 7)
            val lmdState = intArrayOf(field(states, 32, 10), field(states, 42, 10), field(states, 52, 10))
            var used = 0
            var distance = 0
            repeat(matchCount) {
                lmd.fill()
                val length = lengths.next(lmdState, 0, lmd)
                val match = matches.next(lmdState, 1, lmd)
                distances.next(lmdState, 2, lmd).let { if (it != 0) distance = it }
                System.arraycopy(literals, used, dst, out, length)
                used += length
                out += length
                match(match, distance)
            }
            if (out != end) damaged()
        }

        /** The 360 symbol counts, in a fixed variable-length code read from the lowest bit up. */
        private fun frequencies(from: Int, to: Int): IntArray {
            var next = from
            var held = 0L
            var count = 0
            val result = IntArray(360) {
                while (next < to && count <= 24) { held = held or (u8(next++).toLong() shl count); count += 8 }
                val low = (held and 31).toInt()
                val (bits, value) = when {
                    low and 3 == 0 -> 2 to 0
                    low and 3 == 2 -> 2 to 1
                    low and 7 == 1 -> 3 to 2
                    low and 7 == 5 -> 3 to 3
                    low and 7 == 3 -> 5 to 4 + (low shr 3)
                    low and 15 == 7 -> 8 to 8 + (held shr 4 and 15).toInt()
                    else -> 14 to 24 + (held shr 4 and 1023).toInt()
                }
                if (bits > count) damaged()
                held = held shr bits
                count -= bits
                value
            }
            if (count >= 8 || next != to) damaged()
            return result
        }

        /** A bit stream written forwards and read backwards from its end. */
        private inner class Bits(private var from: Int, padding: Int) {
            private var held = 0L
            private var count = 0

            init {
                val bytes = if (padding == 0) 7 else 8
                repeat(bytes) { held = held shl 8 or u8(--from).toLong() }
                count = bytes * 8 + padding
                if (count !in 56..63 || held ushr count != 0L) damaged()
            }

            fun fill() {
                while (count <= 55) { held = held shl 8 or u8(--from).toLong(); count += 8 }
            }

            fun take(bits: Int): Int {
                count -= bits
                if (count < 0) damaged()
                return (held ushr count).toInt().also { held = held and ((1L shl count) - 1) }
            }
        }

        /** A finite-state-entropy decoding table: each state yields a value and leads to the next. */
        private class Table(size: Int, frequencies: IntArray, offset: Int, private val extra: IntArray, private val base: IntArray) {
            private val symbols = IntArray(size) { -1 }
            private val shifts = IntArray(size)
            private val deltas = IntArray(size)

            init {
                var state = 0
                for (symbol in extra.indices) {
                    val frequency = frequencies[offset + symbol]
                    if (frequency == 0) continue
                    if (state + frequency > size) damaged()
                    val shift = Integer.numberOfLeadingZeros(frequency) - Integer.numberOfLeadingZeros(size)
                    val split = (2 * size shr shift) - frequency
                    for (index in 0 until frequency) {
                        symbols[state] = symbol
                        shifts[state] = if (index < split) shift else shift - 1
                        deltas[state] = if (index < split) (frequency + index shl shift) - size else index - split shl shift - 1
                        state++
                    }
                }
            }

            fun next(states: IntArray, slot: Int, bits: Bits): Int {
                val state = states[slot]
                val symbol = symbols[state]
                if (symbol < 0) damaged()
                states[slot] = deltas[state] + bits.take(shifts[state])
                return base[symbol] + bits.take(extra[symbol])
            }
        }
    }
}
