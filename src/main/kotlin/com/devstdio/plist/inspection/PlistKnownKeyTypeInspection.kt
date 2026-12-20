package com.devstdio.plist.inspection

import com.devstdio.plist.keys.AppleKeyCatalog
import com.devstdio.plist.xml.PlistPsi
import com.devstdio.plist.xml.PlistUtil
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.LocalQuickFix
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElementVisitor
import com.intellij.psi.XmlElementFactory
import com.intellij.psi.PsiElement
import com.intellij.psi.xml.XmlTag

/** Warns when a well-known Apple key holds a value of the wrong type (e.g. a boolean given as a string). */
class PlistKnownKeyTypeInspection : LocalInspectionTool() {
    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor {
        val file = holder.file
        if (!PlistUtil.isPlist(file)) return PsiElementVisitor.EMPTY_VISITOR
        val sources = AppleKeyCatalog.sourcesFor(file)
        return object : PsiElementVisitor() {
            override fun visitElement(element: PsiElement) {
                val tag = element as? XmlTag ?: return
                if (tag.name != "key" || tag.parentTag?.name != "dict") return
                // Catalog keys are only meaningful at the top level (privacy manifests nest them, so allow those).
                if (PlistPsi.dictDepth(tag) != 1 && AppleKeyCatalog.lookup(tag.value.trimmedText, sources)?.source?.name != "PRIVACY") return
                val known = AppleKeyCatalog.lookup(tag.value.trimmedText, sources) ?: return
                val value = PlistPsi.nextSiblingTag(tag)?.takeIf { it.name in PlistPsi.VALUE_TAGS } ?: return
                val actual = PlistPsi.catalogType(value.name) ?: return
                if (actual != known.type) {
                    holder.registerProblem(
                        value,
                        "'${known.key}' expects a ${known.type} value, found ${value.name}",
                        ProblemHighlightType.WARNING,
                        ChangeTypeFix(known.type),
                    )
                } else if (known.values.isNotEmpty() && known.type == "string" && value.name == "string") {
                    val text = value.value.trimmedText
                    if (text.isNotEmpty() && text !in known.values) {
                        holder.registerProblem(
                            value,
                            "Unexpected value '$text' for '${known.key}'. Expected one of: ${known.values.joinToString(", ")}",
                            ProblemHighlightType.WEAK_WARNING,
                        )
                    }
                }
            }
        }
    }

    private class ChangeTypeFix(private val type: String) : LocalQuickFix {
        override fun getFamilyName() = "Change value type"
        override fun getName() = "Replace value with an empty $type"

        override fun applyFix(project: Project, descriptor: ProblemDescriptor) {
            val old = descriptor.psiElement as? XmlTag ?: return
            val fresh = XmlElementFactory.getInstance(project).createTagFromText(PlistPsi.defaultValueXml(type))
            old.replace(fresh)
        }
    }
}
