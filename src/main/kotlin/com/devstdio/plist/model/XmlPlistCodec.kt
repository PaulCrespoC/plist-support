package com.devstdio.plist.model

import org.w3c.dom.Element
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import java.io.ByteArrayInputStream
import java.io.StringReader
import java.math.BigInteger
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.Base64
import javax.xml.parsers.DocumentBuilderFactory

object XmlPlistCodec {
    private const val HEADER =
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
            "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" " +
            "\"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"

    fun decode(bytes: ByteArray): PlistValue = parse(InputSource(ByteArrayInputStream(bytes)))

    fun decode(text: String): PlistValue = parse(InputSource(StringReader(text)))

    private fun parse(source: InputSource): PlistValue {
        val factory = DocumentBuilderFactory.newInstance().apply {
            // Plists carry a DOCTYPE, so it cannot be disallowed; instead never resolve anything external.
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
            setFeature("http://javax.xml.XMLConstants/feature/secure-processing", true)
            isXIncludeAware = false
            isExpandEntityReferences = false
            isNamespaceAware = false
            isValidating = false
        }
        val builder = factory.newDocumentBuilder().apply {
            setEntityResolver { _, _ -> InputSource(StringReader("")) }
            setErrorHandler(null)
        }
        val root = try {
            builder.parse(source).documentElement
        } catch (e: SAXException) {
            throw PlistFormatException("Invalid XML: ${e.message}", e)
        }
        if (root.tagName != "plist") throw PlistFormatException("Root element must be <plist>, found <${root.tagName}>")
        val children = elementChildren(root)
        if (children.size != 1) throw PlistFormatException("<plist> must contain exactly one value, found ${children.size}")
        return readValue(children[0], 0)
    }

    private fun elementChildren(e: Element): List<Element> =
        (0 until e.childNodes.length).map { e.childNodes.item(it) }.filterIsInstance<Element>()

    private const val MAX_DEPTH = 512

    private fun readValue(e: Element, depth: Int): PlistValue = when {
        depth > MAX_DEPTH -> throw PlistFormatException("Nesting too deep")
        else -> readValueUnchecked(e, depth)
    }

    private fun readValueUnchecked(e: Element, depth: Int): PlistValue = when (e.tagName) {
        "dict" -> readDict(e, depth)
        "array" -> PlistArray(elementChildren(e).map { readValue(it, depth + 1) })
        "string" -> PlistString(e.textContent)
        "integer" -> PlistInteger(parseInteger(e.textContent.trim()))
        "real" -> PlistReal(parseReal(e.textContent.trim()))
        "true" -> PlistBool(true)
        "false" -> PlistBool(false)
        "date" -> PlistDate(parseDate(e.textContent.trim()))
        "data" -> PlistData(parseData(e.textContent))
        else -> throw PlistFormatException("Unknown element <${e.tagName}>")
    }

    private fun readDict(e: Element, depth: Int): PlistDict {
        val kids = elementChildren(e)
        if (kids.size % 2 != 0) throw PlistFormatException("<dict> has a <key> without a value")
        val entries = ArrayList<Pair<String, PlistValue>>(kids.size / 2)
        for (i in kids.indices step 2) {
            if (kids[i].tagName != "key") throw PlistFormatException("Expected <key> in <dict>, found <${kids[i].tagName}>")
            entries += kids[i].textContent to readValue(kids[i + 1], depth + 1)
        }
        return PlistDict(entries)
    }

    fun parseInteger(s: String): BigInteger = try {
        when {
            s.startsWith("0x") || s.startsWith("0X") -> BigInteger(s.substring(2), 16)
            else -> BigInteger(s.removePrefix("+"))
        }
    } catch (e: NumberFormatException) {
        throw PlistFormatException("Invalid integer: '$s'", e)
    }

    fun parseReal(s: String): Double = when (s.lowercase()) {
        "nan" -> Double.NaN
        "inf", "+inf", "infinity", "+infinity" -> Double.POSITIVE_INFINITY
        "-inf", "-infinity" -> Double.NEGATIVE_INFINITY
        else -> s.toDoubleOrNull() ?: throw PlistFormatException("Invalid real: '$s'")
    }

    fun parseDate(s: String): Instant = try {
        Instant.parse(s)
    } catch (e: DateTimeParseException) {
        throw PlistFormatException("Invalid date (expected ISO-8601 UTC): '$s'", e)
    }

    fun parseData(s: String): ByteArray = try {
        Base64.getMimeDecoder().decode(s.filterNot { it.isWhitespace() })
    } catch (e: IllegalArgumentException) {
        throw PlistFormatException("Invalid base64 data", e)
    }

    /** [fractionalDates] keeps sub-second precision (Apple's own writer drops it); used when round-tripping binary plists. */
    fun encode(root: PlistValue, fractionalDates: Boolean = false): String {
        val sb = StringBuilder(HEADER)
        sb.append("<plist version=\"1.0\">\n")
        write(sb, root, 0, "", fractionalDates)
        sb.append("</plist>\n")
        return sb.toString()
    }

    /** A single value as XML without the document wrapper, e.g. `<string>x</string>`. Tab-indented, no trailing newline. */
    fun encodeFragment(v: PlistValue, baseIndent: String = ""): String =
        StringBuilder().also { write(it, v, 0, baseIndent, false) }.toString().trimEnd('\n').removePrefix(baseIndent)

    fun escapeText(s: String): String = escape(s)

    private fun write(sb: StringBuilder, v: PlistValue, depth: Int, base: String, fractional: Boolean) {
        val pad = base + "\t".repeat(depth)
        when (v) {
            is PlistDict -> if (v.entries.isEmpty()) sb.append(pad).append("<dict/>\n") else {
                sb.append(pad).append("<dict>\n")
                for ((k, value) in v.entries) {
                    sb.append(pad).append("\t<key>").append(escape(k)).append("</key>\n")
                    write(sb, value, depth + 1, base, fractional)
                }
                sb.append(pad).append("</dict>\n")
            }
            is PlistArray -> if (v.items.isEmpty()) sb.append(pad).append("<array/>\n") else {
                sb.append(pad).append("<array>\n")
                v.items.forEach { write(sb, it, depth + 1, base, fractional) }
                sb.append(pad).append("</array>\n")
            }
            is PlistString -> sb.append(pad).append("<string>").append(escape(v.value)).append("</string>\n")
            is PlistInteger -> sb.append(pad).append("<integer>").append(v.value).append("</integer>\n")
            is PlistReal -> sb.append(pad).append("<real>").append(formatReal(v.value)).append("</real>\n")
            is PlistBool -> sb.append(pad).append(if (v.value) "<true/>\n" else "<false/>\n")
            is PlistDate -> sb.append(pad).append("<date>").append(if (fractional) v.value else v.value.withNano(0)).append("</date>\n")
            is PlistData -> sb.append(pad).append("<data>").append(Base64.getEncoder().encodeToString(v.bytes)).append("</data>\n")
            // XML plists have no UID; Apple writes a one-key dictionary.
            is PlistUid -> write(sb, PlistDict(listOf("CF\$UID" to PlistInteger(v.value))), depth, base, fractional)
        }
    }

    private fun Instant.withNano(n: Int): Instant = Instant.ofEpochSecond(epochSecond, n.toLong())

    private fun formatReal(d: Double) = when {
        d.isNaN() -> "nan"
        d == Double.POSITIVE_INFINITY -> "+infinity"
        d == Double.NEGATIVE_INFINITY -> "-infinity"
        else -> d.toString()
    }

    private fun escape(s: String): String {
        val sb = StringBuilder(s.length)
        for (c in s) when (c) {
            '&' -> sb.append("&amp;")
            '<' -> sb.append("&lt;")
            '>' -> sb.append("&gt;")
            '\r' -> sb.append("&#13;")
            // XML 1.0 forbids most control characters, drop them like Apple does.
            else -> if (c.code >= 0x20 || c == '\t' || c == '\n') sb.append(c)
        }
        return sb.toString()
    }
}
