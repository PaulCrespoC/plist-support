package com.devstdio.plist.model

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.nio.ByteBuffer
import java.time.Instant

/** Reader and writer for the `bplist00` format. */
object BinaryPlistCodec {
    private val MAGIC = "bplist00".toByteArray(Charsets.US_ASCII)
    private const val APPLE_EPOCH_OFFSET = 978_307_200L
    private const val MAX_DEPTH = 512
    private const val MAX_NODES = 2_000_000
    private const val MIN_BYTE_BUDGET = 64L * 1024 * 1024
    private const val TRAILER_SIZE = 32

    fun isBinary(bytes: ByteArray): Boolean =
        bytes.size >= MAGIC.size + TRAILER_SIZE && MAGIC.indices.all { bytes[it] == MAGIC[it] }

    // ---------------------------------------------------------------- decode

    fun decode(bytes: ByteArray): PlistValue {
        if (!isBinary(bytes)) throw PlistFormatException("Not a binary plist")
        val t = bytes.size - TRAILER_SIZE
        val offsetSize = bytes[t + 6].toInt() and 0xFF
        val refSize = bytes[t + 7].toInt() and 0xFF
        val count = readUnsigned(bytes, t + 8, 8)
        val top = readUnsigned(bytes, t + 16, 8)
        val tableOffset = readUnsigned(bytes, t + 24, 8)
        if (offsetSize !in 1..8 || refSize !in 1..8) throw PlistFormatException("Corrupt trailer")
        if (count <= 0 || count > bytes.size) throw PlistFormatException("Corrupt object count")
        if (top >= count) throw PlistFormatException("Top object out of range")
        if (tableOffset < MAGIC.size || tableOffset > t || count * offsetSize > t - tableOffset) {
            throw PlistFormatException("Corrupt offset table")
        }
        return Reader(bytes, offsetSize, refSize, count.toInt(), tableOffset.toInt(), t).read(top.toInt(), 0)
    }

    private fun readUnsigned(b: ByteArray, pos: Int, size: Int): Long {
        if (pos < 0 || pos + size > b.size) throw PlistFormatException("Unexpected end of data")
        var v = 0L
        repeat(size) { v = (v shl 8) or (b[pos + it].toLong() and 0xFF) }
        return v
    }

    private class Reader(
        val b: ByteArray, val offsetSize: Int, val refSize: Int,
        val count: Int, val tableOffset: Int, val dataEnd: Int,
    ) {
        // Objects may be referenced many times, so a tiny file can describe an enormous tree. Cap the expansion.
        private var nodesLeft = MAX_NODES
        private var bytesLeft = maxOf(MIN_BYTE_BUDGET, b.size.toLong() * 8)

        private fun spend(bytes: Int) {
            if (--nodesLeft < 0) throw PlistFormatException("Property list expands to too many objects")
            bytesLeft -= bytes
            if (bytesLeft < 0) throw PlistFormatException("Property list expands to too much data")
        }

        fun offsetOf(index: Int): Int {
            if (index !in 0 until count) throw PlistFormatException("Object reference out of range")
            val off = readUnsigned(b, tableOffset + index * offsetSize, offsetSize)
            if (off < MAGIC.size || off >= dataEnd) throw PlistFormatException("Object offset out of range")
            return off.toInt()
        }

        fun read(index: Int, depth: Int): PlistValue {
            if (depth > MAX_DEPTH) throw PlistFormatException("Nesting too deep")
            spend(16)
            var p = offsetOf(index)
            val marker = b[p++].toInt() and 0xFF
            val hi = marker shr 4
            val lo = marker and 0x0F
            return when (hi) {
                0x0 -> when (lo) {
                    0x8 -> PlistBool(false)
                    0x9 -> PlistBool(true)
                    else -> throw PlistFormatException("Unsupported simple value 0x${marker.toString(16)}")
                }
                0x1 -> PlistInteger(readInt(p, lo))
                0x2 -> when (lo) {
                    2 -> PlistReal(ByteBuffer.wrap(b, need(p, 4), 4).float.toDouble())
                    3 -> PlistReal(ByteBuffer.wrap(b, need(p, 8), 8).double)
                    else -> throw PlistFormatException("Bad real size")
                }
                0x3 -> {
                    if (lo != 3) throw PlistFormatException("Bad date marker")
                    val d = ByteBuffer.wrap(b, need(p, 8), 8).double
                    val total = d + APPLE_EPOCH_OFFSET
                    if (total.isNaN() || Math.abs(total) > 1e12) throw PlistFormatException("Date out of range")
                    val sec = Math.floor(total).toLong()
                    PlistDate(Instant.ofEpochSecond(sec, ((total - sec) * 1e9).toLong()))
                }
                0x4 -> {
                    val (len, q) = length(lo, p)
                    spend(len)
                    PlistData(b.copyOfRange(need(q, len), q + len))
                }
                0x5 -> {
                    val (len, q) = length(lo, p)
                    spend(len)
                    PlistString(String(b, need(q, len), len, Charsets.US_ASCII))
                }
                0x6 -> {
                    val (len, q) = length(lo, p)
                    if (len > Int.MAX_VALUE / 2) throw PlistFormatException("String too long")
                    spend(len * 2)
                    PlistString(String(b, need(q, len * 2), len * 2, Charsets.UTF_16BE))
                }
                0x8 -> PlistUid(readUnsigned(b, need(p, lo + 1), lo + 1))
                0xA, 0xC -> {
                    val (len, q) = length(lo, p)
                    PlistArray((0 until len).map { read(ref(q, it), depth + 1) })
                }
                0xD -> {
                    val (len, q) = length(lo, p)
                    PlistDict((0 until len).map { i ->
                        val k = read(ref(q, i), depth + 1) as? PlistString
                            ?: throw PlistFormatException("Dictionary key is not a string")
                        k.value to read(ref(q, len + i), depth + 1)
                    })
                }
                else -> throw PlistFormatException("Unknown object marker 0x${marker.toString(16)}")
            }
        }

        fun need(pos: Int, size: Int): Int {
            if (pos < 0 || size < 0 || pos.toLong() + size > dataEnd) throw PlistFormatException("Unexpected end of data")
            return pos
        }

        fun ref(base: Int, i: Int): Int = readUnsigned(b, need(base + i * refSize, refSize), refSize).toInt()

        fun readInt(p: Int, exp: Int): BigInteger {
            if (exp > 4) throw PlistFormatException("Bad integer size")
            val size = 1 shl exp
            need(p, size)
            return when (size) {
                16 -> BigInteger(b.copyOfRange(p, p + 16))
                8 -> BigInteger.valueOf(readUnsigned(b, p, 8)) // signed 64-bit
                else -> BigInteger.valueOf(readUnsigned(b, p, size))
            }
        }

        /** Returns (length, position after the length field). */
        fun length(lo: Int, p: Int): Pair<Int, Int> {
            if (lo != 0xF) return lo to p
            val m = b[need(p, 1)].toInt() and 0xFF
            if (m shr 4 != 0x1) throw PlistFormatException("Bad length marker")
            val exp = m and 0x0F
            val v = readInt(p + 1, exp)
            if (v.signum() < 0 || v.bitLength() > 31) throw PlistFormatException("Bad length")
            return v.toInt() to p + 1 + (1 shl exp)
        }
    }

    // ---------------------------------------------------------------- encode

    private class Node(val value: PlistValue) {
        var refs: IntArray = IntArray(0)
    }

    fun encode(root: PlistValue): ByteArray {
        val nodes = ArrayList<Node>()
        fun flatten(v: PlistValue): Int {
            val id = nodes.size
            val node = Node(v)
            nodes += node
            when (v) {
                is PlistArray -> node.refs = v.items.map(::flatten).toIntArray()
                is PlistDict -> {
                    val keys = v.entries.map { flatten(PlistString(it.first)) }
                    val vals = v.entries.map { flatten(it.second) }
                    node.refs = (keys + vals).toIntArray()
                }
                else -> {}
            }
            return id
        }
        flatten(root)

        val refSize = bytesFor(nodes.size.toLong() - 1)
        val out = ByteArrayOutputStream()
        out.write(MAGIC)
        val offsets = LongArray(nodes.size)
        for ((i, n) in nodes.withIndex()) {
            offsets[i] = out.size().toLong()
            writeObject(out, n, refSize)
        }
        val tableOffset = out.size().toLong()
        val offsetSize = bytesFor(tableOffset)
        offsets.forEach { writeUnsigned(out, it, offsetSize) }

        repeat(6) { out.write(0) }
        out.write(offsetSize)
        out.write(refSize)
        writeUnsigned(out, nodes.size.toLong(), 8)
        writeUnsigned(out, 0, 8)
        writeUnsigned(out, tableOffset, 8)
        return out.toByteArray()
    }

    private fun bytesFor(max: Long): Int = when {
        max <= 0xFF -> 1
        max <= 0xFFFF -> 2
        max <= 0xFFFF_FFFFL -> 4
        else -> 8
    }

    private fun writeUnsigned(out: ByteArrayOutputStream, v: Long, size: Int) {
        for (i in size - 1 downTo 0) out.write(((v ushr (8 * i)) and 0xFF).toInt())
    }

    private fun writeLengthMarker(out: ByteArrayOutputStream, hi: Int, len: Int) {
        if (len < 15) {
            out.write((hi shl 4) or len)
        } else {
            out.write((hi shl 4) or 0xF)
            writeInt(out, BigInteger.valueOf(len.toLong()))
        }
    }

    private fun writeInt(out: ByteArrayOutputStream, v: BigInteger) {
        when {
            v.signum() >= 0 && v.bitLength() <= 8 -> { out.write(0x10); writeUnsigned(out, v.toLong(), 1) }
            v.signum() >= 0 && v.bitLength() <= 16 -> { out.write(0x11); writeUnsigned(out, v.toLong(), 2) }
            v.signum() >= 0 && v.bitLength() <= 32 -> { out.write(0x12); writeUnsigned(out, v.toLong(), 4) }
            v.bitLength() <= 63 -> { out.write(0x13); writeUnsigned(out, v.toLong(), 8) }
            v.bitLength() <= 127 -> {
                out.write(0x14)
                val raw = v.toByteArray()
                val pad = if (v.signum() < 0) 0xFF else 0
                repeat(16 - raw.size) { out.write(pad) }
                out.write(raw)
            }
            else -> throw PlistFormatException("Integer too large for a binary plist: $v")
        }
    }

    private fun writeObject(out: ByteArrayOutputStream, n: Node, refSize: Int) {
        when (val v = n.value) {
            is PlistBool -> out.write(if (v.value) 0x09 else 0x08)
            is PlistInteger -> writeInt(out, v.value)
            is PlistReal -> { out.write(0x23); out.write(ByteBuffer.allocate(8).putDouble(v.value).array()) }
            is PlistDate -> {
                val secs = (v.value.epochSecond - APPLE_EPOCH_OFFSET) + v.value.nano / 1e9
                out.write(0x33)
                out.write(ByteBuffer.allocate(8).putDouble(secs).array())
            }
            is PlistData -> { writeLengthMarker(out, 0x4, v.bytes.size); out.write(v.bytes) }
            is PlistString -> {
                val s = v.value
                if (s.all { it.code < 0x80 }) {
                    writeLengthMarker(out, 0x5, s.length)
                    out.write(s.toByteArray(Charsets.US_ASCII))
                } else {
                    writeLengthMarker(out, 0x6, s.length) // UTF-16 code units
                    out.write(s.toByteArray(Charsets.UTF_16BE))
                }
            }
            is PlistUid -> {
                val size = bytesFor(v.value)
                out.write(0x80 or (size - 1))
                writeUnsigned(out, v.value, size)
            }
            is PlistArray -> { writeLengthMarker(out, 0xA, n.refs.size); n.refs.forEach { writeUnsigned(out, it.toLong(), refSize) } }
            is PlistDict -> { writeLengthMarker(out, 0xD, n.refs.size / 2); n.refs.forEach { writeUnsigned(out, it.toLong(), refSize) } }
        }
    }
}
