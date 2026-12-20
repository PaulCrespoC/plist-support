package com.devstdio.plist.keys

import com.devstdio.plist.xml.PlistPsi
import com.devstdio.plist.xml.PlistUtil
import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.completion.InsertHandler
import com.intellij.codeInsight.completion.InsertionContext
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.xml.XmlTag
import com.intellij.psi.xml.XmlText

class KeyCompletionContributor : CompletionContributor() {
    override fun fillCompletionVariants(parameters: CompletionParameters, result: CompletionResultSet) {
        if (parameters.completionType != CompletionType.BASIC) return
        val file = parameters.originalFile
        if (!PlistUtil.isPlist(file)) return
        val text = parameters.position.parent as? XmlText ?: return
        val tag = text.parent as? XmlTag ?: return
        val sources = AppleKeyCatalog.sourcesFor(file)

        when (tag.name) {
            "key" -> completeKeys(tag, sources, result)
            "string" -> completeValues(tag, sources, result)
        }
    }

    private fun completeKeys(tag: XmlTag, sources: Set<KeySource>, result: CompletionResultSet) {
        val dict = tag.parentTag?.takeIf { it.name == "dict" } ?: return
        // Catalog keys live in the root dictionary; privacy manifests also nest known keys.
        val isRoot = PlistPsi.dictDepth(tag) == 1
        if (!isRoot && KeySource.PRIVACY !in sources) return
        val existing = dict.subTags.filter { it !== tag && it.name == "key" }.map { it.value.trimmedText }.toSet()
        val pool = AppleKeyCatalog.keysFor(if (isRoot) sources else setOf(KeySource.PRIVACY))
        for (k in pool) {
            if (k.key in existing) continue
            result.addElement(
                LookupElementBuilder.create(k.key)
                    .withTypeText(k.type, true)
                    .withTailText("  " + k.description.take(60), true)
                    .withInsertHandler(ValueTemplateInsertHandler(k)),
            )
        }
    }

    private fun completeValues(tag: XmlTag, sources: Set<KeySource>, result: CompletionResultSet) {
        val key = PlistPsi.owningKey(tag) ?: return
        val known = AppleKeyCatalog.lookup(key, sources) ?: return
        known.values.forEach { result.addElement(LookupElementBuilder.create(it)) }
    }

    /** After picking a key, also insert the matching empty value element when none follows. */
    private class ValueTemplateInsertHandler(private val key: AppleKey) : InsertHandler<LookupElement> {
        override fun handleInsert(context: InsertionContext, item: LookupElement) {
            val project = context.project
            val pdm = PsiDocumentManager.getInstance(project)
            pdm.commitDocument(context.document)
            val element = context.file.findElementAt(maxOf(0, context.startOffset)) ?: return
            val keyTag = PsiTreeUtil.getParentOfType(element, XmlTag::class.java) ?: return
            if (keyTag.name != "key") return
            val next = PlistPsi.nextSiblingTag(keyTag)
            if (next != null && next.name in PlistPsi.VALUE_TAGS) return

            val doc = context.document
            val lineStart = doc.getLineStartOffset(doc.getLineNumber(keyTag.textRange.startOffset))
            val indent = doc.getText(com.intellij.openapi.util.TextRange(lineStart, keyTag.textRange.startOffset))
                .takeWhile { it == ' ' || it == '\t' }
            val insertAt = keyTag.textRange.endOffset
            val snippet = "\n" + indent + PlistPsi.defaultValueXml(key.type, indent)
            doc.insertString(insertAt, snippet)
            pdm.commitDocument(doc)
        }
    }
}
