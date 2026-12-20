package com.devstdio.plist.inspection

import com.devstdio.plist.model.PlistFormatException
import com.devstdio.plist.model.XmlPlistCodec
import com.devstdio.plist.xml.PlistPsi
import com.devstdio.plist.xml.PlistUtil
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.LocalQuickFix
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElementVisitor
import com.intellij.psi.PsiElement
import com.intellij.psi.xml.XmlTag
import java.util.Base64

/** Structural problems DTD validation cannot express: key/value pairing, duplicate keys, malformed scalars. */
class PlistStructureInspection : LocalInspectionTool() {
    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor {
        if (!PlistUtil.isPlist(holder.file)) return PsiElementVisitor.EMPTY_VISITOR
        return object : PsiElementVisitor() {
            override fun visitElement(element: PsiElement) {
                val tag = element as? XmlTag ?: return
                when (tag.name) {
                    "dict" -> checkDict(tag, holder)
                    "integer", "real", "date", "data" -> checkScalar(tag, holder)
                }
            }
        }
    }

    private fun checkDict(dict: XmlTag, holder: ProblemsHolder) {
        val seen = HashMap<String, XmlTag>()
        var expectKey: XmlTag? = null
        for (child in dict.subTags) {
            if (child.name == "key") {
                expectKey?.let {
                    holder.registerProblem(it, "Key '${it.value.trimmedText}' has no value", ProblemHighlightType.GENERIC_ERROR_OR_WARNING)
                }
                expectKey = child
                val name = child.value.trimmedText
                val first = seen.putIfAbsent(name, child)
                if (first != null) {
                    holder.registerProblem(
                        child, "Duplicate key '$name'",
                        ProblemHighlightType.GENERIC_ERROR_OR_WARNING, RemoveEntryFix(),
                    )
                }
            } else if (child.name in PlistPsi.VALUE_TAGS) {
                if (expectKey == null) {
                    holder.registerProblem(child, "Value without a preceding <key>", ProblemHighlightType.GENERIC_ERROR_OR_WARNING)
                }
                expectKey = null
            }
        }
        expectKey?.let {
            holder.registerProblem(it, "Key '${it.value.trimmedText}' has no value", ProblemHighlightType.GENERIC_ERROR_OR_WARNING)
        }
    }

    private fun checkScalar(tag: XmlTag, holder: ProblemsHolder) {
        val text = tag.value.trimmedText
        val problem = try {
            when (tag.name) {
                "integer" -> XmlPlistCodec.parseInteger(text).let { null }
                "real" -> XmlPlistCodec.parseReal(text).let { null }
                "date" -> XmlPlistCodec.parseDate(text).let { null }
                "data" -> {
                    Base64.getMimeDecoder().decode(text.filterNot { it.isWhitespace() })
                    null
                }
                else -> null
            }
        } catch (e: PlistFormatException) {
            e.message
        } catch (e: IllegalArgumentException) {
            "Invalid base64 data"
        }
        if (problem != null) holder.registerProblem(tag, problem, ProblemHighlightType.GENERIC_ERROR_OR_WARNING)
    }

    /** Removes a <key> together with its value. */
    private class RemoveEntryFix : LocalQuickFix {
        override fun getFamilyName() = "Remove entry"

        override fun applyFix(project: Project, descriptor: ProblemDescriptor) {
            val key = descriptor.psiElement as? XmlTag ?: return
            val value = PlistPsi.nextSiblingTag(key)?.takeIf { it.name in PlistPsi.VALUE_TAGS }
            value?.delete()
            key.delete()
        }
    }
}
