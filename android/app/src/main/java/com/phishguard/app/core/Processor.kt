package com.phishguard.app.core

import android.content.Context
import com.phishguard.app.data.Message
import com.phishguard.app.data.MessageStore
import com.phishguard.app.data.RiskLevel
import com.phishguard.app.data.Settings
import com.phishguard.app.data.Source
import com.phishguard.app.ml.Scanner
import com.phishguard.app.notify.Notifier

/** Scan -> store -> notify (threats only). Shared by the SMS receiver, Gmail sync and manual scans. */
object Processor {

    fun smsKey(sender: String, body: String) = "sms:${sender.trim()}:${body.trim().hashCode()}"

    fun processSms(ctx: Context, sender: String, body: String, ts: Long, notify: Boolean): Message? {
        val store = MessageStore.get(ctx)
        val key = smsKey(sender, body)
        if (store.exists(key)) return null
        val scan = Scanner.scanSms(ctx, body)
        val m = Message(key, Source.SMS, null, null, sender, "", body, ts, scan.probability, scan.reasons, 0, null)
        finish(ctx, store, m, notify)
        return m
    }

    fun processEmail(
        ctx: Context, id: String, threadId: String?, from: String, subject: String, body: String,
        ts: Long, rfcMessageId: String?, notify: Boolean,
    ): Message? {
        val store = MessageStore.get(ctx)
        val key = "email:$id"
        if (store.exists(key)) return null
        val scan = Scanner.scanEmail(ctx, subject, body)
        val m = Message(key, Source.EMAIL, id, threadId, from, subject, body, ts, scan.probability, scan.reasons, 0, rfcMessageId)
        finish(ctx, store, m, notify)
        return m
    }

    private fun finish(ctx: Context, store: MessageStore, m: Message, notify: Boolean) {
        val settings = Settings(ctx)
        val isThreat = settings.level(m.score) == RiskLevel.THREAT && !store.isTrusted(m.sender)
        val willNotify = notify && isThreat
        store.insert(m, notified = willNotify)
        if (willNotify) Notifier.threat(ctx, m)
    }
}
