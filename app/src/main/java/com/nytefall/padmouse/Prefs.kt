package com.nytefall.padmouse

import android.content.Context
import android.content.SharedPreferences

object Prefs {
    const val FILE = "padmouse"
    const val KEY_ENABLED = "enabled"
    const val KEY_SPEED = "speed"          // 1..100
    const val KEY_SCROLL = "scroll_speed"  // 1..100

    fun get(context: Context): SharedPreferences =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun enabled(p: SharedPreferences) = p.getBoolean(KEY_ENABLED, true)
    fun speed(p: SharedPreferences) = p.getInt(KEY_SPEED, 50).coerceIn(1, 100)
    fun scroll(p: SharedPreferences) = p.getInt(KEY_SCROLL, 50).coerceIn(1, 100)
}
