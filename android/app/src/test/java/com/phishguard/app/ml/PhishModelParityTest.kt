package com.phishguard.app.ml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Checks that the Kotlin model gives the same probabilities as scikit-learn
 * for ~300 held-out messages per model (files written by ml/train_export.py).
 */
class PhishModelParityTest {
    private fun assets() = File("src/main/assets")
    private fun res(name: String) = File("src/test/resources/$name")

    private fun unescape(s: String): String {
        val sb = StringBuilder(); var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (s[i + 1]) { 't' -> sb.append('\t'); 'n' -> sb.append('\n'); 'r' -> sb.append('\r'); else -> sb.append(s[i + 1]) }
                i += 2
            } else { sb.append(c); i++ }
        }
        return sb.toString()
    }

    private fun check(name: String) {
        val model = File(assets(), "$name.pgm").inputStream().use { PhishModel.load(it) }
        var maxErr = 0.0; var n = 0; var agree = 0
        res("parity_$name.tsv").forEachLine { line ->
            val tab = line.indexOf('\t')
            val expected = line.substring(0, tab).toDouble()
            val text = unescape(line.substring(tab + 1))
            val got = model.predict(text).probability
            maxErr = maxOf(maxErr, kotlin.math.abs(got - expected))
            if ((got >= 0.5) == (expected >= 0.5)) agree++
            n++
        }
        println("$name: $n samples, max |kotlin - python| = $maxErr, same verdict $agree/$n")
        assertTrue(n > 100)
        assertEquals("verdicts must match", n, agree)
        assertTrue("probabilities differ by $maxErr", maxErr < 1e-3)
    }

    @Test fun emailModelMatchesPython() = check("email")
    @Test fun smsModelMatchesPython() = check("sms")
}
