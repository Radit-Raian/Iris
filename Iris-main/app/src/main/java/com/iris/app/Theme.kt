package com.iris.app

import android.graphics.Color
import android.graphics.drawable.GradientDrawable

/** The app's colours, taken from the iris icon. */
object Theme {
    val ink = Color.rgb(22, 15, 28)
    val plum = Color.rgb(58, 36, 74)
    val blush = Color.rgb(252, 242, 236)
    val gold = Color.rgb(240, 196, 100)
    val violet = Color.rgb(172, 128, 240)
    val glass = Color.argb(215, 28, 19, 36)
    val edge = Color.argb(60, 244, 234, 233)

    fun background() = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(plum, ink))

    fun round(fill: Int, radius: Float, stroke: Int = edge) = GradientDrawable().apply {
        setColor(fill); cornerRadius = radius; setStroke(2, stroke)
    }
}
