package com.devstdio.plist.editor

import com.devstdio.plist.model.*
import com.devstdio.plist.xml.PlistUtil
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.xml.XmlFile
import com.intellij.psi.xml.XmlTag
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Applies tree edits to the XML text as minimal document edits located through the PSI tree, so comments,
 * ordering and formatting elsewhere in the file are left untouched. All edits are undoable.
 *
 * A node is addressed by its path: the index of the entry (dict) or item (array) at each level below the root.
 */
class PlistDocumentMutator(private val project: Project, private val document: Document) {

    // ------------------------------------------------------------------ public operations

    fun setKey(path: List<Int>, newKey: String): Boolean = edit("Rename Plist Key") {
        val key = keyTagAt(path) ?: return@edit false
        replaceTag(key, "<key>${XmlPlistCodec.escapeText(newKey)}</key>")
        true
    }

    fun setValue(path: List<Int>, newValue: PlistValue): Boolean = edit("Edit Plist Value") {
        val tag = valueTagAt(path) ?: return@edit false
        replaceTag(tag, XmlPlistCodec.encodeFragment(newValue, indentOf(tag)))
        true
    }

    fun changeType(path: List<Int>, old: PlistValue, newType: String): Boolean {
        val converted = convert(old, newType)
        return setValue(path, converted)
    }

    /** Adds a child to a container, or a sibling after a scalar. Returns the path of the new node. */
    fun add(path: List<Int>): List<Int>? {
        var result: List<Int>? = null
        edit("Add Plist Item") {
            val tag = valueTagAt(path) ?: return@edit false
            when (tag.name) {
                "dict" -> {
                    val name = uniqueKey(tag)
                    val count = tag.subTags.count { it.name == "key" }
                    appendToContainer(tag, listOf("<key>${XmlPlistCodec.escapeText(name)}</key>", "<string></string>"))
                    result = path + count
                }
                "array" -> {
                    val count = tag.subTags.size
                    appendToContainer(tag, listOf("<string></string>"))
                    result = path + count
                }
                else -> {
                    if (path.isEmpty()) return@edit false
                    val parent = tag.parentTag?.takeIf { it.name == "dict" || it.name == "array" } ?: return@edit false
                    val indent = indentOf(if (parent.name == "dict") tag.previousKeyTag() ?: tag else tag)
                    val newXml = if (parent.name == "dict") {
                        "\n$indent<key>${XmlPlistCodec.escapeText(uniqueKey(parent))}</key>\n$indent<string></string>"
                    } else {
                        "\n$indent<string></string>"
                    }
                    document.insertString(tag.textRange.endOffset, newXml)
                    result = path.dropLast(1) + (path.last() + 1)
                }
            }
            true
        }
        return result
    }

    fun delete(path: List<Int>): Boolean = edit("Delete Plist Item") {
        if (path.isEmpty()) return@edit false
        val value = valueTagAt(path) ?: return@edit false
        val start = if (value.parentTag?.name == "dict") (value.previousKeyTag() ?: value) else value
        var from = start.textRange.startOffset
        val text = document.charsSequence
        while (from > 0 && text[from - 1].isWhitespace()) from--
        document.deleteString(from, value.textRange.endOffset)
        true
    }

    // ------------------------------------------------------------------ PSI navigation

    private fun rootValueTag(): XmlTag? =
        (PsiDocumentManager.getInstance(project).getPsiFile(document) as? XmlFile)?.let(PlistUtil::rootValueTag)

    fun valueTagAt(path: List<Int>): XmlTag? {
        var tag = rootValueTag() ?: return null
        for (index in path) {
            tag = when (tag.name) {
                "dict" -> tag.subTags.getOrNull(index * 2 + 1)
                "array" -> tag.subTags.getOrNull(index)
                else -> null
            } ?: return null
        }
        return tag
    }

    private fun keyTagAt(path: List<Int>): XmlTag? {
        val value = valueTagAt(path) ?: return null
        return if (value.parentTag?.name == "dict") value.previousKeyTag() else null
    }

    private fun XmlTag.previousKeyTag(): XmlTag? {
        val siblings = parentTag?.subTags ?: return null
        val i = siblings.indexOf(this)
        return siblings.getOrNull(i - 1)?.takeIf { it.name == "key" }
    }

    // ------------------------------------------------------------------ text edits

    private fun edit(name: String, block: () -> Boolean): Boolean {
        var ok = false
        WriteCommandAction.runWriteCommandAction(project, name, null, Runnable {
            val pdm = PsiDocumentManager.getInstance(project)
            pdm.commitDocument(document)
            ok = block()
            pdm.commitDocument(document)
        })
        return ok
    }

    private fun indentOf(tag: XmlTag): String {
        val text = document.charsSequence
        var lineStart = tag.textRange.startOffset
        while (lineStart > 0 && text[lineStart - 1] != '\n') lineStart--
        var end = lineStart
        while (end < text.length && (text[end] == ' ' || text[end] == '\t')) end++
        return text.subSequence(lineStart, end).toString()
    }

    /** Replaces a tag with new XML. Multi-line XML must already carry the right indentation. */
    private fun replaceTag(tag: XmlTag, xml: String) {
        document.replaceString(tag.textRange.startOffset, tag.textRange.endOffset, xml)
    }

    /** Appends already-serialized one-line entries as the last children of a dict or array. */
    private fun appendToContainer(container: XmlTag, entries: List<String>) {
        val containerIndent = indentOf(container)
        val last = container.subTags.lastOrNull()
        if (last == null) {
            val childIndent = "$containerIndent\t"
            val inner = entries.joinToString("") { "\n$childIndent$it" }
            document.replaceString(
                container.textRange.startOffset, container.textRange.endOffset,
                "<${container.name}>$inner\n$containerIndent</${container.name}>",
            )
        } else {
            val childIndent = indentOf(last)
            document.insertString(last.textRange.endOffset, entries.joinToString("") { "\n$childIndent$it" })
        }
    }

    private fun uniqueKey(dict: XmlTag): String {
        val used = dict.subTags.filter { it.name == "key" }.map { it.value.trimmedText }.toSet()
        if ("New item" !in used) return "New item"
        var i = 2
        while ("New item $i" in used) i++
        return "New item $i"
    }

    // ------------------------------------------------------------------ type conversion

    companion object {
        val TYPES = listOf("Array", "Boolean", "Data", "Date", "Dictionary", "Number", "String")

        fun convert(old: PlistValue, type: String): PlistValue = when (type) {
            "String" -> PlistString(
                when (old) {
                    is PlistString -> old.value
                    is PlistInteger -> old.value.toString()
                    is PlistReal -> old.value.toString()
                    is PlistBool -> old.value.toString()
                    is PlistDate -> old.value.toString()
                    is PlistData -> java.util.Base64.getEncoder().encodeToString(old.bytes)
                    else -> ""
                },
            )
            "Number" -> when (old) {
                is PlistInteger, is PlistReal -> old
                is PlistBool -> PlistInteger(if (old.value) 1L else 0L)
                is PlistString -> parseNumber(old.value) ?: PlistInteger(0)
                else -> PlistInteger(0)
            }
            "Boolean" -> PlistBool(
                when (old) {
                    is PlistBool -> old.value
                    is PlistInteger -> old.value.signum() != 0
                    is PlistReal -> old.value != 0.0
                    is PlistString -> old.value.lowercase() in setOf("true", "yes", "1")
                    else -> false
                },
            )
            "Date" -> when (old) {
                is PlistDate -> old
                is PlistString -> runCatching { PlistDate(XmlPlistCodec.parseDate(old.value.trim())) }.getOrNull() ?: now()
                else -> now()
            }
            "Data" -> when (old) {
                is PlistData -> old
                is PlistString -> PlistData(old.value.toByteArray(Charsets.UTF_8))
                else -> PlistData(ByteArray(0))
            }
            "Array" -> when (old) {
                is PlistArray -> old
                is PlistDict -> PlistArray(old.entries.map { it.second })
                else -> PlistArray(emptyList())
            }
            "Dictionary" -> when (old) {
                is PlistDict -> old
                is PlistArray -> PlistDict(old.items.mapIndexed { i, v -> "Item $i" to v })
                else -> PlistDict(emptyList())
            }
            else -> old
        }

        fun parseNumber(text: String): PlistValue? {
            val t = text.trim()
            runCatching { return PlistInteger(XmlPlistCodec.parseInteger(t)) }
            runCatching { return PlistReal(XmlPlistCodec.parseReal(t)) }
            return null
        }

        private fun now() = PlistDate(Instant.now().truncatedTo(ChronoUnit.SECONDS))
    }
}
