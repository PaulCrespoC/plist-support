package com.devstdio.plist.editor

import com.devstdio.plist.xml.PlistUtil
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.TextEditorWithPreview
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile

/**
 * Opens plist files as `Text | Table`. XML plists use the platform text editor on the file itself; binary plists
 * use a text editor on a decoded XML copy that is written back as binary (see [BinaryPlistDocumentSync]).
 */
class PlistEditorProvider : FileEditorProvider, DumbAware {
    override fun accept(project: Project, file: VirtualFile): Boolean =
        file !is LightVirtualFile && PlistUtil.sniff(file) != PlistUtil.Kind.OTHER

    override fun createEditor(project: Project, file: VirtualFile): FileEditor {
        val textEditor: TextEditor
        if (PlistUtil.sniff(file) == PlistUtil.Kind.BINARY) {
            val holder = Disposer.newDisposable("plist-binary-holder")
            val sync = BinaryPlistDocumentSync.create(project, file, holder)
            textEditor = if (sync.isSuccess) {
                TextEditorProvider.getInstance().createEditor(project, sync.getOrThrow().light) as TextEditor
            } else {
                val msg = "<!-- Cannot decode this binary plist: ${sync.exceptionOrNull()?.message} -->"
                val xml = FileTypeManager.getInstance().getFileTypeByExtension("xml")
                val broken = LightVirtualFile(file.name, xml, msg).apply { isWritable = false }
                TextEditorProvider.getInstance().createEditor(project, broken) as TextEditor
            }
            // The sync lives exactly as long as the editor and flushes pending edits when it closes.
            Disposer.register(textEditor, holder)
        } else {
            textEditor = TextEditorProvider.getInstance().createEditor(project, file) as TextEditor
        }
        val design = PlistDesignEditor(project, textEditor.editor.document)
        return PlistEditorWithPreview(textEditor, design)
    }

    override fun getEditorTypeId() = "plist-editor"

    override fun getPolicy() = FileEditorPolicy.HIDE_DEFAULT_EDITOR
}

private class PlistEditorWithPreview(editor: TextEditor, preview: FileEditor) :
    TextEditorWithPreview(editor, preview, "Plist Editor")
