package com.phishguard.app.ml

import java.util.Locale
import java.util.regex.Pattern

/**
 * Kotlin port of ml/textnorm.py. Keep the two files identical in behaviour.
 *
 * Python's Unicode \w and \d are written out explicitly ([\p{L}\p{N}_], \p{Nd}) because
 * Android's ICU regex rejects the (?U) flag and plain JVM regex treats \w as ASCII-only.
 */
object TextNormalizer {
    internal const val W = "\\p{L}\\p{N}_"
    internal const val D = "\\p{Nd}"

    private val URL_RE = Pattern.compile("(?i)(?:https?://|www\\.)[^\\s\\p{Z}<>\"']+")
    private val IP_URL_RE = Pattern.compile("(?:https?://)?$D{1,3}\\.$D{1,3}\\.$D{1,3}\\.$D{1,3}")
    private val EMAIL_RE = Pattern.compile("[$W.+-]+@[$W-]+\\.[$W.-]+")
    private val MONEY_RE = Pattern.compile("[$£€₹৳]")
    private val LONGNUM_RE = Pattern.compile("$D{5,}")
    private val NUM_RE = Pattern.compile("$D+")

    fun normalize(input: String?): String {
        var t = input ?: ""
        t = IP_URL_RE.matcher(t).replaceAll(" ipurltok ")
        t = URL_RE.matcher(t).replaceAll(" urltok ")
        t = EMAIL_RE.matcher(t).replaceAll(" emailtok ")
        t = MONEY_RE.matcher(t).replaceAll(" moneytok ")
        t = LONGNUM_RE.matcher(t).replaceAll(" longnumtok ")
        t = NUM_RE.matcher(t).replaceAll(" numtok ")
        return t.lowercase(Locale.ROOT)
    }

    fun findUrls(input: String?): List<String> {
        val m = URL_RE.matcher(input ?: "")
        val out = ArrayList<String>()
        while (m.find()) out.add(m.group())
        return out
    }
}
