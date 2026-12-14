package com.prompter.camera

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.graphics.drawable.GradientDrawable

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

fun rounded(color: Int, radius: Float) = GradientDrawable().apply {
    cornerRadius = radius
    setColor(color)
}

val LANGS = listOf(
    "ar-SA" to "العربية (فصحى / السعودية)",
    "ar-SY" to "العربية (سوريا)",
    "ar-LB" to "العربية (لبنان)",
    "ar-JO" to "العربية (الأردن)",
    "ar-EG" to "العربية (مصر)",
    "ar-AE" to "العربية (الإمارات)",
    "en-US" to "English (US)",
    "en-GB" to "English (UK)",
)

/** True when the user has switched on this app's accessibility service. */
fun Context.a11yEnabled(): Boolean {
    val s = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
    val me = ComponentName(this, PrompterA11y::class.java)
    return s.split(':').any { ComponentName.unflattenFromString(it) == me }
}
