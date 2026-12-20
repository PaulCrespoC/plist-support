package com.devstdio.plist.actions

import com.devstdio.plist.model.BinaryPlistCodec
import com.devstdio.plist.model.PlistCodec
import com.devstdio.plist.model.PlistFormat
import com.devstdio.plist.model.PlistFormatException
import com.devstdio.plist.model.XmlPlistCodec
import com.devstdio.plist.xml.PlistUtil
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.ui.Messages

abstract class ConvertPlistAction(private val target: PlistFormat) : AnAction(), DumbAware {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE)
        val kind = file?.let { if (it.isInLocalFileSystem) PlistUtil.sniff(it) else null }
        val visible = when (target) {
            PlistFormat.BINARY -> kind == PlistUtil.Kind.XML
            PlistFormat.XML -> kind == PlistUtil.Kind.BINARY
        }
        e.presentation.isEnabledAndVisible = visible
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        FileDocumentManager.getInstance().saveAllDocuments()

        // Close first: closing a binary plist flushes its pending edits, so the bytes read below are current.
        val manager = FileEditorManager.getInstance(project)
        val wasOpen = manager.isFileOpen(file)
        if (wasOpen) manager.closeFile(file)

        val bytes: ByteArray? = try {
            val model = PlistCodec.decode(file.contentsToByteArray())
            when (target) {
                PlistFormat.BINARY -> BinaryPlistCodec.encode(PlistCodec.restoreUids(model))
                PlistFormat.XML -> XmlPlistCodec.encode(model, fractionalDates = true).toByteArray(Charsets.UTF_8)
            }
        } catch (ex: PlistFormatException) {
            Messages.showErrorDialog(project, ex.message ?: "Invalid property list", "Convert Plist")
            null
        }
        if (bytes != null) {
            WriteCommandAction.runWriteCommandAction(project, "Convert Plist", null, Runnable {
                file.setBinaryContent(bytes)
            })
        }
        if (wasOpen) manager.openFile(file, true)
    }
}

class ConvertToBinaryPlistAction : ConvertPlistAction(PlistFormat.BINARY)

class ConvertToXmlPlistAction : ConvertPlistAction(PlistFormat.XML)
