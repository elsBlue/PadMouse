package com.nytefall.padmouse

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

class MainActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var last: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val refresher = object : Runnable {
        override fun run() { refresh(); handler.postDelayed(this, 300) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = Prefs.get(this)
        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        fun text(s: String, size: Float = 15f, bold: Boolean = false) = TextView(this).apply {
            text = s; textSize = size
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setPadding(0, (6 * d).toInt(), 0, (6 * d).toInt())
        }.also { root.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }

        text("PadMouse", 24f, true)
        status = text("")

        Button(this).apply {
            text = "Open Accessibility settings"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }.also { root.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }

        Switch(this).apply {
            text = "Gamepad pointer enabled"
            textSize = 16f
            isChecked = Prefs.enabled(prefs)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean(Prefs.KEY_ENABLED, on).apply() }
        }.also { root.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = pad }) }

        fun slider(label: String, key: String, value: Int) {
            val t = text("$label: $value")
            SeekBar(this).apply {
                max = 99; progress = value - 1
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                        t.text = "$label: ${p + 1}"
                        prefs.edit().putInt(key, p + 1).apply()
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {}
                })
            }.also { root.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
        }
        slider("Pointer speed", Prefs.KEY_SPEED, Prefs.speed(prefs))
        slider("Scroll distance", Prefs.KEY_SCROLL, Prefs.scroll(prefs))

        last = text("", 13f)

        text("How to use", 18f, true)
        text(
            "1. Pair the PS4 controller: hold SHARE + PS until the light bar flashes fast, " +
            "then pick \"Wireless Controller\" in the phone's Bluetooth settings.\n" +
            "2. Tap \"Open Accessibility settings\" → Installed apps / Downloaded apps → PadMouse → turn it on.\n" +
            "3. A pointer appears. Move it with the left stick.\n\n" +
            "Controls\n" +
            "• Left stick: move pointer (hold L2 = slow/precise)\n" +
            "• Cross (✕) / R2: tap · hold Cross: long press\n" +
            "• Square (□): long press\n" +
            "• Circle (○): Back · Triangle (△): Home\n" +
            "• Right stick / D-pad: scroll\n" +
            "• L1 / R1: swipe to previous / next page\n" +
            "• OPTIONS: recent apps · SHARE: notifications\n" +
            "• R3: center pointer · L3: pause/resume PadMouse (to use the pad in games)\n\n" +
            "Note: while PadMouse is active it holds input focus for the gamepad, so typing with a " +
            "keyboard may not reach apps. Press L3 or use the switch above to pause it."
        )

        setContentView(ScrollView(this).apply { addView(root) })
        root.gravity = Gravity.TOP
    }

    override fun onResume() { super.onResume(); handler.post(refresher) }
    override fun onPause() { handler.removeCallbacks(refresher); super.onPause() }

    private fun refresh() {
        val running = PadMouseService.instance != null
        status.text = if (running) "✅ Accessibility service is running" else
            "⚠️ Accessibility service is OFF — enable PadMouse in Accessibility settings"
        last.text = "Last gamepad input: ${PadMouseService.lastInput}"
    }
}
