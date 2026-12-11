package com.iris.app

/** Meanings for common printed equations. */
object Formulas {
    private val known = listOf(
        "f=ma" to "PHYSICS: Newton's second law. F = force, m = mass, a = acceleration.",
        "e=mc2" to "PHYSICS: Mass-energy. E = energy, m = mass, c = speed of light.",
        "v=ir" to "ELECTRONICS: Ohm's law. V = voltage, I = current, R = resistance.",
        "v=u+at" to "PHYSICS: v = final speed, u = initial speed, a = acceleration, t = time.",
        "pv=nrt" to "CHEMISTRY: Ideal gas law. P pressure, V volume, n moles, R gas constant, T temperature.",
        "a=πr2" to "MATHS: Area of a circle with radius r.",
        "a2+b2=c2" to "MATHS: Pythagoras. c is the longest side of a right triangle."
    )

    fun explain(text: String): String {
        val clean = text.lowercase().replace("²", "2").filterNot { it.isWhitespace() }
        return known.filter { clean.contains(it.first) }.joinToString("\n") { it.second }
    }
}
