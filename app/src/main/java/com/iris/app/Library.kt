package com.iris.app

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.text.format.DateFormat
import android.view.Gravity
import android.widget.*

/** Full-screen searchable list of saved cards, featuring Iri's flower/orb identity. */
object Library {
    fun show(activity: Activity, store: CardStore, query: String = "") {
        val dp = activity.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        val bold = Typeface.createFromAsset(activity.assets, "fonts/jost_bold.ttf")
        val medium = Typeface.createFromAsset(activity.assets, "fonts/jost_medium.ttf")
        fun words(s: String, size: Float, face: Typeface, color: Int) = TextView(activity).apply {
            text = s; textSize = size; typeface = face; setTextColor(color)
        }

        val dialog = Dialog(activity, android.R.style.Theme_Material_NoActionBar)
        val page = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(16), px(16), px(16))
            fitsSystemWindows = true
            background = Theme.background()
        }
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val iriOrb = IriView(activity).apply { state = IriView.State.IDLE }
        val titles = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val sub = words("", 13f, medium, Theme.gold)
        fun updateCount() {
            val count = store.all().size
            sub.text = when (count) {
                0 -> "Nothing saved yet — let's explore!"
                1 -> "I'm keeping 1 card for you."
                else -> "I'm keeping $count cards for you."
            }
        }
        titles.addView(words("Your collection", 26f, bold, Theme.blush))
        titles.addView(sub)
        header.addView(iriOrb, LinearLayout.LayoutParams(px(56), px(56)).apply { rightMargin = px(12) })
        header.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))

        val search = EditText(activity).apply {
            hint = "Search your cards"; setSingleLine(); typeface = medium
            setTextColor(Theme.blush); setHintTextColor(Color.GRAY)
            background = Theme.round(Theme.glass, 28 * dp)
            setPadding(px(20), px(14), px(20), px(14))
        }
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        fun fill() {
            updateCount()
            list.removeAllViews()
            val cards = store.search(search.text.toString())
            if (cards.isEmpty())
                list.addView(words("No cards yet. Tap the heart on a card to save it.",
                    16f, medium, Color.LTGRAY))
            cards.forEach { card ->
                val box = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(px(14), px(14), px(14), px(14))
                    background = GradientDrawable().apply {
                        cornerRadius = 18 * dp
                        setColor(Theme.glass)
                        setStroke(px(2), Palette.of(card.name))
                    }
                }
                if (card.image.isNotEmpty())
                    box.addView(ImageView(activity).apply {
                        setImageBitmap(BitmapFactory.decodeFile(card.image))
                    }, LinearLayout.LayoutParams(-1, px(160)))
                box.addView(words(card.name.uppercase(), 18f, bold, Palette.of(card.name)))
                box.addView(words(DateFormat.format("d MMM yyyy, h:mm a", card.id).toString(),
                    12f, medium, Color.GRAY))
                box.addView(words(card.body, 14f, medium, Color.WHITE))
                box.addView(Button(activity).apply {
                    text = "Unsave"; isAllCaps = false; typeface = medium
                    setTextColor(Theme.blush)
                    background = Theme.round(Color.TRANSPARENT, 24 * dp)
                    setOnClickListener {
                        if (store.delete(card)) fill()
                    }
                }, LinearLayout.LayoutParams(-2, -2))
                list.addView(box, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(12) })
            }
        }

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = fill()
        })
        page.addView(header)
        page.addView(Button(activity).apply {
            text = "Unsave all"; isAllCaps = false; typeface = medium; setTextColor(Theme.blush)
            background = Theme.round(Theme.glass, 24 * dp)
            setOnClickListener {
                if (store.all().isNotEmpty()) AlertDialog.Builder(activity)
                    .setTitle("Unsave all cards?")
                    .setMessage("This removes every saved card and its image from this device.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Unsave all") { _, _ -> store.clear(); fill() }
                    .show()
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
        page.addView(search, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, px(12), 0, px(14)) })
        page.addView(ScrollView(activity).apply { addView(list) },
            LinearLayout.LayoutParams(-1, 0, 1f))
        page.addView(Button(activity).apply {
            text = activity.getString(R.string.back_to_camera); isAllCaps = false; typeface = bold
            setTextColor(Theme.ink)
            background = Theme.round(Theme.blush, 32 * dp)
            setOnClickListener { dialog.dismiss() }
        })
        dialog.setContentView(page)
        search.setText(query)
        updateCount()
        fill()
        dialog.show()
    }
}
