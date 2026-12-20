package com.devstdio.plist.xml

import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.psi.xml.XmlFile
import com.intellij.psi.xml.XmlTag

object PlistUtil {
    val EXTENSIONS = setOf("plist", "entitlements", "xcprivacy")

    const val DTD_URL = "http://www.apple.com/DTDs/PropertyList-1.0.dtd"

    fun hasPlistExtension(file: VirtualFile): Boolean = file.extension?.lowercase() in EXTENSIONS

    /** True when the file is an XML file whose root element is <plist>. */
    fun isPlist(file: PsiFile?): Boolean =
        file is XmlFile && file.rootTag?.name == "plist"

    fun rootValueTag(file: XmlFile): XmlTag? = file.rootTag?.subTags?.firstOrNull()

    enum class Kind { BINARY, XML, OTHER }

    /** Cheap look at the first bytes: binary (bplist00), XML text, or something this plugin does not handle. */
    fun sniff(file: VirtualFile): Kind {
        if (file.isDirectory || !hasPlistExtension(file)) return Kind.OTHER
        return try {
            val head = file.inputStream.use { it.readNBytes(256) }
            kindOf(head)
        } catch (_: Exception) {
            Kind.OTHER
        }
    }

    fun kindOf(head: ByteArray): Kind {
        if (head.isEmpty()) return Kind.XML
        if (head.size >= 8 && String(head, 0, 8, Charsets.US_ASCII) == "bplist00") return Kind.BINARY
        val b0 = head[0].toInt() and 0xFF
        val b1 = if (head.size > 1) head[1].toInt() and 0xFF else 0
        if ((b0 == 0xFE && b1 == 0xFF) || (b0 == 0xFF && b1 == 0xFE)) return Kind.XML // UTF-16 BOM
        var i = if (head.size >= 3 && b0 == 0xEF && b1 == 0xBB) 3 else 0 // UTF-8 BOM
        while (i < head.size && head[i].toInt().toChar().isWhitespace()) i++
        return if (i >= head.size || head[i] == '<'.code.toByte()) Kind.XML else Kind.OTHER
    }
}
