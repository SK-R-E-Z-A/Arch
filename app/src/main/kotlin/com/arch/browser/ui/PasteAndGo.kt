package com.arch.browser.ui

import android.content.ClipboardManager
import android.content.Context
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.widget.EditText
import com.arch.browser.R

/** Add "Paste and go" to the menu that a long press on this field opens. */
fun EditText.addPasteAndGo(go: (String) -> Unit) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val callback = object : ActionMode.Callback {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            // Looks at the type only: reading the text itself makes Android tell the user.
            if (clipboard.primaryClipDescription?.hasMimeType("text/*") == true) {
                menu.add(Menu.NONE, R.id.library_paste_and_go, Menu.NONE, R.string.library_paste_and_go)
            }
            return true
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            if (item.itemId != R.id.library_paste_and_go) return false
            val text = clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                .replace(Regex("\\s+"), " ").trim()
            mode.finish()
            if (text.isNotEmpty()) go(text)
            return true
        }

        override fun onDestroyActionMode(mode: ActionMode) = Unit
    }
    customSelectionActionModeCallback = callback
    customInsertionActionModeCallback = callback // an empty field has nothing to select
}
