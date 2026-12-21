package app.libreuno.patches.backend

import app.morphe.patcher.patch.PatchException

/**
 * The #US (user string) heap of a .NET assembly, ECMA-335 II.24.2.4.
 * The app's backend URL lives there; patches rewrite heap entries in place and re-point
 * `ldstr` tokens, so no other metadata moves.
 */
internal class UserStrings(private val data: ByteArray) {
    /** One string: [offset] in the heap (what `ldstr` refers to), total [size] in bytes, [text]. */
    data class Entry(val offset: Int, val size: Int, val text: String)

    /** File offset of the heap. */
    val start: Int
    val entries = mutableListOf<Entry>()

    init {
        val root = indexOf(data, "BSJB".toByteArray())
        if (root < 0) throw PatchException("Not a .NET assembly")
        var p = root + 16 + u32(root + 12)
        val streams = u16(p + 2)
        p += 4
        var heapStart = -1
        var heapSize = 0
        repeat(streams) {
            val offset = u32(p)
            val size = u32(p + 4)
            var end = p + 8
            while (data[end] != 0.toByte()) end++
            val name = String(data, p + 8, end - p - 8, Charsets.US_ASCII)
            p = (end + 4) and 3.inv()
            if (name == "#US") {
                heapStart = root + offset
                heapSize = size
            }
        }
        if (heapStart < 0) throw PatchException("No #US heap")
        start = heapStart

        var i = 1
        while (i < heapSize) {
            val at = i
            val b = byte(start + i)
            val length: Int
            when {
                b and 0x80 == 0 -> { length = b; i += 1 }
                b and 0xC0 == 0x80 -> { length = ((b and 0x3F) shl 8) or byte(start + i + 1); i += 2 }
                else -> {
                    length = ((b and 0x1F) shl 24) or (byte(start + i + 1) shl 16) or
                        (byte(start + i + 2) shl 8) or byte(start + i + 3)
                    i += 4
                }
            }
            val text = if (length > 0) String(data, start + i, length - 1, Charsets.UTF_16LE) else ""
            i += length
            entries += Entry(at, i - at, text)
        }
    }

    fun find(description: String, predicate: (String) -> Boolean): Entry {
        val hits = entries.filter { predicate(it.text) }
        if (hits.size != 1) throw PatchException("Expected one string $description, found ${hits.size}: unknown app build")
        return hits[0]
    }

    fun exactly(text: String) = find("\"$text\"") { it == text }

    private fun byte(at: Int) = data[at].toInt() and 0xFF
    private fun u16(at: Int) = byte(at) or (byte(at + 1) shl 8)
    private fun u32(at: Int) = u16(at) or (u16(at + 2) shl 16)

    companion object {
        /** A #US blob: compressed length, UTF-16LE text, then the "special characters" flag byte. */
        fun encode(s: String): ByteArray {
            val raw = s.toByteArray(Charsets.UTF_16LE)
            val special = s.any { c ->
                c.code > 0x7E || c.code in 0x01..0x08 || c.code in 0x0E..0x1F || c == '\'' || c == '-'
            }
            val n = raw.size + 1
            val prefix = if (n < 0x80) byteArrayOf(n.toByte())
            else byteArrayOf((0x80 or (n shr 8)).toByte(), (n and 0xFF).toByte())
            return prefix + raw + byteArrayOf(if (special) 1 else 0)
        }

        /** IL `ldstr` of the #US string at [offset]. */
        fun ldstr(offset: Int): ByteArray {
            val token = 0x70000000 or offset
            return byteArrayOf(0x72, token.toByte(), (token shr 8).toByte(), (token shr 16).toByte(), (token shr 24).toByte())
        }

        fun indexOf(data: ByteArray, needle: ByteArray, from: Int = 0): Int {
            outer@ for (i in from..data.size - needle.size) {
                for (j in needle.indices) if (data[i + j] != needle[j]) continue@outer
                return i
            }
            return -1
        }

        /** Positions where [pattern] matches; a null element matches any byte. */
        fun matches(data: ByteArray, pattern: List<Byte?>): List<Int> =
            (0..data.size - pattern.size).filter { i ->
                pattern.indices.all { j -> pattern[j] == null || pattern[j] == data[i + j] }
            }

        /** Replaces the only occurrence of [old] with [new], which has the same length. */
        fun replaceOnce(data: ByteArray, old: ByteArray, new: ByteArray) {
            val at = indexOf(data, old)
            if (at < 0 || indexOf(data, old, at + 1) >= 0) throw PatchException("IL pattern not unique: unknown app build")
            new.copyInto(data, at)
        }
    }
}
