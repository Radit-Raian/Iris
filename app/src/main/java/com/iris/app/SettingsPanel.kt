package com.iris.app

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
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
        onVoice: () -> Unit,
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
        page.addView(label("Assistant connection", 18f, bold, Theme.gold).apply { setPadding(0, px(18), 0, px(6)) })
        page.addView(label(
            if (ai.isConfigured) "Gateway URL saved. All three AIs are active through the gateway: Gemini handles deep conversations and image crops, Groq handles fast chat, and OpenRouter handles object cards and fallback—while Iri learns from all three on-device."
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
        page.addView(label("Voice", 18f, bold, Theme.gold).apply { setPadding(0, px(20), 0, px(6)) })
        page.addView(Button(activity).apply {
            text = "Talk with Iri"; isAllCaps = false; typeface = medium; setTextColor(Theme.blush)
            background = Theme.round(Theme.glass, 26 * dp)
            setOnClickListener { dialog.dismiss(); onVoice() }
        })
        page.addView(label("Privacy and memory", 18f, bold, Theme.gold).apply { setPadding(0, px(20), 0, px(6)) })
        page.addView(label("Personal details and recent voice questions are stored on this device.",
            14f, medium, Color.LTGRAY))
        page.addView(Button(activity).apply {
            text = "Clear Iri's personal memory"; isAllCaps = false; typeface = medium; setTextColor(Theme.blush)
            background = Theme.round(Theme.glass, 26 * dp)
            setOnClickListener {
                AlertDialog.Builder(activity).setTitle("Clear personal memory?")
                    .setMessage("This removes saved personal details and recent voice questions from this device.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Clear") { _, _ -> onClearMemory() }.show()
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10) })
        page.addView(Button(activity).apply {
            text = "Done"; isAllCaps = false; typeface = bold; setTextColor(Theme.ink)
            background = Theme.round(Theme.blush, 26 * dp)
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(16) })
        dialog.setOnDismissListener { onDismiss() }
        dialog.setContentView(ScrollView(activity).apply { addView(page) })
        dialog.show()
    }
}
