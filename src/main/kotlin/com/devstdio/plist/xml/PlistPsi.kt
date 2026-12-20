package com.devstdio.plist.xml

import com.intellij.psi.xml.XmlTag

/** PSI helpers shared by inspections, completion and documentation. */
object PlistPsi {
    val VALUE_TAGS = setOf("dict", "array", "string", "integer", "real", "true", "false", "date", "data")

    /** Catalog type name of a value tag. */
    fun catalogType(tagName: String): String? = when (tagName) {
        "string" -> "string"
        "integer", "real" -> "number"
        "true", "false" -> "boolean"
        "array" -> "array"
        "dict" -> "dict"
        "date" -> "date"
        "data" -> "data"
        else -> null
    }

    /** XML snippet used for a freshly inserted value of the given catalog type. */
    fun defaultValueXml(type: String, indent: String = ""): String = when (type) {
        "string" -> "<string></string>"
        "number" -> "<integer>0</integer>"
        "boolean" -> "<false/>"
        "array" -> "<array>\n$indent</array>"
        "dict" -> "<dict>\n$indent</dict>"
        "date" -> "<date>2024-01-01T00:00:00Z</date>"
        "data" -> "<data></data>"
        else -> "<string></string>"
    }

    fun nextSiblingTag(tag: XmlTag): XmlTag? {
        var e = tag.nextSibling
        while (e != null) {
            if (e is XmlTag) return e
            e = e.nextSibling
        }
        return null
    }

    fun previousSiblingTag(tag: XmlTag): XmlTag? {
        var e = tag.prevSibling
        while (e != null) {
            if (e is XmlTag) return e
            e = e.prevSibling
        }
        return null
    }

    /** For a value tag inside a dict, the key that names it. For an array item, the key of the owning array. */
    fun owningKey(valueTag: XmlTag): String? {
        val parent = valueTag.parentTag ?: return null
        return when (parent.name) {
            "dict" -> previousSiblingTag(valueTag)?.takeIf { it.name == "key" }?.value?.trimmedText
            "array" -> owningKey(parent)
            else -> null
        }
    }

    /** Depth of a tag counting <dict> ancestors (1 = root dictionary entries). */
    fun dictDepth(tag: XmlTag): Int {
        var n = 0
        var t: XmlTag? = tag.parentTag
        while (t != null) {
            if (t.name == "dict") n++
            t = t.parentTag
        }
        return n
    }
}
