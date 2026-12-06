package com.phishguard.app.ml

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.util.regex.Pattern
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * On-device copy of the scikit-learn pipeline
 *   [TfidfVectorizer(word) | TfidfVectorizer(char_wb)] -> LogisticRegression
 * exported by ml/train_export.py. Reproduces sklearn's tokenisation, sublinear TF,
 * IDF weighting and per-vectorizer L2 normalisation, then the linear decision.
 */
class PhishModel private constructor(
    val name: String,
    val threshold: Double,
    private val intercept: Double,
    private val nbIntercept: Double,
    /** "max": max(SVM, Naive Bayes); "w:0.7": 0.7*SVM + 0.3*NB; "svm": SVM only. */
    private val combine: String,
    private val vectorizers: List<Vectorizer>,
) {
    class Vectorizer(
        val analyzer: String,
        val minN: Int,
        val maxN: Int,
        val sublinear: Boolean,
        val stopWords: Set<String>,
        val idf: HashMap<String, Double>,
        val coef: HashMap<String, Double>,
        val nbCoef: HashMap<String, Double>,
        /** "default" (sklearn \w\w+) or "bn" (also keeps Bengali vowel signs/virama inside words). */
        val token: String = "default",
    )

    data class Contribution(val term: String, val weight: Double)
    data class Result(
        val probability: Double, val isThreat: Boolean, val topTerms: List<Contribution>,
        val svmProbability: Double, val nbProbability: Double,
    )

    fun predict(text: String, threshold: Double = this.threshold): Result {
        val normalized = TextNormalizer.normalize(text)
        var z = intercept
        var zNb = nbIntercept
        val contribs = HashMap<String, Double>()
        for (v in vectorizers) {
            val counts = HashMap<String, Int>()
            for (t in if (v.analyzer == "word") wordNgrams(normalized, v) else charWbNgrams(normalized, v)) {
                if (v.idf.containsKey(t)) counts[t] = (counts[t] ?: 0) + 1
            }
            if (counts.isEmpty()) continue
            var norm = 0.0
            val weights = HashMap<String, Double>(counts.size * 2)
            for ((t, c) in counts) {
                val tf = if (v.sublinear) 1.0 + ln(c.toDouble()) else c.toDouble()
                val w = tf * v.idf[t]!!
                weights[t] = w
                norm += w * w
            }
            norm = sqrt(norm)
            for ((t, w) in weights) {
                val x = w / norm
                val contribution = x * v.coef[t]!!
                z += contribution
                zNb += x * v.nbCoef[t]!!
                if (v.analyzer == "word") contribs[t] = (contribs[t] ?: 0.0) + contribution
            }
        }
        val pSvm = sigmoid(z)
        val pNb = sigmoid(zNb)
        val p = when {
            combine == "max" -> maxOf(pSvm, pNb)
            combine.startsWith("w:") -> combine.substring(2).toDouble().let { w -> w * pSvm + (1 - w) * pNb }
            else -> pSvm
        }
        val top = contribs.entries.filter { it.value > 0 }
            .sortedByDescending { it.value }.take(6)
            .map { Contribution(prettyTerm(it.key), it.value) }
        return Result(p, p >= threshold, top, pSvm, pNb)
    }

    private fun sigmoid(z: Double) = if (z >= 0) 1.0 / (1.0 + exp(-z)) else exp(z).let { it / (1.0 + it) }

    private fun prettyTerm(t: String) = t
        .replace("ipurltok", "[link to IP address]")
        .replace("urltok", "[link]")
        .replace("emailtok", "[email address]")
        .replace("moneytok", "[money symbol]")
        .replace("longnumtok", "[long number]")
        .replace("numtok", "[number]")

    companion object {
        // sklearn default token_pattern (?u)\b\w\w+\b == maximal runs of >= 2 Unicode word chars
        private val TOKEN = Pattern.compile("[${TextNormalizer.W}]{2,}")
        // train_export.py 'bn': [\wঀ-৿‌‍]{2,}
        private val TOKEN_BN = Pattern.compile("[${TextNormalizer.W}\\u0980-\\u09FF\\u200C\\u200D]{2,}")
        private val WS = Pattern.compile("[\\s\\p{Z}]+")

        internal fun wordNgrams(text: String, v: Vectorizer): List<String> {
            val m = (if (v.token == "bn") TOKEN_BN else TOKEN).matcher(text)
            val toks = ArrayList<String>()
            while (m.find()) {
                val t = m.group()
                if (t !in v.stopWords) toks.add(t)
            }
            if (v.maxN == 1) return toks
            val out = ArrayList<String>(toks.size * (v.maxN - v.minN + 1))
            if (v.minN == 1) out.addAll(toks)
            for (n in maxOf(2, v.minN)..v.maxN) {
                for (i in 0..toks.size - n) out.add(toks.subList(i, i + n).joinToString(" "))
            }
            return out
        }

        internal fun charWbNgrams(text: String, v: Vectorizer): List<String> {
            val out = ArrayList<String>()
            for (raw in WS.split(text)) {
                if (raw.isEmpty()) continue
                val w = " $raw "
                val len = w.codePointCount(0, w.length)
                val cps = w.codePoints().toArray()
                for (n in v.minN..v.maxN) {
                    var offset = 0
                    out.add(String(cps, offset, minOf(n, len - offset)))
                    while (offset + n < len) {
                        offset += 1
                        out.add(String(cps, offset, n))
                    }
                    if (offset == 0) break
                }
            }
            return out
        }

        /** Parses the tab-separated .pgm format written by train_export.py. */
        fun load(input: InputStream): PhishModel {
            val r = BufferedReader(InputStreamReader(input, Charsets.UTF_8), 1 shl 16)
            fun header(): List<String> = r.readLine()!!.split('\t')
            val magic = header()
            require(magic[0] == "PHISHMODEL" && magic[1] == "2") { "bad model file" }
            val name = header()[1]
            val threshold = header()[1].toDouble()
            val intercept = header()[1].toDouble()
            val nbIntercept = header()[1].toDouble()
            val combine = header()[1]
            val nVec = header()[1].toInt()
            val vecs = ArrayList<Vectorizer>()
            repeat(nVec) {
                val h = header() // vectorizer analyzer minN maxN sublinear nStop nTerms [token]
                val stopLine = r.readLine()!!
                val stops = if (stopLine.isEmpty()) emptySet() else stopLine.split('\t').toHashSet()
                val nTerms = h[6].toInt()
                val idf = HashMap<String, Double>(nTerms * 2)
                val coef = HashMap<String, Double>(nTerms * 2)
                val nbCoef = HashMap<String, Double>(nTerms * 2)
                repeat(nTerms) {
                    val line = r.readLine()!!
                    val a = line.indexOf('\t')
                    val b = line.indexOf('\t', a + 1)
                    val c = line.indexOf('\t', b + 1)
                    val term = line.substring(0, a)
                    idf[term] = line.substring(a + 1, b).toDouble()
                    coef[term] = line.substring(b + 1, c).toDouble()
                    nbCoef[term] = line.substring(c + 1).toDouble()
                }
                val token = h.getOrNull(7) ?: "default"
                require(token == "default" || token == "bn") { "unknown token pattern $token" }
                vecs.add(Vectorizer(h[1], h[2].toInt(), h[3].toInt(), h[4] == "1", stops, idf, coef, nbCoef, token))
            }
            return PhishModel(name, threshold, intercept, nbIntercept, combine, vecs)
        }
    }
}
