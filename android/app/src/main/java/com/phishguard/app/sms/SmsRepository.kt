package com.phishguard.app.sms

import android.content.Context
import android.os.Build
import android.provider.Telephony
import android.telephony.SmsManager
import com.phishguard.app.core.Processor

object SmsRepository {

    /** Scans the newest [limit] messages already in the phone's SMS inbox (no notifications: results are shown in the app). */
    fun scanInbox(ctx: Context, limit: Int = 300): Int {
        var n = 0
        ctx.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
            null, null, "${Telephony.Sms.DATE} DESC"
        )?.use { c ->
            while (c.moveToNext() && n < limit) {
                val addr = c.getString(0) ?: "Unknown"
                val body = c.getString(1) ?: ""
                val date = c.getLong(2)
                Processor.processSms(ctx, addr, body, date, notify = false)
                n++
            }
        }
        return n
    }

    fun send(ctx: Context, to: String, text: String) {
        val sm = if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(SmsManager::class.java)
        else @Suppress("DEPRECATION") SmsManager.getDefault()
        val parts = sm.divideMessage(text)
        if (parts.size > 1) sm.sendMultipartTextMessage(to, null, parts, null, null)
        else sm.sendTextMessage(to, null, text, null, null)
    }
}
