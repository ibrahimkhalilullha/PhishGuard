package com.phishguard.app.data

import android.content.Context

/** Simple preferences. Sensitivity = probability at or above which a message counts as a threat. */
class Settings(ctx: Context) {
    private val p = ctx.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var threshold: Double
        get() = p.getFloat("threshold", 0.6f).toDouble()
        set(v) = p.edit().putFloat("threshold", v.toFloat()).apply()

    var scanSms: Boolean
        get() = p.getBoolean("scan_sms", true)
        set(v) = p.edit().putBoolean("scan_sms", v).apply()

    var scanEmail: Boolean
        get() = p.getBoolean("scan_email", true)
        set(v) = p.edit().putBoolean("scan_email", v).apply()

    var gmailAccount: String?
        get() = p.getString("gmail_account", null)
        set(v) = p.edit().putString("gmail_account", v).apply()

    /** How Gmail is connected: "oauth" (Sign in with Google) or "imap" (App Password). */
    var gmailMode: String
        get() = p.getString("gmail_mode", "oauth")!!
        set(v) = p.edit().putString("gmail_mode", v).apply()

    /** Gmail App Password for "imap" mode, kept encrypted (SecretStore). */
    var gmailAppPassword: String?
        get() = secrets.get("gmail_app_password")
        set(v) = secrets.put("gmail_app_password", v)

    private val secrets = SecretStore(ctx)

    var lastGmailSync: Long
        get() = p.getLong("last_gmail_sync", 0)
        set(v) = p.edit().putLong("last_gmail_sync", v).apply()

    var lastGmailError: String?
        get() = p.getString("last_gmail_error", null)
        set(v) = p.edit().putString("last_gmail_error", v).apply()

    /** Suspicious band starts this far below the threat threshold (shown in the app, never notified). */
    fun level(score: Double, userLabel: Int = 0): RiskLevel = when {
        userLabel == 1 -> RiskLevel.SAFE
        userLabel == 2 -> RiskLevel.THREAT
        score >= threshold -> RiskLevel.THREAT
        score >= threshold - 0.25 -> RiskLevel.SUSPICIOUS
        else -> RiskLevel.SAFE
    }
}

enum class RiskLevel { THREAT, SUSPICIOUS, SAFE }
