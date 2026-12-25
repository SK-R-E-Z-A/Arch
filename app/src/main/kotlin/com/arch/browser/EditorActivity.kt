package com.arch.browser

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.addCallback
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.arch.browser.databinding.ActivityEditorBinding
import com.arch.browser.ui.confirm

/** Full-screen plain text editor for scripts, styles and rules. */
class EditorActivity : AppCompatActivity() {

    private var request: Request? = null
    private lateinit var b: ActivityEditorBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val request = current ?: return finish() // the process was restarted; nobody is waiting any more
        this.request = request
        b = ActivityEditorBinding.inflate(layoutInflater)
        setContentView(b.root)
        ViewCompat.setOnApplyWindowInsetsListener(b.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(0, bars.top, 0, bars.bottom)
            insets
        }
        b.title.setText(request.title)
        b.help.setText(request.help)
        b.text.setText(request.draft)
        b.text.setSelection(request.cursor)
        val leave = {
            if (b.text.text.toString() == request.text) finish()
            else confirm(getString(R.string.discard), getString(R.string.discard_message), R.string.discard) { finish() }
        }
        b.back.setOnClickListener { leave() }
        onBackPressedDispatcher.addCallback(this) { leave() }
        b.save.setOnClickListener {
            request.save(b.text.text.toString())
            finish()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // Kept here, not in the Bundle, which must stay under about 1 MB.
        request?.let {
            it.draft = b.text.text.toString()
            it.cursor = b.text.selectionStart.coerceAtLeast(0)
        }
    }

    override fun onDestroy() {
        // A late onDestroy must not clear the request of an editor opened since.
        if (isFinishing && current === request) current = null
        super.onDestroy()
    }

    private class Request(val title: Int, val help: Int, val text: String, val save: (String) -> Unit) {
        var draft = text
        var cursor = 0
    }

    companion object {
        // Handed over in memory: a script can be larger than an Intent may carry.
        private var current: Request? = null

        /** [save] must not touch the calling Activity: it may be gone by then. */
        fun open(context: Context, @StringRes title: Int, @StringRes help: Int, text: String, save: (String) -> Unit) {
            current = Request(title, help, text, save)
            context.startActivity(Intent(context, EditorActivity::class.java))
        }
    }
}
