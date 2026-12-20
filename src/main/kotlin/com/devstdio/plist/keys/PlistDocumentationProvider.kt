package com.devstdio.plist.keys

import com.devstdio.plist.xml.PlistUtil
import com.intellij.lang.documentation.AbstractDocumentationProvider
import com.intellij.openapi.editor.Editor
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.xml.XmlTag
import com.intellij.openapi.util.text.StringUtil

/** Quick documentation (Ctrl+Q / F1) for known Apple keys. */
class PlistDocumentationProvider : AbstractDocumentationProvider() {
    override fun getCustomDocumentationElement(
        editor: Editor, file: PsiFile, contextElement: PsiElement?, targetOffset: Int,
    ): PsiElement? {
        if (!PlistUtil.isPlist(file)) return null
        val tag = PsiTreeUtil.getParentOfType(contextElement, XmlTag::class.java, false) ?: return null
        if (tag.name != "key") return null
        return tag.takeIf { AppleKeyCatalog.lookup(it.value.trimmedText, AppleKeyCatalog.sourcesFor(file)) != null }
    }

    override fun generateDoc(element: PsiElement, originalElement: PsiElement?): String? {
        val tag = element as? XmlTag ?: return null
        if (tag.name != "key") return null
        val key = AppleKeyCatalog.lookup(tag.value.trimmedText, AppleKeyCatalog.sourcesFor(tag.containingFile)) ?: return null
        return buildString {
            append("<div class='definition'><pre>").append(StringUtil.escapeXmlEntities(key.key)).append("</pre></div>")
            append("<div class='content'>").append(StringUtil.escapeXmlEntities(key.description)).append("</div>")
            append("<table class='sections'>")
            row("Type", key.type)
            if (key.platforms.isNotEmpty()) row("Platforms", key.platforms.joinToString(", "))
            if (key.values.isNotEmpty()) row("Values", key.values.joinToString(", "))
            append("</table>")
            append("<p><a href='").append(key.docUrl).append("'>Apple documentation</a></p>")
        }
    }

    override fun getQuickNavigateInfo(element: PsiElement, originalElement: PsiElement?): String? {
        val tag = element as? XmlTag ?: return null
        val key = AppleKeyCatalog.lookup(tag.value.trimmedText, AppleKeyCatalog.sourcesFor(tag.containingFile)) ?: return null
        return "${key.key}: ${key.type}"
    }

    private fun StringBuilder.row(name: String, value: String) {
        append("<tr><td class='section'>").append(name).append("</td><td>")
            .append(StringUtil.escapeXmlEntities(value)).append("</td></tr>")
    }
}
