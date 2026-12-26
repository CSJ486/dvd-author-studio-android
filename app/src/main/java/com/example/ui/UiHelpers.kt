package com.example.ui

import android.content.Context
import android.util.TypedValue
import android.widget.ArrayAdapter
import android.widget.Spinner

object UiHelpers {
    fun resolveAttrColor(context: Context, attrRes: Int): Int {
        val tv = TypedValue()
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
