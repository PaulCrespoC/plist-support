package com.devstdio.plist

import com.devstdio.plist.model.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.math.BigInteger
import java.nio.file.Files
import java.time.Instant
import java.util.concurrent.TimeUnit

class PlistCodecTest {
    private val sample = PlistDict(
        listOf(
            "CFBundleName" to PlistString("Ñandú café ☕ \uD83D\uDE00"),
            "ascii" to PlistString("hello"),
            "empty" to PlistString(""),
            "zero" to PlistInteger(0),
            "small" to PlistInteger(200),
            "mid" to PlistInteger(60_000),
            "big" to PlistInteger(4_000_000_000L),
            "neg" to PlistInteger(-42),
            "long" to PlistInteger(Long.MAX_VALUE),
            "huge" to PlistInteger(BigInteger("18446744073709551615")),
            "pi" to PlistReal(3.141592653589793),
            "yes" to PlistBool(true),
            "no" to PlistBool(false),
            "date" to PlistDate(Instant.parse("2024-05-17T10:15:30Z")),
            "data" to PlistData(ByteArray(300) { it.toByte() }),
            "emptyData" to PlistData(ByteArray(0)),
            "list" to PlistArray(listOf(PlistString("a"), PlistInteger(1), PlistDict(emptyList()), PlistArray(emptyList()))),
            "nested" to PlistDict(listOf("k" to PlistDict(listOf("deep" to PlistBool(true))))),
            "longString" to PlistString("x".repeat(1000)),
            "longUnicode" to PlistString("é".repeat(1000)),
        ),
    )

    @Test fun xmlRoundTrip() {
        val xml = XmlPlistCodec.encode(sample)
        assertEquals(sample, XmlPlistCodec.decode(xml))
    }

    @Test fun binaryRoundTrip() {
        val bin = BinaryPlistCodec.encode(sample)
        assertTrue(BinaryPlistCodec.isBinary(bin))
        assertEquals(sample, BinaryPlistCodec.decode(bin))
    }

    @Test fun manyObjectsUseWideRefs() {
        val big = PlistArray((0 until 70_000).map { PlistInteger(it.toLong()) })
        assertEquals(big, BinaryPlistCodec.decode(BinaryPlistCodec.encode(big)))
    }

    @Test fun xmlRejectsExternalEntities() {
        val evil = """<?xml version="1.0"?><!DOCTYPE plist [<!ENTITY x SYSTEM "file:///etc/passwd">]>
            <plist version="1.0"><string>&x;</string></plist>"""
        val v = try { XmlPlistCodec.decode(evil) } catch (_: PlistFormatException) { null }
        assertTrue(v == null || (v as PlistString).value.isEmpty())
    }

    @Test fun malformedBinaryFailsCleanly() {
        val bin = BinaryPlistCodec.encode(sample)
        for (cut in listOf(10, 40, bin.size - 40, bin.size - 1)) {
            try { BinaryPlistCodec.decode(bin.copyOf(cut)) } catch (_: PlistFormatException) { }
        }
        val corrupt = bin.copyOf().also { for (i in 8 until 60) it[i] = 0xFF.toByte() }
        try { BinaryPlistCodec.decode(corrupt) } catch (_: PlistFormatException) { }
    }

    @Test fun binaryExpansionBombIsRejected() {
        // 60 arrays, each referencing the next one twice: 2^60 nodes when expanded, ~200 bytes on disk.
        val out = java.io.ByteArrayOutputStream()
        out.write("bplist00".toByteArray())
        for (i in 0 until 60) { out.write(0xA2); out.write(i + 1); out.write(i + 1) }
        out.write(0x10); out.write(0)
        val tableOffset = out.size()
        for (i in 0 until 60) out.write(8 + 3 * i)
        out.write(8 + 180)
        repeat(6) { out.write(0) }
        out.write(1); out.write(1)
        for (v in longArrayOf(61, 0, tableOffset.toLong())) for (k in 7 downTo 0) out.write(((v ushr (8 * k)) and 0xFF).toInt())
        assertThrows(PlistFormatException::class.java) { BinaryPlistCodec.decode(out.toByteArray()) }
    }

    @Test fun xmlErrors() {
        assertThrows(PlistFormatException::class.java) { XmlPlistCodec.decode("<plist><dict><key>a</key></dict></plist>") }
        assertThrows(PlistFormatException::class.java) { XmlPlistCodec.decode("<foo/>") }
        assertThrows(PlistFormatException::class.java) { XmlPlistCodec.decode("<plist><integer>x</integer></plist>") }
    }

    /** plutil sorts dictionary keys; compare ignoring key order. */
    private fun sorted(v: PlistValue): PlistValue = when (v) {
        is PlistDict -> PlistDict(v.entries.map { it.first to sorted(it.second) }.sortedBy { it.first })
        is PlistArray -> PlistArray(v.items.map(::sorted))
        else -> v
    }

    // ----- interoperability with macOS plutil (skipped elsewhere)

    private fun plutil(vararg args: String): Pair<Int, String> {
        val p = ProcessBuilder("plutil", *args).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor(30, TimeUnit.SECONDS)
        return p.exitValue() to out
    }

    private fun hasPlutil() = File("/usr/bin/plutil").exists()

    @Test fun plutilAcceptsOurBinary() {
        assumeTrue(hasPlutil())
        val f = Files.createTempFile("ours", ".plist").toFile().apply { deleteOnExit() }
        f.writeBytes(BinaryPlistCodec.encode(sample))
        val (code, out) = plutil("-lint", f.path)
        assertEquals(out, 0, code)
        // And plutil's XML conversion must decode back to the same model.
        val (c2, _) = plutil("-convert", "xml1", f.path)
        assertEquals(0, c2)
        assertEquals(sorted(sample), sorted(XmlPlistCodec.decode(f.readBytes())))
    }

    @Test fun weReadPlutilBinary() {
        assumeTrue(hasPlutil())
        val f = Files.createTempFile("theirs", ".plist").toFile().apply { deleteOnExit() }
        f.writeText(XmlPlistCodec.encode(sample))
        val (code, out) = plutil("-convert", "binary1", f.path)
        assertEquals(out, 0, code)
        assertEquals(sorted(sample), sorted(BinaryPlistCodec.decode(f.readBytes())))
    }

    @Test fun weReadSystemBinaryPlists() {
        assumeTrue(hasPlutil())
        val f = File("/System/Library/CoreServices/SystemVersion.plist")
        assumeTrue(f.exists())
        assertTrue(PlistCodec.decode(f.readBytes()) is PlistDict)
    }
}
