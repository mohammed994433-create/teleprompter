package com.prompter.camera

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.speech.RecognitionService
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var p: Prefs
    private lateinit var col: LinearLayout
    private lateinit var script: EditText
    private lateinit var status: TextView
    private lateinit var a11yStatus: TextView
    private var pendingLaunch = false

    private val muted = Color.parseColor("#9AA4B2")
    private val accent = Color.parseColor("#FFCC33")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        p = Prefs(this)
        window.statusBarColor = Color.parseColor("#0E1116")

        col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(18), dp(20), dp(18), dp(40))
        }
        col.addView(label("ملقّن الكاميرا", 28f, Color.WHITE, bold = true))
        col.addView(label(
            "الصق النص واضغط «تشغيل فوق الكاميرا». بيظهر النص كنافذة عائمة فوق كاميرا سامسونج، وبيمشي مع صوتك كلمة بكلمة.",
            15f, muted), lp(6))

        script = EditText(this).apply {
            setText(p.script)
            hint = "اكتب أو الصق النص هنا…"
            minLines = 8
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            textSize = 18f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
            background = rounded(Color.parseColor("#171B22"), dp(12).toFloat())
            setPadding(dp(14), dp(14), dp(14), dp(14))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { p.script = s?.toString() ?: "" }
            })
        }
        col.addView(script, lp(16))

        val startBtn = bigButton("تشغيل فوق الكاميرا", accent, Color.BLACK) { start() }
        col.addView(startBtn, lp(16))
        val stopBtn = bigButton("إيقاف الملقّن", Color.parseColor("#2A313C"), Color.WHITE) {
            startService(Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_STOP))
        }
        col.addView(stopBtn, lp(8))

        status = label("", 14f, muted)
        col.addView(status, lp(14))

        spinner("طريقة التمرير", listOf("voice" to "يتابع صوتي تلقائياً", "auto" to "تمرير بسرعة ثابتة"), p.mode) {
            p.mode = it; OverlayService.refresh(this)
        }
        spinner("لغة الكلام", LANGS, p.lang) { p.lang = it }
        seek("حجم الخط", 16, 60, p.fontSp, "") { p.fontSp = it }
        seek("وضوح الخلفية", 0, 95, p.alpha, "٪") { p.alpha = it }
        seek("سرعة التمرير الثابت", 5, 150, p.speed, "") { p.speed = it }
        check("فتح كاميرا الفيديو تلقائياً", p.openCamera) { p.openCamera = it }
        check("كتم أصوات التنبيه أثناء المتابعة", p.mute) { p.mute = it }

        // ----- following the voice while the camera records -----
        col.addView(label("المتابعة أثناء تسجيل الكاميرا", 20f, Color.WHITE, bold = true), lp(28))
        col.addView(label(
            "وقت الكاميرا تسجّل، أندرويد بيعطيها الميكروفون لحالها. لحتى يضل الملقّن يسمعك، فعّل «خدمة إمكانية الوصول» تبع التطبيق مرة وحدة:\n" +
            "١. اكبس «معلومات التطبيق»، بعدين ⋮ فوق، واختار «السماح بالإعدادات المقيدة» (إذا ظهرت).\n" +
            "٢. ارجع واكبس «تفعيل الخدمة»، وافتح «التطبيقات المثبتة»، وشغّل «ملقّن الكاميرا».\n" +
            "الخدمة ما بتقرأ الشاشة ولا بتتحكم بشي، بس بتسمح للتطبيق يسمع الميكروفون مع الكاميرا.",
            14f, muted), lp(6))
        a11yStatus = label("", 15f, Color.WHITE)
        col.addView(a11yStatus, lp(10))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(bigButton("معلومات التطبيق", Color.parseColor("#2A313C"), Color.WHITE) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(bigButton("تفعيل الخدمة", Color.parseColor("#2A313C"), Color.WHITE) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
        col.addView(row, lp(8))
        check("استخدام الميكروفون المشترك مع الكاميرا", p.sharedMic) { p.sharedMic = it }
        spinner("خدمة التعرّف على الكلام", listOf(
            "google" to "Google (أدق، بيحتاج إنترنت)",
            "ondevice" to "على الجهاز (بدون إنترنت)"), p.engine) { p.engine = it }

        col.addView(label(
            "• حرّك النافذة من المقبض ⠿ وكبّرها من الزاوية ◢.\n" +
            "• اضغط على أي كلمة لينتقل المؤشر لعندها.\n" +
            "• الكلمات اللي قلتها بتبهت، والكلمة الحالية بالأصفر.\n" +
            "• النافذة ما بتظهر بالفيديو، الكاميرا بتسجّل صورتك بس.\n" +
            "• لإيقاف الملقّن: زر ✕ بالنافذة، أو «إيقاف» من الإشعار.",
            14f, muted), lp(22))

        val sv = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0E1116"))
            isFillViewport = true
            addView(col)
        }
        setContentView(sv)
    }

    override fun onResume() {
        super.onResume()
        if (pendingLaunch && Settings.canDrawOverlays(this)) start()
        showStatus()
    }

    private fun showStatus() {
        val overlay = Settings.canDrawOverlays(this)
        val mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val rec = recognizerName()
        status.text = buildString {
            append(if (overlay) "✓ الظهور فوق التطبيقات مسموح" else "✗ الظهور فوق التطبيقات غير مسموح بعد")
            append('\n')
            append(if (mic) "✓ الميكروفون مسموح" else "✗ الميكروفون غير مسموح بعد")
            append('\n')
            append(if (rec != null) "✓ خدمة التعرّف على الكلام: $rec" else "✗ ما في خدمة تعرّف على الكلام. نزّل أو حدّث تطبيق Google من Play Store")
        }
        a11yStatus.text = when {
            Build.VERSION.SDK_INT < 33 -> "✗ الميزة بتحتاج أندرويد ١٣ أو أحدث"
            a11yEnabled() -> "✓ خدمة إمكانية الوصول مفعّلة: الملقّن بيسمعك وقت التسجيل"
            else -> "✗ خدمة إمكانية الوصول مو مفعّلة بعد"
        }
    }

    private fun recognizerName(): String? {
        val list = packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
        if (list.isEmpty()) return null
        val pick = OverlayService.pickRecognizer(this) ?: ComponentName(list[0].serviceInfo.packageName, list[0].serviceInfo.name)
        return try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pick.packageName, 0)).toString()
        } catch (_: Exception) { pick.packageName }
    }

    private fun start() {
        p.script = script.text.toString()
        if (p.script.isBlank()) { toast("اكتب النص أولاً"); return }
        pendingLaunch = true
        if (!Settings.canDrawOverlays(this)) {
            toast("فعّل «الظهور فوق التطبيقات» لملقّن الكاميرا، ثم ارجع")
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        val need = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            need += Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            need += Manifest.permission.POST_NOTIFICATIONS
        if (need.isNotEmpty()) { requestPermissions(need.toTypedArray(), 1); return }
        launch()
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        showStatus()
        if (!pendingLaunch) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            toast("بدون الميكروفون بيشتغل التمرير بسرعة ثابتة بس")
        launch()
    }

    private fun launch() {
        pendingLaunch = false
        val i = Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_SHOW)
        startForegroundService(i)
        if (p.openCamera) {
            val cams = listOf(MediaStore.INTENT_ACTION_VIDEO_CAMERA, MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
            for (a in cams) {
                try { startActivity(Intent(a).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); break } catch (_: Exception) {}
            }
        }
    }

    // ---------- small view helpers ----------

    private fun lp(top: Int = 12) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(top) }

    private fun label(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        setLineSpacing(0f, 1.2f)
    }

    private fun bigButton(t: String, bg: Int, fg: Int, onClick: () -> Unit) = Button(this).apply {
        text = t
        textSize = 18f
        isAllCaps = false
        setTextColor(fg)
        background = rounded(bg, dp(12).toFloat())
        minHeight = dp(54)
        setOnClickListener { onClick() }
    }

    private fun spinner(title: String, items: List<Pair<String, String>>, cur: String, set: (String) -> Unit) {
        col.addView(label(title, 14f, muted), lp(16))
        val sp = Spinner(this)
        sp.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, items.map { it.second })
        sp.setSelection(items.indexOfFirst { it.first == cur }.coerceAtLeast(0))
        sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(a: AdapterView<*>?, v: View?, pos: Int, id: Long) { set(items[pos].first) }
            override fun onNothingSelected(a: AdapterView<*>?) {}
        }
        col.addView(sp, lp(4))
    }

    private fun seek(title: String, lo: Int, hi: Int, cur: Int, unit: String, set: (Int) -> Unit) {
        val t = label("$title: $cur$unit", 14f, muted)
        col.addView(t, lp(16))
        val sb = SeekBar(this)
        sb.min = lo
        sb.max = hi
        sb.progress = cur
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, v: Int, fromUser: Boolean) { t.text = "$title: $v$unit"; set(v) }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) { OverlayService.refresh(this@MainActivity) }
        })
        col.addView(sb, lp(4))
    }

    private fun check(title: String, cur: Boolean, set: (Boolean) -> Unit) {
        val cb = CheckBox(this).apply {
            text = title
            textSize = 16f
            setTextColor(Color.WHITE)
            isChecked = cur
            minHeight = dp(48)
            setOnCheckedChangeListener { _, v -> set(v) }
        }
        col.addView(cb, lp(10))
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()
}
