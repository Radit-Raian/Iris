package com.iris.app

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** Opening screen: Iri's animated flower/orb identity and a context-aware spoken greeting. */
object Welcome {
    fun greeting(saved: Int): String = Assistant.greeting(saved)

    fun show(activity: Activity, root: FrameLayout, message: String, onBegin: () -> Unit) {
        val dp = activity.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        val bold = Typeface.createFromAsset(activity.assets, "fonts/jost_bold.ttf")
        val medium = Typeface.createFromAsset(activity.assets, "fonts/jost_medium.ttf")
        fun words(s: String, size: Float, face: Typeface, colour: Int) = TextView(activity).apply {
            text = s; textSize = size; typeface = face; setTextColor(colour); gravity = Gravity.CENTER
        }

        val page = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = Theme.background()
            setPadding(px(32), px(32), px(32), px(32))
            isClickable = true
        }
        val title = words("IRIS", 44f, bold, Theme.blush).apply { letterSpacing = 0.4f }
        val subtitle = words("See the world. Understand it.", 15f, medium, Theme.gold)
        val iri = IriView(activity).apply { state = IriView.State.SPEAKING }
        val hello = words(message, 18f, medium, Color.WHITE)
        val begin = words("Begin exploring", 18f, bold, Theme.ink).apply {
            background = Theme.round(Theme.blush, 40 * dp)
            setPadding(px(36), px(14), px(36), px(14))
        }

        page.addView(iri, LinearLayout.LayoutParams(px(176), px(176)))
        page.addView(title, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(10) })
        page.addView(subtitle)
        page.addView(hello, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(26) })
        page.addView(begin, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(32) })
        root.addView(page)

        listOf<View>(iri, title, subtitle, hello, begin).forEachIndexed { i, v ->
            v.alpha = 0f
            v.translationY = 24 * dp
            v.animate().alpha(1f).translationY(0f).setStartDelay(140L * i).setDuration(600).start()
        }
        begin.setOnClickListener {
            page.animate().alpha(0f).setDuration(450).withEndAction { root.removeView(page) }.start()
            onBegin()
        }
    }
}
