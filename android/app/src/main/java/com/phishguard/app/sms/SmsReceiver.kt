package com.phishguard.app.sms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import com.phishguard.app.core.Processor
import com.phishguard.app.data.Settings

/** Every incoming SMS is scanned on arrival; a notification appears only if it is a threat. */
class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        if (!Settings(context).scanSms) return
        val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        if (parts.isEmpty()) return
        // A long SMS arrives in several parts; group them by sender.
        val bySender = parts.groupBy { it.displayOriginatingAddress ?: it.originatingAddress ?: "Unknown" }
        val pending = goAsync()
        Thread {
            try {
                for ((sender, msgs) in bySender) {
                    val body = msgs.joinToString("") { it.displayMessageBody ?: it.messageBody ?: "" }
                    val ts = msgs.first().timestampMillis.takeIf { it > 0 } ?: System.currentTimeMillis()
                    Processor.processSms(context.applicationContext, sender, body, ts, notify = true)
                }
            } finally {
                pending.finish()
            }
        }.start()
    }
}
