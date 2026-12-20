package com.devstdio.plist

import com.devstdio.plist.editor.BinaryPlistDocumentSync
import com.devstdio.plist.editor.PlistDocumentMutator
import com.devstdio.plist.model.*
import com.devstdio.plist.xml.PlistUtil
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.io.File

class PlistEditingTest : BasePlatformTestCase() {
    private val source = """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
	<!-- keep me -->
	<key>name</key>
	<string>App</string>
	<key>flag</key>
	<true/>
	<key>list</key>
	<array>
		<string>a</string>
	</array>
	<key>empty</key>
	<dict/>
</dict>
</plist>
"""

    private fun mutator(): Pair<PlistDocumentMutator, com.intellij.openapi.editor.Document> {
        myFixture.configureByText("Info.plist", source)
        val doc = myFixture.editor.document
        return PlistDocumentMutator(project, doc) to doc
    }

    private fun parsed(text: String) = XmlPlistCodec.decode(text) as PlistDict

    fun testSetValueKeepsComments() {
        val (m, doc) = mutator()
        assertTrue(m.setValue(listOf(0), PlistString("New & <name>")))
        assertTrue(doc.text.contains("<!-- keep me -->"))
        assertEquals(PlistString("New & <name>"), parsed(doc.text)["name"])
    }

    fun testRenameKey() {
        val (m, doc) = mutator()
        assertTrue(m.setKey(listOf(1), "renamed"))
        assertNotNull(parsed(doc.text)["renamed"])
        assertNull(parsed(doc.text)["flag"])
    }

    fun testChangeTypeToString() {
        val (m, doc) = mutator()
        assertTrue(m.changeType(listOf(1), PlistBool(true), "String"))
        assertEquals(PlistString("true"), parsed(doc.text)["flag"])
    }

    fun testAddToArrayAndEmptyDict() {
        val (m, doc) = mutator()
        assertEquals(listOf(2, 1), m.add(listOf(2)))
        assertEquals(listOf(3, 0), m.add(listOf(3)))
        val result = parsed(doc.text)
        assertEquals(2, (result["list"] as PlistArray).items.size)
        assertEquals(1, (result["empty"] as PlistDict).entries.size)
    }

    fun testAddSiblingAfterScalar() {
        val (m, doc) = mutator()
        assertEquals(listOf(1), m.add(listOf(0)))
        assertEquals(5, parsed(doc.text).entries.size)
    }

    fun testMultilineStringKeepsExactText() {
        val (m, doc) = mutator()
        val value = PlistArray(listOf(PlistString("line1\nline2"), PlistDict(listOf("k" to PlistString("a\nb")))))
        assertTrue(m.setValue(listOf(2), value))
        assertEquals(value, parsed(doc.text)["list"])
    }

    fun testDelete() {
        val (m, doc) = mutator()
        assertTrue(m.delete(listOf(1)))
        val result = parsed(doc.text)
        assertNull(result["flag"])
        assertEquals(listOf("name", "list", "empty"), result.entries.map { it.first })
        assertTrue(doc.text.contains("<!-- keep me -->"))
    }

    fun testSniff() {
        assertEquals(PlistUtil.Kind.BINARY, PlistUtil.kindOf("bplist00".toByteArray() + ByteArray(40)))
        assertEquals(PlistUtil.Kind.XML, PlistUtil.kindOf("  <?xml".toByteArray()))
        assertEquals(PlistUtil.Kind.OTHER, PlistUtil.kindOf("{ a = b; }".toByteArray()))
    }

    fun testBinaryRoundTripThroughDocument() {
        val value = PlistDict(listOf("a" to PlistString("x"), "n" to PlistInteger(7)))
        val f = File(java.nio.file.Files.createTempDirectory("plist-test").toFile().apply { deleteOnExit() }, "bin.plist").apply { writeBytes(BinaryPlistCodec.encode(value)) }
        val vf = com.intellij.openapi.vfs.LocalFileSystem.getInstance().refreshAndFindFileByIoFile(f)!!

        val holder = Disposer.newDisposable()
        val sync = BinaryPlistDocumentSync.create(project, vf, holder).getOrThrow()
        assertEquals(value, XmlPlistCodec.decode(sync.document.text))

        com.intellij.openapi.command.WriteCommandAction.runWriteCommandAction(project) {
            sync.document.setText(sync.document.text.replace("<string>x</string>", "<string>changed</string>"))
        }
        assertTrue(sync.flush())
        Disposer.dispose(holder)

        val after = BinaryPlistCodec.decode(f.readBytes()) as PlistDict
        assertEquals(PlistString("changed"), after["a"])
        assertTrue(BinaryPlistCodec.isBinary(f.readBytes()))
    }

    fun testInvalidXmlIsNotWritten() {
        val value = PlistDict(listOf("a" to PlistString("x")))
        val f = File(java.nio.file.Files.createTempDirectory("plist-test").toFile().apply { deleteOnExit() }, "bin2.plist").apply { writeBytes(BinaryPlistCodec.encode(value)) }
        val original = f.readBytes()
        val vf = com.intellij.openapi.vfs.LocalFileSystem.getInstance().refreshAndFindFileByIoFile(f)!!
        val holder = Disposer.newDisposable()
        val sync = BinaryPlistDocumentSync.create(project, vf, holder).getOrThrow()
        com.intellij.openapi.command.WriteCommandAction.runWriteCommandAction(project) {
            sync.document.setText("<plist><dict><key>a</key></plist>")
        }
        assertFalse(sync.flush())
        Disposer.dispose(holder)
        assertTrue(original.contentEquals(f.readBytes()))
    }
}
