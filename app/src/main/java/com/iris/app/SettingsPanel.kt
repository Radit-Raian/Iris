package com.iris.app

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.text.Editable
import android.text.TextWatcher
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** App settings kept in the existing IRIS palette and type system. */
object SettingsPanel {
    fun show(
        activity: Activity,
        ai: AiClient,
        memory: InteractionMemory,
        onVoice: () -> Unit,
        onModeSelected: (CompanionBrain.CompanionMode) -> Unit,
        onClearMemory: () -> Unit,
        onDismiss: () -> Unit = {}
    ) {
        val dp = activity.resources.displayMetrics.density
        fun px(value: Int) = (value * dp).toInt()
        val medium = Typeface.createFromAsset(activity.assets, "fonts/jost_medium.ttf")
        val bold = Typeface.createFromAsset(activity.assets, "fonts/jost_bold.ttf")
        val dialog = Dialog(activity, android.R.style.Theme_Material_NoActionBar)
        val page = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(26), px(20), px(18))
            background = Theme.background()
        }
        fun label(value: String, size: Float, typeface: Typeface, color: Int) = TextView(activity).apply {
            text = value; textSize = size; setTextColor(color); this.typeface = typeface
        }
        page.addView(label("Settings", 28f, bold, Theme.blush))

        // Companion Mode
        page.addView(label("Iri interaction mode", 18f, bold, Theme.gold).apply { setPadding(0, px(16), 0, px(6)) })
        val modeSummary = label(memory.companionMode.summary, 13f, medium, Color.LTGRAY)
        page.addView(modeSummary)
        val modeButtons = mutableMapOf<CompanionBrain.CompanionMode, Button>()
        val modeRow1 = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val modeRow2 = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        fun styleModeButtons() {
            val active = memory.companionMode
            modeButtons.forEach { (m, btn) ->
                val selected = m == active
                btn.background = Theme.round(if (selected) Theme.blush else Theme.glass, 20 * dp)
                btn.setTextColor(if (selected) Theme.ink else Theme.blush)
                btn.typeface = if (selected) bold else medium
            }
            modeSummary.text = active.summary
        }
        CompanionBrain.CompanionMode.values().forEachIndexed { idx, m ->
            val btn = Button(activity).apply {
                text = m.label
                isAllCaps = false
                textSize = 13f
                setOnClickListener {
                    memory.companionMode = m
                    styleModeButtons()
                    onModeSelected(m)
                }
            }
            modeButtons[m] = btn
            val lp = LinearLayout.LayoutParams(0, -2, 1f).apply {
                setMargins(px(3), px(4), px(3), px(4))
            }
            if (idx < 3) modeRow1.addView(btn, lp) else modeRow2.addView(btn, lp)
        }
        styleModeButtons()
        page.addView(modeRow1, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6) })
        page.addView(modeRow2, LinearLayout.LayoutParams(-1, -2))

        // Proactive Iri Moments & Quiet Hours
        val proactiveBtn = Button(activity).apply {
            isAllCaps = false; typeface = medium; setTextColor(Theme.blush)
            background = Theme.round(Theme.glass, 26 * dp)
            fun refresh() {
                text = "Proactive Iri Moments: ${if (memory.proactiveEnabled) "On" else "Off"}"
            }
            refresh()
            setOnClickListener {
                memory.proactiveEnabled = !memory.proactiveEnabled
                refresh()
            }
        }
        page.addView(proactiveBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })

        val quietHoursBtn = Button(activity).apply {
            isAllCaps = false; typeface = medium; setTextColor(Theme.blush)
            background = Theme.round(Theme.glass, 26 * dp)
            fun refresh() {
                text = "Quiet hours (23:00–07:00): ${if (memory.quietHoursEnabled) "Respected" else "Off"}"
            }
            refresh()
            setOnClickListener {
                memory.quietHoursEnabled = !memory.quietHoursEnabled
                refresh()
            }
        }
        page.addView(quietHoursBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6) })

        // Voice settings
        page.addView(label("Voice", 18f, bold, Theme.gold).apply { setPadding(0, px(18), 0, px(6)) })
        page.addView(Button(activity).apply {
            text = "Talk with Iri"; isAllCaps = false; typeface = medium; setTextColor(Theme.blush)
            background = Theme.round(Theme.glass, 26 * dp)
            setOnClickListener { dialog.dismiss(); onVoice() }
        })

        // Assistant connection
        page.addView(label("Assistant connection", 18f, bold, Theme.gold).apply { setPadding(0, px(18), 0, px(6)) })
        page.addView(label(
            if (ai.isConfigured) "Gateway URL saved. Gemini, Groq, and OpenRouter work together through the gateway while Iri learns on-device."
            else "AI gateway not connected. Cloud answers need a secure gateway URL; built-in and offline features still work.",
            14f, medium, Color.LTGRAY
        ))
        val endpoint = EditText(activity).apply {
            hint = "https://your-iris-ai-gateway.example"; setSingleLine(); textSize = 14f; typeface = medium
            setTextColor(Theme.blush); setHintTextColor(Color.LTGRAY)
            background = Theme.round(Theme.glass, 20 * dp)
            setPadding(px(14), px(12), px(14), px(12))
            setText(ai.gatewayUrl)
        }
        page.addView(endpoint, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(12) })
        page.addView(label("Provider API keys stay on the gateway server. Use HTTPS; debug builds also allow local development URLs. Production needs Firebase App Check configured in the app and on the server.",
            12f, medium, Color.LTGRAY).apply { setPadding(0, px(6), 0, px(4)) })
        page.addView(Button(activity).apply {
            text = "Save AI gateway"; isAllCaps = false; typeface = bold; setTextColor(Theme.ink)
            background = Theme.round(Theme.blush, 26 * dp)
            setOnClickListener {
                if (ai.setGatewayUrl(endpoint.text.toString())) {
                    AlertDialog.Builder(activity).setMessage(
                        if (ai.isConfigured) "Gateway address saved. Gemini, Groq, and OpenRouter will actively share tasks and fallbacks when the service is available."
                        else "Cloud AI disabled. The on-device and offline features remain available."
                    ).setPositiveButton("Okay", null).show()
                } else {
                    AlertDialog.Builder(activity).setMessage("Enter a valid HTTPS gateway address.")
                        .setPositiveButton("Okay", null).show()
                }
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
        page.addView(Button(activity).apply {
            text = "Use build-configured gateway"; isAllCaps = false; typeface = medium; setTextColor(Theme.blush)
            background = Theme.round(Theme.glass, 26 * dp)
            setOnClickListener {
                ai.setGatewayUrl(BuildConfig.IRIS_AI_BASE_URL)
                endpoint.setText(ai.gatewayUrl)
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6) })

        // Privacy and memory
        page.addView(label("Privacy and memory", 18f, bold, Theme.gold).apply { setPadding(0, px(20), 0, px(6)) })
        page.addView(label("Personal details, projects, and recent conversations stay on this device and are searchable and editable.",
            14f, medium, Color.LTGRAY))
        page.addView(Button(activity).apply {
            text = "View & edit Iri's memory"; isAllCaps = false; typeface = medium; setTextColor(Theme.blush)
            background = Theme.round(Theme.glass, 26 * dp)
            setOnClickListener { showMemoryManager(activity, memory, dp, medium, bold) }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
        page.addView(Button(activity).apply {
            text = "Clear Iri's personal memory"; isAllCaps = false; typeface = medium; setTextColor(Theme.blush)
            background = Theme.round(Theme.glass, 26 * dp)
            setOnClickListener {
                AlertDialog.Builder(activity).setTitle("Clear personal memory?")
                    .setMessage("This removes saved personal details, projects, and recent conversations from this device.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Clear") { _, _ -> onClearMemory() }.show()
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
        page.addView(Button(activity).apply {
            text = "Done"; isAllCaps = false; typeface = bold; setTextColor(Theme.ink)
            background = Theme.round(Theme.blush, 26 * dp)
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(16) })
        dialog.setOnDismissListener { onDismiss() }
        dialog.setContentView(ScrollView(activity).apply { addView(page) })
        dialog.show()
    }

    private fun showMemoryManager(
        activity: Activity,
        memory: InteractionMemory,
        dp: Float,
        medium: Typeface,
        bold: Typeface
    ) {
        fun px(v: Int) = (v * dp).toInt()
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(12), px(16), px(12))
        }
        val searchBox = EditText(activity).apply {
            hint = "Search memories…"
            setSingleLine()
            typeface = medium
            textSize = 14f
        }
        container.addView(searchBox)
        val listLayout = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(activity).apply { addView(listLayout) }
        container.addView(scroll, LinearLayout.LayoutParams(-1, px(300)).apply { topMargin = px(8) })

        fun render(query: String) {
            listLayout.removeAllViews()
            val items = if (query.isBlank()) memory.allMemoryEntries() else memory.searchMemories(query)
            if (items.isEmpty()) {
                listLayout.addView(TextView(activity).apply {
                    text = if (query.isBlank()) "No saved personal memories yet." else "No memories match '$query'."
                    typeface = medium
                    setPadding(0, px(12), 0, px(12))
                })
                return
            }
            items.asReversed().forEach { entry ->
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, px(6), 0, px(6))
                }
                val txt = TextView(activity).apply {
                    text = "[${entry.category}] ${entry.text}"
                    typeface = medium
                    textSize = 14f
                }
                val del = Button(activity).apply {
                    text = "Remove"
                    isAllCaps = false
                    typeface = bold
                    textSize = 12f
                    setOnClickListener {
                        memory.deleteMemoryEntry(entry.id)
                        render(searchBox.text.toString())
                    }
                }
                row.addView(txt, LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(del, LinearLayout.LayoutParams(-2, -2))
                listLayout.addView(row)
            }
        }
        render("")
        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { render(s?.toString().orEmpty()) }
            override fun afterTextChanged(s: Editable?) {}
        })
        AlertDialog.Builder(activity)
            .setTitle("Iri's Memory")
            .setView(container)
            .setPositiveButton("Close", null)
            .show()
    }
}
