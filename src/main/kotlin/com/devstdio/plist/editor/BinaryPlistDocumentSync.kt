package com.devstdio.plist.editor

import com.devstdio.plist.model.BinaryPlistCodec
import com.devstdio.plist.model.PlistCodec
import com.devstdio.plist.model.PlistFormatException
import com.devstdio.plist.model.XmlPlistCodec
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.testFramework.LightVirtualFile
import com.intellij.util.Alarm

/**
 * Presents a binary plist as an editable XML document and writes edits back to the original file as binary.
 *
 * The XML lives in a [LightVirtualFile], so every XML feature (highlighting, completion, inspections) works on it.
 * Invalid XML is never written: the last valid binary content stays on disk until the text parses again.
 */
class BinaryPlistDocumentSync private constructor(
    private val project: Project,
    private val original: VirtualFile,
    val light: LightVirtualFile,
    val document: Document,
    parent: Disposable,
) : Disposable {
    private val alarm = Alarm(Alarm.ThreadToUse.SWING_THREAD, this)
    private var lastWritten: ByteArray? = original.contentsToByteArray()
    private var writing = false
    private var reloading = false

    /** True once the user changed the text; only then is the original rewritten (opening and closing never touches it). */
    private var dirty = false

    init {
        com.intellij.openapi.util.Disposer.register(parent, this)
        document.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) {
                if (reloading) return
                dirty = true
                schedule()
            }
        }, this)
        ApplicationManager.getApplication().messageBus.connect(this).subscribe(
            VirtualFileManager.VFS_CHANGES,
            object : BulkFileListener {
                override fun after(events: List<VFileEvent>) {
                    if (writing) return
                    if (events.any { it is VFileContentChangeEvent && it.file == original }) reloadFromDisk()
                }
            },
        )
    }

    private fun schedule() {
        alarm.cancelAllRequests()
        alarm.addRequest({ flush() }, 600)
    }

    /** Writes the document to the original file when it parses. Returns false when the text is invalid. */
    fun flush(): Boolean {
        alarm.cancelAllRequests()
        if (!dirty) return true
        val bytes = try {
            BinaryPlistCodec.encode(PlistCodec.restoreUids(XmlPlistCodec.decode(document.text)))
        } catch (e: PlistFormatException) {
            return false
        }
        if (bytes.contentEquals(lastWritten)) {
            dirty = false
            return true
        }
        if (!original.isValid || !original.isWritable) return false
        writing = true
        try {
            ApplicationManager.getApplication().runWriteAction { original.setBinaryContent(bytes) }
            lastWritten = bytes
            dirty = false
        } catch (e: Exception) {
            logger<BinaryPlistDocumentSync>().warn("Cannot write ${original.path}", e)
            return false
        } finally {
            writing = false
        }
        return true
    }

    private fun reloadFromDisk() {
        val bytes = try { original.contentsToByteArray() } catch (_: Exception) { return }
        if (bytes.contentEquals(lastWritten)) return
        val xml = try { XmlPlistCodec.encode(PlistCodec.decode(bytes), fractionalDates = true) } catch (_: PlistFormatException) { return }
        ApplicationManager.getApplication().invokeLater {
            // Unsaved edits win over an external change; they are written on the next flush.
            if (dirty || bytes.contentEquals(lastWritten)) return@invokeLater
            lastWritten = bytes
            reloading = true
            try {
                WriteCommandAction.runWriteCommandAction(project) { document.setText(xml) }
            } finally {
                reloading = false
            }
        }
    }

    override fun dispose() {
        flush()
    }

    companion object {
        /** Returns null when the file cannot be decoded; callers then show the error instead. */
        fun create(project: Project, original: VirtualFile, parent: Disposable): Result<BinaryPlistDocumentSync> = runCatching {
            val xml = XmlPlistCodec.encode(BinaryPlistCodec.decode(original.contentsToByteArray()), fractionalDates = true)
            val xmlType = FileTypeManager.getInstance().getFileTypeByExtension("xml")
            val light = LightVirtualFile(original.name, xmlType, xml).apply { isWritable = original.isWritable }
            val doc = FileDocumentManager.getInstance().getDocument(light)
                ?: error("No document for ${original.name}")
            BinaryPlistDocumentSync(project, original, light, doc, parent)
        }
    }
}
