package com.arch.browser.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.arch.browser.R
import com.arch.browser.databinding.ActivityListBinding
import com.arch.browser.databinding.ItemTabBinding

/** A screen that is a title bar, an optional filter box and rows. */
abstract class ListScreen(
    @StringRes private val title: Int,
    @StringRes private val empty: Int,
    private val searchable: Boolean = false,
    /** Show whole lines (source code, logs) instead of one line per row. */
    private val wrap: Boolean = false,
) : AppCompatActivity() {

    class Row(
        val title: String,
        val detail: String = "",
        @DrawableRes val icon: Int = 0,
        @DrawableRes val button: Int = 0,
        @StringRes val buttonLabel: Int = 0,
        val onButton: () -> Unit = {},
        val onLong: (() -> Unit)? = null,
        val onClick: (() -> Unit)? = null,
    )

    protected lateinit var binding: ActivityListBinding
    private var all: List<Row> = emptyList()
    private var shown: List<Row> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityListBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(0, bars.top, 0, bars.bottom)
            insets
        }
        binding.back.setOnClickListener { finish() }
        binding.title.setText(title)
        binding.empty.setText(empty)
        binding.filter.visibility = if (searchable) View.VISIBLE else View.GONE
        binding.filter.doAfterTextChanged { filter() }
        binding.list.layoutManager = LinearLayoutManager(this)
        binding.list.adapter = adapter
    }

    protected fun show(rows: List<Row>) {
        all = rows
        filter()
    }

    private fun filter() {
        val before = shown.size
        val query = binding.filter.text.toString().trim()
        shown = if (query.isEmpty()) all else all.filter {
            it.title.contains(query, ignoreCase = true) || it.detail.contains(query, ignoreCase = true)
        }
        binding.empty.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        // With a payload the rows are refilled in place, so a touch in progress survives.
        if (shown.size == before) adapter.notifyItemRangeChanged(0, before, Unit) else adapter.notifyDataSetChanged()
    }

    /** Add a button to the title bar. */
    protected fun button(@DrawableRes icon: Int, @StringRes label: Int, run: () -> Unit) {
        val size = (48 * resources.displayMetrics.density).toInt()
        binding.buttons.addView(
            ImageButton(this).apply {
                setImageResource(icon)
                setBackgroundResource(R.drawable.ripple_icon)
                contentDescription = getString(label)
                setOnClickListener { run() }
            },
            LinearLayout.LayoutParams(size, size),
        )
    }

    private class RowHolder(val b: ItemTabBinding) : RecyclerView.ViewHolder(b.root)

    private val adapter = object : RecyclerView.Adapter<RowHolder>() {
        override fun getItemCount() = shown.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            RowHolder(ItemTabBinding.inflate(LayoutInflater.from(parent.context), parent, false)).apply {
                if (wrap) {
                    b.tvTabTitle.maxLines = Int.MAX_VALUE
                    b.tvTabTitle.textSize = 13f
                    b.tvTabTitle.typeface = android.graphics.Typeface.MONOSPACE
                    b.root.minimumHeight = 0
                }
            }

        override fun onBindViewHolder(holder: RowHolder, position: Int) {
            val row = shown[position]
            val b = holder.b
            b.site.root.visibility = if (row.icon == 0) View.GONE else View.VISIBLE
            if (row.icon != 0) b.site.favicon.setImageResource(row.icon)
            b.tvTabTitle.text = row.title
            b.tvTabUrl.text = row.detail
            b.tvTabUrl.maxLines = row.detail.count { it == '\n' } + 1
            b.tvTabUrl.visibility = if (row.detail.isEmpty()) View.GONE else View.VISIBLE
            b.btnTabClose.visibility = if (row.button == 0) View.GONE else View.VISIBLE
            if (row.button != 0) {
                b.btnTabClose.setImageResource(row.button)
                b.btnTabClose.contentDescription = getString(row.buttonLabel)
                b.btnTabClose.setOnClickListener { row.onButton() }
            }
            b.root.setOnClickListener { row.onClick?.invoke() }
            b.root.setOnLongClickListener { row.onLong?.invoke(); row.onLong != null }
            b.root.isClickable = row.onClick != null
        }
    }
}
