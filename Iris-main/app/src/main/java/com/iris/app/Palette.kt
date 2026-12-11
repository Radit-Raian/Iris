package com.iris.app

import android.graphics.Color

/** Every kind of object keeps its own colour. */
object Palette {
    private val colours = listOf(
        "#FFB84D", "#FF6F91", "#7CE0A3", "#5FD4FF", "#C792FF",
        "#FF8A5C", "#F4E26B", "#4FE3D0", "#FF9DE2", "#A8E063", "#8FA8FF", "#FF6B6B"
    ).map { Color.parseColor(it) }
    private val fixed = listOf("laptop", "clock", "bottle", "cup", "book", "mouse",
        "chair", "keyboard", "cell phone", "tv", "banana", "backpack")

    fun of(name: String): Int {
        val i = fixed.indexOf(name)
        return colours[if (i >= 0) i else Math.floorMod(name.hashCode(), colours.size)]
    }

    fun alpha(colour: Int, a: Int) =
        Color.argb(a, Color.red(colour), Color.green(colour), Color.blue(colour))
}
