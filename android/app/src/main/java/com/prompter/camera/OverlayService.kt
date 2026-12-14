package com.prompter.camera

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.media.AudioFormat
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.Spannable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.view.Choreographer
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Shows the script in a floating window above other apps (e.g. the camera) and follows the speaker. */
class OverlayService : Service() {

    companion object {
        const val ACTION_SHOW = "show"
        const val ACTION_STOP = "stop"
        const val ACTION_REFRESH = "refresh"
        @Volatile var running = false

        fun refresh(c: Context) {
            if (running) c.startService(Intent(c, OverlayService::class.java).setAction(ACTION_REFRESH))
        }

        /** Prefer Google's recogniser: it handles Arabic best. */
        fun pickRecognizer(c: Context): ComponentName? {
            val list = c.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
            val g = list.firstOrNull { it.serviceInfo.packageName == "com.google.android.googlequicksearchbox" }
                ?: list.firstOrNull { it.serviceInfo.packageName == "com.google.android.tts" }
                ?: list.firstOrNull { it.serviceInfo.packageName.startsWith("com.google") }
            return g?.let { ComponentName(it.serviceInfo.packageName, it.serviceInfo.name) }
        }
    }

    private lateinit var p: Prefs
    private lateinit var wm: WindowManager
    private val h = Handler(Looper.getMainLooper())

    private var root: LinearLayout? = null
    private lateinit var lp: WindowManager.LayoutParams
    private lateinit var scroll: ScrollView
    private lateinit var text: TextView
    private lateinit var heard: TextView
    private lateinit var bPlay: TextView
    private lateinit var bMode: TextView
    private lateinit var bSlow: TextView
    private lateinit var bFast: TextView

    private var ranges: List<IntRange> = emptyList()
    private var follower = Follower(emptyList())
    private val doneSpan = ForegroundColorSpan(0x66FFFFFF)
    private val curSpan = ForegroundColorSpan(0xFFFFCC33.toInt())
    private val curBg = BackgroundColorSpan(0x40FFCC33)

    private var rec: SpeechRecognizer? = null
    private var listening = false
    private var prevTail = listOf<String>()
    private var silent = 0
    private var mutedNow = false
    private var feed: MicFeed? = null
    private var curRead: ParcelFileDescriptor? = null
    private var engineUsed = ""
    private lateinit var meter: View
    private var rmsDb = 0f

    private var autoOn = false
    private var lastFrame = 0L
    private var acc = 0f

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        p = Prefs(this)
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
            ACTION_REFRESH -> { if (root != null) { applyLook(); applyMode() }; return START_NOT_STICKY }
            else -> {
                goForeground()
                if (root == null) buildOverlay()
                loadScript()
            }
        }
        running = true
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        stopListen()
        autoOn = false
        h.removeCallbacksAndMessages(null)
        root?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        root = null
        super.onDestroy()
    }

    // ---------- foreground notification ----------

    private fun hasMic() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun goForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("prompter", "الملقّن", NotificationManager.IMPORTANCE_LOW))
        val stopPi = PendingIntent.getService(this, 1,
            Intent(this, OverlayService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val openPi = PendingIntent.getActivity(this, 2,
            Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "prompter")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("الملقّن شغّال")
            .setContentText("النص ظاهر فوق الكاميرا")
            .setContentIntent(openPi)
            .addAction(Notification.Action.Builder(null as Icon?, "إيقاف", stopPi).build())
            .setOngoing(true)
            .build()
        val mic = hasMic()
        when {
            Build.VERSION.SDK_INT >= 34 -> startForeground(1, n,
                if (mic) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            Build.VERSION.SDK_INT >= 30 -> startForeground(1, n,
                if (mic) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
            else -> startForeground(1, n)
        }
    }

    // ---------- floating window ----------

    private fun btn(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 15f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        minWidth = dp(44)
        setPadding(dp(10), 0, dp(10), 0)
        background = rounded(0x33FFFFFF, dp(20).toFloat())
        setOnClickListener { onClick() }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildOverlay() {
        val dm = resources.displayMetrics
        val w = if (p.winW > 0) p.winW else dm.widthPixels - dp(16)
        val hgt = if (p.winH > 0) p.winH else (dm.heightPixels * 0.36f).toInt()
        lp = WindowManager.LayoutParams(
            w, hgt,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = if (p.winX >= 0) p.winX else dp(8)
            y = if (p.winY >= 0) p.winY else dp(70)
        }

        val r = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(6), dp(6), dp(6), dp(2))
        }

        // top bar: drag handle + controls
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val handle = btn("⠿") {}
        handle.textSize = 20f
        handle.setOnTouchListener(dragMove())
        bar.addView(handle, LinearLayout.LayoutParams(dp(44), dp(40)))

        val tools = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        bPlay = btn("") { togglePlay() }
        bMode = btn("") { toggleMode() }
        bSlow = btn("أبطأ") { p.speed = (p.speed - 5).coerceAtLeast(5) }
        bFast = btn("أسرع") { p.speed = (p.speed + 5).coerceAtMost(200) }
        val items = listOf(
            bPlay, bMode,
            btn("▲") { step(-1) }, btn("▼") { step(1) },
            bSlow, bFast,
            btn("A−") { font(-2) }, btn("A+") { font(2) },
        )
        for (v in items) tools.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)).apply { marginStart = dp(5) })
        val hs = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(tools) }
        bar.addView(hs, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val close = btn("✕") { stopSelf() }
        close.textSize = 18f
        close.background = rounded(0xCCD93A3A.toInt(), dp(20).toFloat())
        bar.addView(close, LinearLayout.LayoutParams(dp(44), dp(40)).apply { marginStart = dp(6) })
        r.addView(bar)

        // the script
        scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        text = TextView(this).apply {
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
            setLineSpacing(0f, 1.3f)
            setShadowLayer(4f, 0f, 1f, Color.BLACK)
        }
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapUp(e: MotionEvent): Boolean { tapAt(e.x, e.y); return true }
        })
        text.setOnTouchListener { _, e -> gd.onTouchEvent(e) }
        scroll.addView(text, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        r.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // footer: what was heard + resize corner
        val foot = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        heard = TextView(this).apply {
            textSize = 12f
            setTextColor(0xCCFFFFFF.toInt())
            maxLines = 1
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
            gravity = Gravity.CENTER
        }
        meter = View(this).apply { background = rounded(0xFF3DDC84.toInt(), dp(3).toFloat()); visibility = View.INVISIBLE }
        foot.addView(meter, LinearLayout.LayoutParams(dp(4), dp(6)).apply { marginStart = dp(8); marginEnd = dp(6) })
        foot.addView(heard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val resize = TextView(this).apply {
            text = "◢"
            textSize = 20f
            setTextColor(0xCCFFCC33.toInt())
            gravity = Gravity.CENTER
        }
        resize.setOnTouchListener(dragResize())
        foot.addView(resize, LinearLayout.LayoutParams(dp(40), dp(32)))
        r.addView(foot)

        root = r
        applyLook()
        wm.addView(r, lp)
    }

    private fun dragMove(): View.OnTouchListener {
        var rx = 0f; var ry = 0f; var sx = 0; var sy = 0
        return View.OnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { rx = e.rawX; ry = e.rawY; sx = lp.x; sy = lp.y }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = (sx + (e.rawX - rx)).toInt()
                    lp.y = (sy + (e.rawY - ry)).toInt().coerceAtLeast(0)
                    root?.let { wm.updateViewLayout(it, lp) }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { p.winX = lp.x.coerceAtLeast(0); p.winY = lp.y }
            }
            true
        }
    }

    private fun dragResize(): View.OnTouchListener {
        var rx = 0f; var ry = 0f; var sw = 0; var sh = 0
        return View.OnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { rx = e.rawX; ry = e.rawY; sw = lp.width; sh = lp.height }
                MotionEvent.ACTION_MOVE -> {
                    lp.width = (sw + (e.rawX - rx)).toInt().coerceAtLeast(dp(220))
                    lp.height = (sh + (e.rawY - ry)).toInt().coerceAtLeast(dp(140))
                    root?.let { wm.updateViewLayout(it, lp) }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    p.winW = lp.width; p.winH = lp.height
                    applyLook()
                    if (p.mode == "voice") scrollToPos(false)
                }
            }
            true
        }
    }

    private fun applyLook() {
        val r = root ?: return
        r.background = rounded(Color.argb(p.alpha * 255 / 100, 0, 0, 0), dp(16).toFloat())
        text.textSize = p.fontSp.toFloat()
        text.setPadding(dp(12), dp(6), dp(12), lp.height)
        applyMode()
    }

    private fun applyMode() {
        val voice = p.mode == "voice"
        bMode.text = if (voice) "وضع: الصوت" else "وضع: سرعة ثابتة"
        bSlow.visibility = if (voice) View.GONE else View.VISIBLE
        bFast.visibility = if (voice) View.GONE else View.VISIBLE
        if (voice && autoOn) autoOn = false
        if (!voice && listening) stopListen()
        val sp = text.text as? Spannable
        if (sp != null) {
            if (voice) setPos(follower.pos, false)
            else { sp.removeSpan(doneSpan); sp.removeSpan(curSpan); sp.removeSpan(curBg) }
        }
        updatePlay()
    }

    private fun updatePlay() {
        bPlay.text = if (p.mode == "voice") (if (listening) "■ إيقاف" else "● تابِع صوتي")
                     else (if (autoOn) "❚❚ إيقاف" else "▶ تشغيل")
        bPlay.background = rounded(if (listening || autoOn) 0xFFFFCC33.toInt() else 0x33FFFFFF, dp(20).toFloat())
        bPlay.setTextColor(if (listening || autoOn) Color.BLACK else Color.WHITE)
    }

    private fun toggleMode() {
        p.mode = if (p.mode == "voice") "auto" else "voice"
        applyMode()
    }

    private fun togglePlay() {
        if (p.mode == "voice") { if (listening) stopListen() else startListen() }
        else {
            autoOn = !autoOn
            if (autoOn) { lastFrame = 0L; acc = 0f; Choreographer.getInstance().postFrameCallback(frame) }
        }
        updatePlay()
    }

    private fun font(d: Int) {
        p.fontSp = (p.fontSp + d).coerceIn(14, 72)
        text.textSize = p.fontSp.toFloat()
        if (p.mode == "voice") scrollToPos(false)
    }

    // ---------- script & position ----------

    private fun loadScript() {
        val s = p.script
        text.setText(SpannableString(s), TextView.BufferType.SPANNABLE)
        val rs = mutableListOf<IntRange>()
        val ns = mutableListOf<String>()
        for (m in Regex("\\S+").findAll(s)) {
            val n = Match.norm(m.value)
            if (n.isNotEmpty()) { rs += m.range; ns += n }
        }
        ranges = rs
        follower = Follower(ns)
        prevTail = emptyList()
        heard.text = ""
        scroll.scrollTo(0, 0)
        applyMode()
    }

    private fun setPos(i: Int, smooth: Boolean = true) {
        val pos = i.coerceIn(0, ranges.size)
        follower.pos = pos
        val sp = text.text as? Spannable ?: return
        if (p.mode != "voice") return
        val endDone = if (pos < ranges.size) ranges[pos].first else sp.length
        if (endDone > 0) sp.setSpan(doneSpan, 0, endDone, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) else sp.removeSpan(doneSpan)
        if (pos < ranges.size) {
            val r = ranges[pos]
            sp.setSpan(curSpan, r.first, r.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sp.setSpan(curBg, r.first, r.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        } else { sp.removeSpan(curSpan); sp.removeSpan(curBg) }
        scrollToPos(smooth)
    }

    private fun guide() = (scroll.height * 0.12f).toInt()

    private fun scrollToPos(smooth: Boolean) {
        text.post {
            val lay = text.layout ?: return@post
            val idx = if (follower.pos < ranges.size) ranges[follower.pos].first else text.text.length
            val line = lay.getLineForOffset(idx)
            val y = (lay.getLineTop(line) + text.paddingTop - guide()).coerceAtLeast(0)
            if (smooth) scroll.smoothScrollTo(0, y) else scroll.scrollTo(0, y)
        }
    }

    private fun step(dir: Int) {
        val lay = text.layout ?: return
        if (p.mode != "voice") { scroll.smoothScrollBy(0, dir * text.lineHeight); return }
        val cur = if (follower.pos < ranges.size) ranges[follower.pos].first else text.text.length
        val line = (lay.getLineForOffset(cur) + dir).coerceIn(0, lay.lineCount - 1)
        val start = lay.getLineStart(line)
        val idx = ranges.indexOfFirst { it.first >= start }.let { if (it < 0) ranges.size else it }
        setPos(idx)
    }

    private fun tapAt(x: Float, y: Float) {
        val lay = text.layout ?: return
        val line = lay.getLineForVertical(y.toInt() - text.totalPaddingTop)
        if (p.mode != "voice") {
            scroll.smoothScrollTo(0, (lay.getLineTop(line) + text.paddingTop - guide()).coerceAtLeast(0))
            return
        }
        val off = lay.getOffsetForHorizontal(line, x - text.totalPaddingLeft)
        val idx = ranges.indexOfFirst { it.last >= off }.let { if (it < 0) ranges.size else it }
        setPos(idx)
    }

    // ---------- fixed-speed scrolling ----------

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(t: Long) {
            if (!autoOn || root == null) return
            if (lastFrame != 0L) {
                acc += p.speed * resources.displayMetrics.density * (t - lastFrame) / 1e9f
                val dy = acc.toInt()
                if (dy != 0) { scroll.scrollBy(0, dy); acc -= dy }
            }
            lastFrame = t
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    // ---------- speech following ----------

    private val restartRun = Runnable { if (listening) startRec() }

    private fun restart(delay: Long) {
        h.removeCallbacks(restartRun)
        h.postDelayed(restartRun, delay)
    }

    private fun startListen() {
        if (!hasMic()) {
            heard.text = "التطبيق ما معه إذن الميكروفون. افتح التطبيق واسمح بالميكروفون."
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            heard.text = "ما في خدمة تعرّف على الكلام. حدّث تطبيق Google من Play Store."
            return
        }
        listening = true
        silent = 0
        mute(true)
        feed = null
        if (p.sharedMic && Build.VERSION.SDK_INT >= 33 && a11yEnabled()) {
            val f = MicFeed()
            if (f.start()) feed = f
        }
        heard.text = if (feed != null) "عم اسمعك… (ميكروفون مشترك مع الكاميرا)" else "عم اسمعك…"
        newRecognizer()
        startRec()
        updatePlay()
        h.post(meterRun)
    }

    private val meterRun = object : Runnable {
        override fun run() {
            if (!listening || root == null) { meter.visibility = View.INVISIBLE; return }
            val f = feed
            val frac = if (f != null) (f.level / 2500f) else ((rmsDb + 2f) / 12f)
            val lpm = meter.layoutParams
            lpm.width = dp(4) + (frac.coerceIn(0f, 1f) * dp(56)).toInt()
            meter.layoutParams = lpm
            meter.visibility = View.VISIBLE
            h.postDelayed(this, 120)
        }
    }

    private fun stopListen() {
        listening = false
        h.removeCallbacks(restartRun)
        try { rec?.destroy() } catch (_: Exception) {}
        rec = null
        feed?.stop()
        feed = null
        try { curRead?.close() } catch (_: Exception) {}
        curRead = null
        mute(false)
        if (root != null) updatePlay()
    }

    private fun newRecognizer() {
        try { rec?.destroy() } catch (_: Exception) {}
        val onDevice = p.engine == "ondevice" && Build.VERSION.SDK_INT >= 31 &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(this)
        val cn = pickRecognizer(this)
        engineUsed = if (onDevice) "ondevice" else "google"
        rec = when {
            onDevice -> SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
            cn != null -> SpeechRecognizer.createSpeechRecognizer(this, cn)
            else -> SpeechRecognizer.createSpeechRecognizer(this)
        }.apply { setRecognitionListener(listener) }
    }

    private fun recIntent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, p.lang)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, p.lang)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 4000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 4000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 20000L)
        }

    private fun startRec() {
        val i = recIntent()
        val f = feed
        if (f != null && Build.VERSION.SDK_INT >= 33) {
            val rd = f.newPipe()
            try { curRead?.close() } catch (_: Exception) {}
            curRead = rd
            i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, rd)
            i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, MicFeed.RATE)
        }
        try { rec?.startListening(i) } catch (_: Exception) { newRecognizer(); restart(500) }
    }

    private fun handle(b: Bundle?, final: Boolean) {
        val t = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: return
        if (t.isBlank()) return
        silent = 0
        val words = t.trim().split(Regex("\\s+"))
        heard.text = words.takeLast(7).joinToString(" ")
        val ns = words.map { Match.norm(it) }.filter { it.isNotEmpty() }
        val tail = (prevTail + ns).takeLast(8)
        follower.follow(tail)?.let { setPos(it) }
        if (final) prevTail = tail.takeLast(4)
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) { rmsDb = rmsdB }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
        override fun onPartialResults(partialResults: Bundle?) { if (listening) handle(partialResults, false) }
        override fun onResults(results: Bundle?) {
            if (!listening) return
            handle(results, true)
            restart(50)
        }
        override fun onError(error: Int) {
            if (!listening) return
            when (error) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    stopListen()
                    heard.text = "التطبيق ما معه إذن الميكروفون. افتح التطبيق واسمح بالميكروفون."
                }
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> {
                    heard.text = "مشكلة بالإنترنت… عم حاول من جديد"
                    restart(1500)
                }
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT -> {
                    newRecognizer(); restart(400)
                }
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    silent++
                    if (silent >= 3) heard.text = silenceHint()
                    restart(100)
                }
                13 -> { // language model not on the phone yet
                    if (engineUsed == "ondevice" && Build.VERSION.SDK_INT >= 33) {
                        try { rec?.triggerModelDownload(recIntent()) } catch (_: Exception) {}
                        heard.text = "عم ينزّل نموذج اللغة على الجوال… جرّب بعد شوي"
                    } else heard.text = "اللغة المختارة مو متوفرة بخدمة الكلام. جرّب لغة تانية أو خدمة تانية من الإعدادات."
                    stopListen()
                }
                12 -> { // language not supported
                    heard.text = "اللغة المختارة مو مدعومة بخدمة الكلام. جرّب لغة تانية أو خدمة تانية من الإعدادات."
                    stopListen()
                }
                else -> restart(400)
            }
        }
    }

    private fun silenceHint(): String {
        val f = feed
        return when {
            f != null && f.level > 400 ->
                "الصوت واصل بس خدمة التعرّف ما عم تقبله. جرّب «خدمة التعرّف: على الجهاز» من إعدادات التطبيق."
            f != null -> "ما عم يوصلني صوت… قرّب الجوال أو احكي أعلى."
            a11yEnabled() -> "ما عم يوصلني صوت…"
            else -> "ما عم يوصلني صوت. إذا الكاميرا عم تسجّل، فعّل «خدمة إمكانية الوصول» من إعدادات التطبيق."
        }
    }

    // Some recognisers play a short beep each time they restart; mute it so it never ends up in the video.
    private fun mute(on: Boolean) {
        if (on == mutedNow) return
        if (on && !p.mute) return
        val am = getSystemService(AudioManager::class.java)
        for (s in intArrayOf(AudioManager.STREAM_MUSIC, AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_SYSTEM)) {
            try { am.adjustStreamVolume(s, if (on) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE, 0) } catch (_: Exception) {}
        }
        mutedNow = on
    }
}
