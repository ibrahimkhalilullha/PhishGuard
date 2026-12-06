package com.phishguard.app.ml

import android.content.Context
import java.util.Locale

/**
 * Loads the two on-device models once and scores messages.
 * The ML probability decides; a few hard red-flag rules can only raise the score
 * (a link to a raw IP address, or a shortened link asking for credentials/payment).
 */
object Scanner {
    @Volatile private var email: PhishModel? = null
    @Volatile private var sms: PhishModel? = null

    data class Scan(val probability: Double, val reasons: List<String>)

    private val SHORTENERS = listOf(
        "bit.ly", "tinyurl.com", "t.co/", "goo.gl", "ow.ly", "is.gd", "cutt.ly", "rb.gy",
        "rebrand.ly", "shorturl.at", "tiny.cc", "s.id/", "t.ly", "buff.ly",
    )
    private val CREDENTIAL_WORDS = listOf(
        "password", "verify", "verification", "otp", "pin", "login", "log in", "sign in",
        "suspend", "locked", "blocked", "unusual activity", "confirm your", "update your",
        "bank", "account", "card", "kyc", "bkash", "nagad", "rocket", "paypal", "refund",
        "prize", "winner", "lottery", "claim", "reward", "gift",
        // Bangla
        "পাসওয়ার্ড", "ভেরিফাই", "পিন", "অ্যাকাউন্ট", "বন্ধ", "পুরস্কার", "বিকাশ", "নগদ",
    )
    private val URGENCY_WORDS = listOf(
        "urgent", "immediately", "within 24 hours", "act now", "final notice", "last chance",
        "expire", "expires", "asap", "এখনই", "জরুরি",
    )

    private fun load(ctx: Context, file: String) =
        ctx.assets.open(file).use { PhishModel.load(it) }

    fun warmUp(ctx: Context) {
        emailModel(ctx); smsModel(ctx)
    }

    @Synchronized private fun emailModel(ctx: Context) =
        email ?: load(ctx.applicationContext, "email.pgm").also { email = it }

    @Synchronized private fun smsModel(ctx: Context) =
        sms ?: load(ctx.applicationContext, "sms.pgm").also { sms = it }

    fun scanEmail(ctx: Context, subject: String, body: String): Scan =
        scan(emailModel(ctx), "$subject\n$body")

    fun scanSms(ctx: Context, body: String): Scan = scan(smsModel(ctx), body)

    /** For pasted / shared text where the source is unknown: take the more cautious model. */
    fun scanAny(ctx: Context, text: String): Scan {
        val a = scanEmail(ctx, "", text)
        val b = scanSms(ctx, text)
        return if (a.probability >= b.probability) a else b
    }

    private fun scan(model: PhishModel, text: String): Scan {
        val r = model.predict(text)
        val lower = text.lowercase(Locale.ROOT)
        val urls = TextNormalizer.findUrls(text)
        val reasons = ArrayList<String>()
        var p = r.probability

        val ipLink = urls.any { Regex("^(https?://)?\\d{1,3}(\\.\\d{1,3}){3}").containsMatchIn(it) }
        val shortLink = urls.any { u -> SHORTENERS.any { u.lowercase(Locale.ROOT).contains(it) } }
        val credential = CREDENTIAL_WORDS.filter { lower.contains(it) }
        val urgent = URGENCY_WORDS.filter { lower.contains(it) }

        if (ipLink) { reasons += "Link points to a raw IP address instead of a website name"; p = maxOf(p, 0.85) }
        if (shortLink) reasons += "Uses a shortened link that hides the real destination"
        if (shortLink && credential.isNotEmpty()) p = maxOf(p, 0.75)
        if (credential.isNotEmpty() && urls.isNotEmpty())
            reasons += "Asks about account/credentials/money and contains a link (${credential.take(3).joinToString()})"
        if (urgent.isNotEmpty()) reasons += "Pressure / urgency language (${urgent.take(3).joinToString()})"
        if (r.topTerms.isNotEmpty())
            reasons += "Model's strongest warning words: " + r.topTerms.joinToString { it.term }
        return Scan(p, reasons)
    }
}
