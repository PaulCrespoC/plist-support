package com.devstdio.plist.editor

import com.devstdio.plist.model.*
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.JBColor
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.ToolbarDecorator
import com.intellij.ui.components.JBLabel
import com.intellij.ui.treeStructure.treetable.ListTreeTableModelOnColumns
import com.intellij.ui.treeStructure.treetable.TreeTable
import com.intellij.ui.treeStructure.treetable.TreeTableModel
import com.intellij.util.Alarm
import com.intellij.util.ui.ColumnInfo
import java.awt.BorderLayout
import java.beans.PropertyChangeListener
import javax.swing.DefaultCellEditor
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JTree
import javax.swing.table.TableCellEditor
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.TreePath

/** Xcode-style Key / Type / Value table, kept in sync with the XML [document]. */
class PlistDesignEditor(
    private val project: Project,
    private val document: Document,
) : UserDataHolderBase(), FileEditor {

    /** One row of the tree. [path] addresses the node from the root (see [PlistDocumentMutator]). */
    private class Row(val label: String, val value: PlistValue, val path: List<Int>, val inDict: Boolean)

    private val mutator = PlistDocumentMutator(project, document)
    private val alarm = Alarm(Alarm.ThreadToUse.SWING_THREAD, this)
    private var valid = true
    private var pendingSelection: List<Int>? = null
    private var loadedStamp = -1L

    private val root = DefaultMutableTreeNode(Row("Root", PlistDict(emptyList()), emptyList(), false))

    private fun row(node: Any?): Row = (node as DefaultMutableTreeNode).userObject as Row

    private val keyColumn = object : ColumnInfo<DefaultMutableTreeNode, String>("Key") {
        override fun valueOf(item: DefaultMutableTreeNode) = row(item).label
        override fun getColumnClass(): Class<*> = TreeTableModel::class.java
    }

    private val typeColumn = object : ColumnInfo<DefaultMutableTreeNode, String>("Type") {
        override fun valueOf(item: DefaultMutableTreeNode) = displayType(row(item).value)
        override fun isCellEditable(item: DefaultMutableTreeNode) = valid
        override fun setValue(item: DefaultMutableTreeNode, value: String) {
            val r = row(item)
            if (isFresh() && value != displayType(r.value)) mutator.changeType(r.path, r.value, value)
        }
    }

    private val valueColumn = object : ColumnInfo<DefaultMutableTreeNode, String>("Value") {
        override fun valueOf(item: DefaultMutableTreeNode) = displayValue(row(item).value)
        override fun isCellEditable(item: DefaultMutableTreeNode) =
            valid && row(item).value.let { it !is PlistDict && it !is PlistArray && it !is PlistData && it !is PlistUid }

        override fun setValue(item: DefaultMutableTreeNode, value: String) {
            val r = row(item)
            val updated: PlistValue = when (r.value) {
                is PlistString -> PlistString(value)
                is PlistBool -> PlistBool(value.equals("YES", ignoreCase = true))
                is PlistDate -> runCatching { PlistDate(XmlPlistCodec.parseDate(value.trim())) }.getOrNull() ?: return
                else -> PlistDocumentMutator.parseNumber(value) ?: return
            }
            if (updated != r.value && isFresh()) mutator.setValue(r.path, updated)
        }
    }

    private val model = ListTreeTableModelOnColumns(root, arrayOf(keyColumn, typeColumn, valueColumn))

    private val table = object : TreeTable(model) {
        override fun getCellEditor(row: Int, column: Int): TableCellEditor? {
            val node = tree.getPathForRow(row)?.lastPathComponent
            val r = (node as? DefaultMutableTreeNode)?.userObject as? Row ?: return super.getCellEditor(row, column)
            return when {
                column == 1 -> DefaultCellEditor(JComboBox(PlistDocumentMutator.TYPES.toTypedArray()))
                column == 2 && r.value is PlistBool -> DefaultCellEditor(JComboBox(arrayOf("YES", "NO")))
                else -> super.getCellEditor(row, column)
            }
        }
    }

    private val errorLabel = JBLabel().apply {
        foreground = JBColor.RED
        isVisible = false
        border = javax.swing.BorderFactory.createEmptyBorder(4, 8, 4, 8)
    }

    private val component: JComponent = JPanel(BorderLayout()).apply {
        table.setRootVisible(true)
        table.tree.showsRootHandles = true
        table.tree.cellRenderer = object : ColoredTreeCellRenderer() {
            override fun customizeCellRenderer(
                tree: JTree, value: Any?, selected: Boolean, expanded: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean,
            ) {
                val r = (value as? DefaultMutableTreeNode)?.userObject as? Row ?: return
                append(r.label, if (r.path.isEmpty()) SimpleTextAttributes.GRAYED_ATTRIBUTES else SimpleTextAttributes.REGULAR_ATTRIBUTES)
            }
        }
        table.columnModel.getColumn(0).preferredWidth = 280
        table.columnModel.getColumn(1).preferredWidth = 110
        table.columnModel.getColumn(2).preferredWidth = 360

        val decorated = ToolbarDecorator.createDecorator(table)
            .disableUpDownActions()
            .setAddAction { addNode() }
            .setRemoveAction { removeNode() }
            .addExtraAction(object : DumbAwareAction("Rename Key", null, AllIcons.Actions.Edit) {
                override fun getActionUpdateThread() = ActionUpdateThread.EDT
                override fun update(e: AnActionEvent) {
                    e.presentation.isEnabled = valid && selectedRow()?.inDict == true
                }
                override fun actionPerformed(e: AnActionEvent) = renameKey()
            })
            .createPanel()
        add(errorLabel, BorderLayout.NORTH)
        add(decorated, BorderLayout.CENTER)
    }

    init {
        document.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) = scheduleReload()
        }, this)
        reload()
    }

    // ------------------------------------------------------------------ model <-> tree

    private fun scheduleReload() {
        alarm.cancelAllRequests()
        alarm.addRequest({ reload() }, 250)
    }

    private fun reload() {
        if (table.isEditing) {
            scheduleReload()
            return
        }
        val parsed = try {
            XmlPlistCodec.decode(document.text)
        } catch (e: PlistFormatException) {
            valid = false
            errorLabel.text = "Cannot show table: ${e.message}"
            errorLabel.isVisible = true
            return
        }
        valid = true
        loadedStamp = document.modificationStamp
        errorLabel.isVisible = false

        val expanded = collectExpanded()
        val selected = pendingSelection ?: table.selectedRow.takeIf { it >= 0 }?.let { row(table.tree.getPathForRow(it)?.lastPathComponent).path }
        pendingSelection = null

        root.removeAllChildren()
        root.userObject = Row("Root", parsed, emptyList(), false)
        fill(root, parsed, emptyList())
        model.reload()

        expandMatching(root, expanded)
        table.tree.expandPath(TreePath(root.path))
        selected?.let { selectPath(it) }
    }

    private fun fill(parent: DefaultMutableTreeNode, value: PlistValue, path: List<Int>) {
        when (value) {
            is PlistDict -> value.entries.forEachIndexed { i, (k, v) ->
                val node = DefaultMutableTreeNode(Row(k, v, path + i, true))
                parent.add(node)
                fill(node, v, path + i)
            }
            is PlistArray -> value.items.forEachIndexed { i, v ->
                val node = DefaultMutableTreeNode(Row("Item $i", v, path + i, false))
                parent.add(node)
                fill(node, v, path + i)
            }
            else -> {}
        }
    }

    private fun collectExpanded(): Set<List<Int>> {
        val result = HashSet<List<Int>>()
        val e = table.tree.getExpandedDescendants(TreePath(root.path)) ?: return result
        while (e.hasMoreElements()) result += row(e.nextElement().lastPathComponent).path
        return result
    }

    private fun expandMatching(node: DefaultMutableTreeNode, paths: Set<List<Int>>) {
        if (row(node).path in paths) table.tree.expandPath(TreePath(node.path))
        for (child in node.children()) expandMatching(child as DefaultMutableTreeNode, paths)
    }

    private fun findNode(node: DefaultMutableTreeNode, path: List<Int>): DefaultMutableTreeNode? {
        if (row(node).path == path) return node
        for (child in node.children()) findNode(child as DefaultMutableTreeNode, path)?.let { return it }
        return null
    }

    private fun selectPath(path: List<Int>) {
        val node = findNode(root, path) ?: return
        val treePath = TreePath(node.path)
        table.tree.expandPath(TreePath((node.parent as? DefaultMutableTreeNode ?: node).path))
        val r = table.tree.getRowForPath(treePath)
        if (r >= 0) table.selectionModel.setSelectionInterval(r, r)
    }

    private fun selectedRow(): Row? =
        table.selectedRow.takeIf { it >= 0 }?.let { row(table.tree.getPathForRow(it)?.lastPathComponent) }

    // ------------------------------------------------------------------ actions

    /** The rows reflect an older text: refresh and drop the action rather than edit the wrong node. */
    private fun isFresh(): Boolean {
        if (loadedStamp == document.modificationStamp) return true
        alarm.cancelAllRequests()
        reload()
        return false
    }

    private fun addNode() {
        if (!valid || !isFresh()) return
        val target = selectedRow() ?: row(root)
        mutator.add(target.path)?.let { pendingSelection = it }
    }

    private fun removeNode() {
        val r = selectedRow() ?: return
        if (!valid || r.path.isEmpty() || !isFresh()) return
        mutator.delete(r.path)
    }

    private fun renameKey() {
        val r = selectedRow() ?: return
        if (!r.inDict || !isFresh()) return
        val name = Messages.showInputDialog(project, "Key:", "Rename Key", null, r.label, null) ?: return
        if (name != r.label && name.isNotEmpty()) mutator.setKey(r.path, name)
    }

    private fun displayType(v: PlistValue) = when (v) {
        is PlistReal, is PlistInteger -> "Number"
        is PlistUid -> "Number"
        else -> v.typeName
    }

    private fun displayValue(v: PlistValue): String = when (v) {
        is PlistString -> v.value
        is PlistInteger -> v.value.toString()
        is PlistReal -> v.value.toString()
        is PlistBool -> if (v.value) "YES" else "NO"
        is PlistDate -> v.value.toString()
        is PlistData -> "<${v.bytes.size} bytes>"
        is PlistUid -> v.value.toString()
        is PlistArray -> "(${v.items.size} ${if (v.items.size == 1) "item" else "items"})"
        is PlistDict -> "(${v.entries.size} ${if (v.entries.size == 1) "item" else "items"})"
    }

    // ------------------------------------------------------------------ FileEditor

    override fun getComponent(): JComponent = component
    override fun getPreferredFocusedComponent(): JComponent = table
    override fun getName() = "Table"
    override fun setState(state: FileEditorState) {}
    override fun isModified() = false
    override fun isValid() = true
    override fun addPropertyChangeListener(listener: PropertyChangeListener) {}
    override fun removePropertyChangeListener(listener: PropertyChangeListener) {}
    override fun dispose() {}
}
