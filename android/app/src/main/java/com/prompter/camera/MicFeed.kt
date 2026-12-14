package com.prompter.camera

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.ParcelFileDescriptor
import java.io.IOException
import java.io.OutputStream
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Records the microphone in this app (so the accessibility exception applies) and streams the
 * raw audio into a pipe that the speech recogniser reads (EXTRA_AUDIO_SOURCE, Android 13+).
 */
class MicFeed {
    companion object {
        const val RATE = 16000
    }

    @Volatile private var out: OutputStream? = null
    @Volatile private var running = false
    @Volatile var level = 0f          // RMS of the last chunk, 0..32767
        private set
    private var thread: Thread? = null

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val ar = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(min, RATE))
        } catch (_: Exception) { return false }
        if (ar.state != AudioRecord.STATE_INITIALIZED) { ar.release(); return false }
        running = true
        thread = Thread {
            val buf = ByteArray(1280) // 40 ms
            try { ar.startRecording() } catch (_: Exception) { running = false }
            while (running) {
                val n = ar.read(buf, 0, buf.size)
                if (n <= 0) continue
                var sum = 0.0
                var i = 0
                while (i + 1 < n) {
                    val v = ((buf[i].toInt() and 0xff) or (buf[i + 1].toInt() shl 8)).toShort().toDouble()
                    sum += v * v
                    i += 2
                }
                level = sqrt(sum / (n / 2)).toFloat()
                val o = out
                if (o != null) {
                    try { o.write(buf, 0, n) } catch (_: IOException) { if (out === o) out = null }
                }
            }
            try { ar.stop() } catch (_: Exception) {}
            ar.release()
            closeOut()
        }.apply { name = "mic-feed"; start() }
        return true
    }

    /** Starts a fresh pipe for a new recognition session; returns the end the recogniser reads. */
    fun newPipe(): ParcelFileDescriptor {
        val p = ParcelFileDescriptor.createPipe()
        val old = out
        out = ParcelFileDescriptor.AutoCloseOutputStream(p[1])
        try { old?.close() } catch (_: Exception) {}
        return p[0]
    }

    private fun closeOut() {
        val o = out
        out = null
        try { o?.close() } catch (_: Exception) {}
    }

    fun stop() {
        running = false
        closeOut()
    }
}
