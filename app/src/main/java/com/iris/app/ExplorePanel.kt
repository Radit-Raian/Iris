package com.iris.app

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Nearby place search entry point shown from the Explore destination. */
object ExplorePanel {
    fun show(activity: Activity, onSearch: (String) -> Unit) {
        val dp = activity.resources.displayMetrics.density
        fun px(value: Int) = (value * dp).toInt()
        val medium = Typeface.createFromAsset(activity.assets, "fonts/jost_medium.ttf")
        val bold = Typeface.createFromAsset(activity.assets, "fonts/jost_bold.ttf")
        val dialog = Dialog(activity, android.R.style.Theme_Material_NoActionBar)
        val page = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(px(20), px(26), px(20), px(16))
            background = Theme.background()
        }
        fun label(value: String, size: Float, typeface: Typeface, color: Int) = TextView(activity).apply {
            text = value; textSize = size; setTextColor(color); this.typeface = typeface
        }
        page.addView(label("Explore nearby", 28f, bold, Theme.blush))
        page.addView(label("Find places around you and open their details here.", 14f, medium, Theme.gold).apply {
            setPadding(0, px(5), 0, px(18))
        })
        val query = EditText(activity).apply {
            hint = "Search places nearby"; setSingleLine(); textSize = 16f; typeface = medium
            setTextColor(Theme.blush); setHintTextColor(Color.LTGRAY)
            background = Theme.round(Theme.glass, 24 * dp)
            setPadding(px(18), px(14), px(18), px(14))
        }
        page.addView(query, LinearLayout.LayoutParams(-1, -2))
        val find = Button(activity).apply {
            text = "Find nearby"; isAllCaps = false; typeface = bold; setTextColor(Theme.ink)
            background = Theme.round(Theme.blush, 28 * dp)
            setOnClickListener { submit(query.text.toString(), dialog, onSearch) }
        }
        page.addView(find, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10) })
        page.addView(label("Popular nearby", 17f, bold, Theme.blush).apply {
            setPadding(0, px(22), 0, px(10))
        })
        val categories = listOf("Restaurants", "Cafes", "Parks", "Hospitals", "Pharmacies", "Banks", "Museums", "Shops")
        categories.chunked(2).forEach { rowItems ->
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            rowItems.forEach { name ->
                val button = Button(activity).apply {
                    text = name; isAllCaps = false; typeface = medium; setTextColor(Theme.blush)
                    background = Theme.round(Theme.glass, 24 * dp)
                    setOnClickListener { submit(name, dialog, onSearch) }
                }
                row.addView(button, LinearLayout.LayoutParams(0, -2, 1f).apply {
                    setMargins(px(3), px(3), px(3), px(3))
                })
            }
            page.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        page.addView(label("IRIS uses your location to find nearby places. Results open as expandable cards.",
            13f, medium, Color.LTGRAY).apply { setPadding(0, px(18), 0, px(12)) })
        page.addView(Button(activity).apply {
            text = "Back to camera"; isAllCaps = false; typeface = medium; setTextColor(Theme.blush)
            background = Theme.round(Theme.glass, 28 * dp)
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(-1, -2))
        dialog.setContentView(ScrollView(activity).apply { addView(page) })
        dialog.show()
    }

    private fun submit(query: String, dialog: Dialog, onSearch: (String) -> Unit) {
        if (query.isBlank()) return
        dialog.dismiss()
        onSearch(query.trim())
    }
}
