package com.prompter.camera

import android.content.Context
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** Settings kept on the phone only. */
class Prefs(c: Context) {
    private val s = c.getSharedPreferences("prompter", Context.MODE_PRIVATE)

    private fun str(k: String, d: String) = object : ReadWriteProperty<Any?, String> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = s.getString(k, d) ?: d
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: String) { s.edit().putString(k, value).apply() }
    }
    private fun int(k: String, d: Int) = object : ReadWriteProperty<Any?, Int> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = s.getInt(k, d)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Int) { s.edit().putInt(k, value).apply() }
    }
    private fun bool(k: String, d: Boolean) = object : ReadWriteProperty<Any?, Boolean> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = s.getBoolean(k, d)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Boolean) { s.edit().putBoolean(k, value).apply() }
    }

    var script by str("script", "")
    var lang by str("lang", "ar-SA")
    var mode by str("mode", "voice")          // voice | auto
    var fontSp by int("fontSp", 26)
    var alpha by int("alpha", 65)             // background opacity %
    var speed by int("speed", 30)             // dp per second in auto mode
    var mute by bool("mute", true)
    var openCamera by bool("openCamera", true)
    var sharedMic by bool("sharedMic", true)   // capture audio ourselves (shares the mic with the camera)
    var engine by str("engine", "google")      // google | ondevice
    var winX by int("winX", -1)
    var winY by int("winY", -1)
    var winW by int("winW", -1)
    var winH by int("winH", -1)
}
