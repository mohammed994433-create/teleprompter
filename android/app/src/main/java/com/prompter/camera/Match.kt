package com.prompter.camera

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Arabic-aware word normalisation and fuzzy matching of spoken words to the script. */
object Match {
    private val leadingWaw = Regex("^و(?=..)")
    private val leadingAl = Regex("^(ال|لل)(?=..)")

    fun norm(s: String): String {
        val sb = StringBuilder()
        for (c0 in s.lowercase()) {
            val code = c0.code
            if (code in 0x0610..0x061A || code in 0x064B..0x065F || code == 0x0670 ||
                code in 0x06D6..0x06ED || code == 0x0640) continue
            var c = c0
            if (code in 0x0660..0x0669) c = '0' + (code - 0x0660)
            if (code in 0x06F0..0x06F9) c = '0' + (code - 0x06F0)
            c = when (c) {
                'أ', 'إ', 'آ', 'ٱ' -> 'ا'
                'ة' -> 'ه'
                'ى' -> 'ي'
                'ؤ' -> 'و'
                'ئ' -> 'ي'
                else -> c
            }
            if (Character.isLetterOrDigit(c)) sb.append(c)
        }
        return sb.toString()
    }

    private fun lev(a: String, b: String): Int {
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            prev = cur
        }
        return prev[b.length]
    }

    private fun strip(x: String) = leadingAl.replace(leadingWaw.replace(x, ""), "")

    fun sim(a: String, b: String): Double {
        if (a == b) return 1.0
        if (strip(a) == strip(b)) return 0.9
        val l = max(a.length, b.length)
        if (min(a.length, b.length) >= 3 && (a.startsWith(b) || b.startsWith(a))) return 0.8
        return if (l < 3) 0.0 else 1.0 - lev(a, b).toDouble() / l
    }
}

/** Keeps track of where the speaker is in the script. */
class Follower(private val n: List<String>) {
    var pos = 0
    private val ok = 0.72

    private fun score(sp: List<String>, j: Int): Double {
        var i = sp.size - 1
        var k = j
        var sc = 0.0
        var first = true
        while (i >= 0 && k >= 0 && k > j - 12) {
            val m = Match.sim(sp[i], n[k])
            if (m >= ok) { sc += m; k--; i--; first = false; continue }
            if (first) return 0.0                      // the last spoken word must match word j
            if (k > 0) {
                val m2 = Match.sim(sp[i], n[k - 1])
                if (m2 >= ok) { sc += m2 * 0.8; k -= 2; i--; continue }   // speaker skipped a word
            }
            i--                                         // extra or misheard spoken word
        }
        return sc
    }

    /** Returns the new position when the speaker moved forward, otherwise null. */
    fun follow(sp: List<String>): Int? {
        if (sp.isEmpty() || n.isEmpty()) return null
        val lo = max(0, pos - 3)
        val hi = min(n.size - 1, pos + 30)
        var best = -1
        var bs = 0.0
        for (j in lo..hi) {
            val raw = score(sp, j)
            if (raw == 0.0) continue
            val sc = raw - 0.045 * abs(j - (pos - 1))
            if (sc > bs + 1e-9) { bs = sc; best = j }
        }
        if (best < 0) return null
        val need = when {
            best - pos <= 1 -> 0.85
            best - pos <= 6 -> 1.5
            else -> 2.2
        }
        if (bs >= need && best + 1 > pos) { pos = best + 1; return pos }
        return null
    }
}
