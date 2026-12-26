package com.example.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.Spinner
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.example.R
import com.example.domain.NavItem

class DrawerAdapter(
    private val items: List<NavItem>,
    private var selectedId: String,
    private val onClick: (NavItem) -> Unit
) : RecyclerView.Adapter<DrawerAdapter.VH>() {

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val icon: ImageView = view.findViewById(R.id.drawer_item_icon)
        val title: TextView = view.findViewById(R.id.drawer_item_title)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_drawer, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        val isSelected = item.id == selectedId
        val ctx = holder.itemView.context
        holder.title.setText(item.titleRes)
        holder.icon.setImageResource(item.iconRes)
        if (isSelected) {
            holder.itemView.setBackgroundColor(UiHelpers.resolveAttrColor(ctx, R.attr.appDrawerSelectedBg))
            holder.icon.setColorFilter(ContextCompat.getColor(ctx, R.color.md_primary))
            holder.title.setTextColor(ContextCompat.getColor(ctx, R.color.md_primary))
        } else {
            holder.itemView.setBackgroundResource(R.drawable.bg_ripple_rect)
            holder.icon.setColorFilter(UiHelpers.resolveAttrColor(ctx, R.attr.appTextSecondary))
            holder.title.setTextColor(UiHelpers.resolveAttrColor(ctx, R.attr.appTextPrimary))
        }
        holder.itemView.setOnClickListener { onClick(item) }
    }

    override fun getItemCount(): Int = items.size

    fun setSelected(id: String) {
        selectedId = id
        notifyDataSetChanged()
    }
}

object UiHelpers {
    fun resolveAttrColor(context: Context, attrRes: Int): Int {
        val tv = android.util.TypedValue()
        context.theme.resolveAttribute(attrRes, tv, true)
        return tv.data
    }

    fun bindSpinner(spinner: Spinner, arrayRes: Int, selectedIndex: Int = 0) {
        val adapter = ArrayAdapter.createFromResource(
            spinner.context,
            arrayRes,
            android.R.layout.simple_spinner_item
        )
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinner.adapter = adapter
        if (selectedIndex in 0 until adapter.count) {
            spinner.setSelection(selectedIndex)
        }
    }

    fun bindStringListSpinner(spinner: Spinner, items: List<String>, selectedIndex: Int = 0) {
        val adapter = ArrayAdapter(spinner.context, android.R.layout.simple_spinner_item, items)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinner.adapter = adapter
        if (selectedIndex in items.indices) {
            spinner.setSelection(selectedIndex)
        }
    }
}
