package com.udemytv.app

import android.graphics.Bitmap
import android.graphics.Color

/**
 * Dependency-free QR Code generator (Byte mode, Error Correction Level L, Versions 1..6,
 * up to 134 UTF-8 bytes) for rendering crisp TV pairing QR codes.
 */
object QrCodeGenerator {

    private data class VersionSpec(
        val version: Int,
        val size: Int,
        val totalDataBytes: Int,
        val ecPerBlock: Int,
        val blocks: Int,
        val alignPos: Int
    )

    private val SPECS = listOf(
        VersionSpec(1, 21, 19, 7, 1, 0),
        VersionSpec(2, 25, 34, 10, 1, 18),
        VersionSpec(3, 29, 55, 15, 1, 22),
        VersionSpec(4, 33, 80, 20, 1, 26),
        VersionSpec(5, 37, 108, 26, 1, 30),
        VersionSpec(6, 41, 136, 18, 2, 34)
    )

    private val GF_EXP = IntArray(512)
    private val GF_LOG = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            GF_EXP[i] = x
            GF_LOG[x] = i
            x = x shl 1
            if (x and 0x100 != 0) {
                x = x xor 0x11D
            }
        }
        for (i in 255 until 512) {
            GF_EXP[i] = GF_EXP[i - 255]
        }
    }

    fun encodeToBitmap(text: String, pixelSize: Int = 360): Bitmap {
        val matrix = encode(text)
        val quiet = 2
        val modules = matrix.size + quiet * 2
        val scale = (pixelSize / modules).coerceAtLeast(4)
        val bmpSize = modules * scale
        val pixels = IntArray(bmpSize * bmpSize) { Color.WHITE }

        for (y in matrix.indices) {
            for (x in matrix.indices) {
                if (!matrix[y][x]) continue
                val startX = (x + quiet) * scale
                val startY = (y + quiet) * scale
                for (dy in 0 until scale) {
                    val rowOffset = (startY + dy) * bmpSize + startX
                    for (dx in 0 until scale) {
                        pixels[rowOffset + dx] = Color.BLACK
                    }
                }
            }
        }
        return Bitmap.createBitmap(pixels, bmpSize, bmpSize, Bitmap.Config.ARGB_8888)
    }

    fun encode(text: String): Array<BooleanArray> {
        val payload = text.toByteArray(Charsets.UTF_8)
        val spec = SPECS.firstOrNull { payload.size + 2 <= it.totalDataBytes }
            ?: throw IllegalArgumentException("Payload too long for QR V1..V6: ${payload.size} bytes")

        val dataBytes = buildDataCodewords(payload, spec.totalDataBytes)
        val codewords = interleaveWithEc(dataBytes, spec)

        val size = spec.size
        val modules = Array(size) { BooleanArray(size) }
        val isFunction = Array(size) { BooleanArray(size) }

        placeFinder(modules, isFunction, 0, 0)
        placeFinder(modules, isFunction, size - 7, 0)
        placeFinder(modules, isFunction, 0, size - 7)
        if (spec.alignPos > 0) {
            placeAlignment(modules, isFunction, spec.alignPos, spec.alignPos)
        }
        placeTiming(modules, isFunction, size)
        // Dark module
        modules[size - 8][8] = true
        isFunction[size - 8][8] = true
        reserveFormatAreas(isFunction, size)

        placeDataBits(modules, isFunction, codewords, size)

        var bestMask = 0
        var bestPenalty = Int.MAX_VALUE
        for (mask in 0 until 8) {
            val candidate = applyMaskCopy(modules, isFunction, mask, size)
            placeFormatBits(candidate, mask, size)
            val penalty = computePenalty(candidate, size)
            if (penalty < bestPenalty) {
                bestPenalty = penalty
                bestMask = mask
            }
        }

        val finalMatrix = applyMaskCopy(modules, isFunction, bestMask, size)
        placeFormatBits(finalMatrix, bestMask, size)
        return finalMatrix
    }

    private fun buildDataCodewords(payload: ByteArray, totalDataBytes: Int): IntArray {
        val bits = ArrayList<Int>(totalDataBytes * 8)
        fun appendBits(value: Int, count: Int) {
            for (i in count - 1 downTo 0) {
                bits.add((value ushr i) and 1)
            }
        }
        // Byte mode = 0100, length = 8 bits
        appendBits(0b0100, 4)
        appendBits(payload.size, 8)
        for (b in payload) {
            appendBits(b.toInt() and 0xFF, 8)
        }
        val maxBits = totalDataBytes * 8
        val terminator = (maxBits - bits.size).coerceAtMost(4)
        appendBits(0, terminator)
        while (bits.size % 8 != 0) bits.add(0)

        val out = IntArray(totalDataBytes)
        var idx = 0
        var bitPos = 0
        while (bitPos < bits.size && idx < totalDataBytes) {
            var byteVal = 0
            for (b in 0 until 8) {
                byteVal = (byteVal shl 1) or bits[bitPos++]
            }
            out[idx++] = byteVal
        }
        var padIndex = 0
        while (idx < totalDataBytes) {
            out[idx++] = if (padIndex % 2 == 0) 0xEC else 0x11
            padIndex++
        }
        return out
    }

    private fun interleaveWithEc(data: IntArray, spec: VersionSpec): IntArray {
        val blockLen = spec.totalDataBytes / spec.blocks
        val dataBlocks = Array(spec.blocks) { b ->
            data.copyOfRange(b * blockLen, (b + 1) * blockLen)
        }
        val gen = rsGenerator(spec.ecPerBlock)
        val ecBlocks = Array(spec.blocks) { b ->
            rsRemainder(dataBlocks[b], gen, spec.ecPerBlock)
        }
        val result = IntArray(spec.totalDataBytes + spec.blocks * spec.ecPerBlock)
        var pos = 0
        for (i in 0 until blockLen) {
            for (b in 0 until spec.blocks) {
                result[pos++] = dataBlocks[b][i]
            }
        }
        for (i in 0 until spec.ecPerBlock) {
            for (b in 0 until spec.blocks) {
                result[pos++] = ecBlocks[b][i]
            }
        }
        return result
    }

    private fun rsGenerator(degree: Int): IntArray {
        var poly = intArrayOf(1)
        for (i in 0 until degree) {
            val next = IntArray(poly.size + 1)
            val factor = GF_EXP[i]
            for (j in poly.indices) {
                next[j] = next[j] xor poly[j]
                next[j + 1] = next[j + 1] xor gfMul(poly[j], factor)
            }
            poly = next
        }
        return poly
    }

    private fun rsRemainder(data: IntArray, gen: IntArray, ecLen: Int): IntArray {
        val rem = IntArray(ecLen)
        for (b in data) {
            val factor = b xor rem[0]
            System.arraycopy(rem, 1, rem, 0, ecLen - 1)
            rem[ecLen - 1] = 0
            for (i in 0 until ecLen) {
                rem[i] = rem[i] xor gfMul(gen[i + 1], factor)
            }
        }
        return rem
    }

    private fun gfMul(a: Int, b: Int): Int {
        if (a == 0 || b == 0) return 0
        return GF_EXP[GF_LOG[a] + GF_LOG[b]]
    }

    private fun placeFinder(m: Array<BooleanArray>, f: Array<BooleanArray>, x0: Int, y0: Int) {
        for (dy in -1..7) {
            for (dx in -1..7) {
                val x = x0 + dx
                val y = y0 + dy
                if (x !in m.indices || y !in m.indices) continue
                val dark = dx in 0..6 && dy in 0..6 &&
                    (dx == 0 || dx == 6 || dy == 0 || dy == 6 || (dx in 2..4 && dy in 2..4))
                m[y][x] = dark
                f[y][x] = true
            }
        }
    }

    private fun placeAlignment(m: Array<BooleanArray>, f: Array<BooleanArray>, cx: Int, cy: Int) {
        for (dy in -2..2) {
            for (dx in -2..2) {
                val dark = kotlin.math.max(kotlin.math.abs(dx), kotlin.math.abs(dy)) != 1
                m[cy + dy][cx + dx] = dark
                f[cy + dy][cx + dx] = true
            }
        }
    }

    private fun placeTiming(m: Array<BooleanArray>, f: Array<BooleanArray>, size: Int) {
        for (i in 8 until size - 8) {
            val dark = i % 2 == 0
            if (!f[6][i]) {
                m[6][i] = dark
                f[6][i] = true
            }
            if (!f[i][6]) {
                m[i][6] = dark
                f[i][6] = true
            }
        }
    }

    private fun reserveFormatAreas(f: Array<BooleanArray>, size: Int) {
        for (i in 0..8) {
            if (i != 6) {
                f[8][i] = true
                f[i][8] = true
            }
        }
        for (i in size - 8 until size) {
            f[8][i] = true
            f[i][8] = true
        }
    }

    private fun placeDataBits(
        m: Array<BooleanArray>,
        f: Array<BooleanArray>,
        codewords: IntArray,
        size: Int
    ) {
        var bitIdx = 0
        val totalBits = codewords.size * 8
        var up = true
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right--
            for (step in 0 until size) {
                val y = if (up) size - 1 - step else step
                for (dx in 0..1) {
                    val x = right - dx
                    if (!f[y][x] && bitIdx < totalBits) {
                        val cw = codewords[bitIdx ushr 3]
                        val bit = (cw ushr (7 - (bitIdx and 7))) and 1
                        m[y][x] = bit == 1
                        bitIdx++
                    }
                }
            }
            up = !up
            right -= 2
        }
    }

    private fun applyMaskCopy(
        m: Array<BooleanArray>,
        f: Array<BooleanArray>,
        mask: Int,
        size: Int
    ): Array<BooleanArray> {
        return Array(size) { y ->
            BooleanArray(size) { x ->
                if (f[y][x]) {
                    m[y][x]
                } else {
                    val invert = when (mask) {
                        0 -> (x + y) % 2 == 0
                        1 -> y % 2 == 0
                        2 -> x % 3 == 0
                        3 -> (x + y) % 3 == 0
                        4 -> ((y / 2) + (x / 3)) % 2 == 0
                        5 -> (x * y) % 2 + (x * y) % 3 == 0
                        6 -> ((x * y) % 2 + (x * y) % 3) % 2 == 0
                        else -> ((x + y) % 2 + (x * y) % 3) % 2 == 0
                    }
                    m[y][x] xor invert
                }
            }
        }
    }

    private fun placeFormatBits(m: Array<BooleanArray>, mask: Int, size: Int) {
        // EC Level L = 01
        val data = (0b01 shl 3) or mask
        var rem = data shl 10
        for (i in 4 downTo 0) {
            if ((rem ushr (i + 10)) and 1 != 0) {
                rem = rem xor (0x537 shl i)
            }
        }
        val bits = ((data shl 10) or rem) xor 0x5412

        for (i in 0..5) m[8][i] = ((bits ushr i) and 1) == 1
        m[8][7] = ((bits ushr 6) and 1) == 1
        m[8][8] = ((bits ushr 7) and 1) == 1
        m[7][8] = ((bits ushr 8) and 1) == 1
        for (i in 9..14) m[14 - i][8] = ((bits ushr i) and 1) == 1

        for (i in 0..7) m[size - 1 - i][8] = ((bits ushr i) and 1) == 1
        for (i in 8..14) m[8][size - 15 + i] = ((bits ushr i) and 1) == 1
    }

    private fun computePenalty(m: Array<BooleanArray>, size: Int): Int {
        var penalty = 0
        // Row and column runs
        for (i in 0 until size) {
            var runRow = 1
            var runCol = 1
            for (j in 1 until size) {
                if (m[i][j] == m[i][j - 1]) {
                    runRow++
                    if (runRow == 5) penalty += 3 else if (runRow > 5) penalty += 1
                } else {
                    runRow = 1
                }
                if (m[j][i] == m[j - 1][i]) {
                    runCol++
                    if (runCol == 5) penalty += 3 else if (runCol > 5) penalty += 1
                } else {
                    runCol = 1
                }
            }
        }
        // 2x2 blocks
        for (y in 0 until size - 1) {
            for (x in 0 until size - 1) {
                val c = m[y][x]
                if (c == m[y][x + 1] && c == m[y + 1][x] && c == m[y + 1][x + 1]) {
                    penalty += 3
                }
            }
        }
        // Dark ratio
        var dark = 0
        for (y in 0 until size) {
            for (x in 0 until size) {
                if (m[y][x]) dark++
            }
        }
        val pct = (dark * 100) / (size * size)
        penalty += (kotlin.math.abs(pct - 50) / 5) * 10
        return penalty
    }
}
