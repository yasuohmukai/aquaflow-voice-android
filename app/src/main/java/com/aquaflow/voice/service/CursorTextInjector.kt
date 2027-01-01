package com.aquaflow.voice.service

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay

/**
 * Finds the active editable text field across native Views, Jetpack Compose, and Chrome/WebViews,
 * and injects dictated text directly at the current cursor selection.
 */
class CursorTextInjector(private val service: AccessibilityService) {

    private val clipboardManager =
        service.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    fun hasFocusedEditableNode(): Boolean {
        return findTargetEditableNode() != null
    }

    fun detectActivePackageName(): String? {
        val focused = findTargetEditableNode()
        if (focused?.packageName != null) {
            return focused.packageName.toString()
        }
        return service.rootInActiveWindow?.packageName?.toString()
    }

    /**
     * Inserts [text] into the currently focused cursor position.
     * Returns true if directly inserted into an input field, or false if copied to clipboard only.
     */
    suspend fun insertTextAtCursor(text: String): Boolean {
        if (text.isEmpty()) return false

        val targetNode = findTargetEditableNode()
        val previousClip = try {
            clipboardManager.primaryClip
        } catch (_: Exception) {
            null
        }

        // Set text onto clipboard (needed both for ACTION_PASTE and clipboard fallback)
        clipboardManager.setPrimaryClip(ClipData.newPlainText("AquaFlow Voice", text))

        if (targetNode == null) {
            return false
        }

        // Strategy 1: ACTION_PASTE — inserts accurately at cursor inside WebViews, Slack, Notion,
        // LINE, Compose TextFields, and standard EditTexts while preserving Undo history.
        val supportsPaste = targetNode.actionList.any {
            it.id == AccessibilityNodeInfo.ACTION_PASTE
        }
        if (supportsPaste && targetNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
            restoreClipboardLater(previousClip)
            return true
        }

        // Strategy 2: Selection-aware ACTION_SET_TEXT (respecting isShowingHintText!)
        val injectedViaSetText = injectViaSelectionAwareSetText(targetNode, text)
        if (injectedViaSetText) {
            restoreClipboardLater(previousClip)
            return true
        }

        // Fallback: leave text on clipboard so user can tap Paste immediately
        return false
    }

    private fun injectViaSelectionAwareSetText(
        node: AccessibilityNodeInfo,
        insertText: String
    ): Boolean {
        val currentText = if (node.isShowingHintText) {
            ""
        } else {
            node.text?.toString().orEmpty()
        }

        val rawStart = node.textSelectionStart
        val rawEnd = node.textSelectionEnd

        val selStart = if (rawStart in 0..currentText.length) rawStart else currentText.length
        val selEnd = if (rawEnd in selStart..currentText.length) rawEnd else selStart

        val updatedText = buildString(currentText.length + insertText.length) {
            append(currentText, 0, selStart)
            append(insertText)
            append(currentText, selEnd, currentText.length)
        }

        val setArgs = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                updatedText
            )
        }
        val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setArgs)
        if (ok) {
            val newCursor = (selStart + insertText.length).coerceAtMost(updatedText.length)
            val selArgs = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, newCursor)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, newCursor)
            }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
        }
        return ok
    }

    private suspend fun restoreClipboardLater(previousClip: ClipData?) {
        if (previousClip == null) return
        delay(420L)
        try {
            clipboardManager.setPrimaryClip(previousClip)
        } catch (_: Exception) {
        }
    }

    private fun findTargetEditableNode(): AccessibilityNodeInfo? {
        // 1. Direct FOCUS_INPUT lookup on active window
        val root = service.rootInActiveWindow
        val directFocus = root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (directFocus != null && isUsableEditable(directFocus)) {
            return directFocus
        }

        // 2. Tree search on active window (handles Compose / WebView custom editable nodes)
        if (root != null) {
            val foundInRoot = searchFocusedEditable(root, depth = 0)
            if (foundInRoot != null) return foundInRoot
        }

        // 3. Multi-window lookup (split-screen / floating apps)
        val windows = try {
            service.windows
        } catch (_: Exception) {
            null
        }
        if (windows != null) {
            for (window in windows) {
                val winRoot = window.root ?: continue
                val focus = winRoot.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                if (focus != null && isUsableEditable(focus)) return focus
                val searched = searchFocusedEditable(winRoot, depth = 0)
                if (searched != null) return searched
            }
        }

        return null
    }

    private fun searchFocusedEditable(
        node: AccessibilityNodeInfo,
        depth: Int
    ): AccessibilityNodeInfo? {
        if (depth > 28) return null
        if (node.isFocused && isUsableEditable(node)) {
            return node
        }
        val count = node.childCount
        for (i in 0 until count) {
            val child = node.getChild(i) ?: continue
            val match = searchFocusedEditable(child, depth + 1)
            if (match != null) return match
        }
        return null
    }

    private fun isUsableEditable(node: AccessibilityNodeInfo): Boolean {
        if (node.isEditable) return true
        val cls = node.className?.toString().orEmpty()
        if (cls.contains("EditText", ignoreCase = true)) return true
        return node.actionList.any {
            it.id == AccessibilityNodeInfo.ACTION_SET_TEXT ||
                it.id == AccessibilityNodeInfo.ACTION_PASTE
        }
    }
}
