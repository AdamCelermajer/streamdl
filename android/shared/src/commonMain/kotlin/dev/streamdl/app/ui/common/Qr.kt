package dev.streamdl.app.ui.common

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max

// After Qr.java of github.com/Noamcelermajer/iptv-android, Copyright (c) 2026 Noamcelermajer, MIT License.

/**
 * A QR code for an address: bytes, error correction L, versions 1 to 5 (up to 106 bytes), always mask 0. Those versions
 * have one block, so nothing is interleaved. It is made here and not fetched: an address can hold a secret.
 */
internal object Qr {
    /** Code words for data and for error correction, by version. */
    private val DATA = intArrayOf(19, 34, 55, 80, 108)
    private val ECC = intArrayOf(7, 10, 15, 20, 26)

    /** Rows of modules, true where it is dark; null when [text] is too long. */
    fun encode(text: String): Array<BooleanArray>? {
        val bytes = text.encodeToByteArray()
        val at = DATA.indexOfFirst { bytes.size + 2 <= it }
        if (at < 0) return null
        val words = words(bytes, DATA[at])
        val all = words + remainder(words, divisor(ECC[at]))
        val grid = Grid(17 + 4 * (at + 1))
        grid.patterns(aligned = at > 0)
        grid.fill(all)
        return grid.dark
    }

    /** What it is and how long, the bytes, then the end and what fills up the rest. */
    private fun words(bytes: ByteArray, size: Int): IntArray {
        val out = IntArray(size)
        var bit = 0
        fun put(value: Int, count: Int) {
            for (i in count - 1 downTo 0) {
                if (value shr i and 1 != 0) out[bit shr 3] = out[bit shr 3] or (0x80 shr (bit and 7))
                bit++
            }
        }
        put(0x4, 4)
        put(bytes.size, 8)
        bytes.forEach { put(it.toInt() and 0xFF, 8) }
        put(0, minOf(4, size * 8 - bit))
        bit = (bit + 7) / 8 * 8
        var pad = 0xEC
        while (bit < size * 8) {
            put(pad, 8)
            pad = pad xor 0xEC xor 0x11
        }
        return out
    }

    private class Grid(val size: Int) {
        val dark = Array(size) { BooleanArray(size) }
        private val fixed = Array(size) { BooleanArray(size) }

        private fun set(x: Int, y: Int, on: Boolean) {
            if (x !in 0 until size || y !in 0 until size) return
            dark[y][x] = on
            fixed[y][x] = true
        }

        fun patterns(aligned: Boolean) {
            for (i in 0 until size) {
                set(6, i, i % 2 == 0)
                set(i, 6, i % 2 == 0)
            }
            for ((cx, cy) in listOf(3 to 3, size - 4 to 3, 3 to size - 4)) {
                for (dy in -4..4) for (dx in -4..4) max(abs(dx), abs(dy)).let { set(cx + dx, cy + dy, it != 2 && it != 4) }
            }
            if (aligned) for (dy in -2..2) for (dx in -2..2) set(size - 7 + dx, size - 7 + dy, max(abs(dx), abs(dy)) != 1)
            format()
        }

        /** Level L and mask 0, in both places. */
        private fun format() {
            val data = 1 shl 3
            var rest = data
            repeat(10) { rest = (rest shl 1) xor ((rest shr 9) * 0x537) }
            val bits = (data shl 10 or rest) xor 0x5412
            fun bit(i: Int) = bits shr i and 1 != 0
            for (i in 0..5) set(8, i, bit(i))
            set(8, 7, bit(6))
            set(8, 8, bit(7))
            set(7, 8, bit(8))
            for (i in 9..14) set(14 - i, 8, bit(i))
            for (i in 0..7) set(size - 1 - i, 8, bit(i))
            for (i in 8..14) set(8, size - 15 + i, bit(i))
            set(8, size - 8, true)
        }

        /** Up and down in pairs of columns from the right, around what is there. */
        fun fill(words: IntArray) {
            var i = 0
            var right = size - 1
            while (right >= 1) {
                if (right == 6) right = 5
                for (step in 0 until size) for (x in intArrayOf(right, right - 1)) {
                    val y = if (right + 1 and 2 == 0) size - 1 - step else step
                    if (fixed[y][x]) continue
                    val on = i < words.size * 8 && (words[i shr 3] shr (7 - (i and 7)) and 1) != 0
                    i++
                    dark[y][x] = on xor ((x + y) % 2 == 0)
                }
                right -= 2
            }
        }
    }

    private fun times(x: Int, y: Int): Int {
        var z = 0
        for (i in 7 downTo 0) {
            z = (z shl 1) xor ((z shr 7) * 0x11D)
            z = z xor ((y shr i and 1) * x)
        }
        return z
    }

    private fun divisor(degree: Int): IntArray {
        val result = IntArray(degree)
        result[degree - 1] = 1
        var root = 1
        repeat(degree) {
            for (j in 0 until degree) {
                result[j] = times(result[j], root)
                if (j + 1 < degree) result[j] = result[j] xor result[j + 1]
            }
            root = times(root, 2)
        }
        return result
    }

    private fun remainder(data: IntArray, divisor: IntArray): IntArray {
        val result = IntArray(divisor.size)
        for (word in data) {
            val factor = word xor result[0]
            result.copyInto(result, 0, 1)
            result[result.size - 1] = 0
            for (i in result.indices) result[i] = result[i] xor times(divisor[i], factor)
        }
        return result
    }
}

/** [text] for the camera of a phone: dark on white, with the free edge that cameras need. Nothing when it is too long. */
@Composable
fun QrCode(text: String, spoken: String, modifier: Modifier = Modifier) {
    val grid = remember(text) { Qr.encode(text) } ?: return
    Canvas(modifier.semantics { contentDescription = spoken; role = Role.Image }) {
        val across = grid.size + 2 * EDGE
        // Whole pixels: the edges stay sharp.
        val cell = floor(minOf(size.width, size.height) / across)
        if (cell < 1f) return@Canvas
        val side = cell * across
        val from = Offset(floor((size.width - side) / 2), floor((size.height - side) / 2))
        if (!onTv) drawRoundRect(Color.White, from, Size(side, side), CornerRadius(10.dp.toPx()))
        grid.forEachIndexed { y, row ->
            row.forEachIndexed { x, dark -> if (dark) drawRect(Color.Black, Offset(from.x + (x + EDGE) * cell, from.y + (y + EDGE) * cell), Size(cell, cell)) }
        }
    }
}

private const val EDGE = 4
