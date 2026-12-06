package com.phishguard.app.notify

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.phishguard.app.R
import com.phishguard.app.data.Message
import com.phishguard.app.data.Source
import com.phishguard.app.ui.MainActivity

/** Posts notifications ONLY for threats. Safe messages never produce a notification. */
object Notifier {
    const val CHANNEL = "threats"
    const val EXTRA_KEY = "message_key"

    fun createChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val ch = NotificationChannel(CHANNEL, "Threat alerts", NotificationManager.IMPORTANCE_HIGH)
            ch.description = "Shown only when an SMS or email looks like phishing / a scam"
            ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    fun canNotify(ctx: Context) = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun threat(ctx: Context, m: Message) {
        if (!canNotify(ctx)) return
        val open = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(EXTRA_KEY, m.key)
        val pi = PendingIntent.getActivity(
            ctx, m.key.hashCode(), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val what = if (m.source == Source.SMS) "SMS" else "Email"
        val preview = if (m.source == Source.EMAIL) m.subject.ifBlank { m.body } else m.body
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_shield)
            .setContentTitle("⚠ Possible phishing $what from ${m.sender}")
            .setContentText("Risk ${(m.score * 100).toInt()}% · ${preview.take(80)}")
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                "Risk ${(m.score * 100).toInt()}%\n${preview.take(200)}\n\n" +
                    "Do not click links or share codes/passwords. Tap to review."))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(m.key.hashCode(), n)
        } catch (_: SecurityException) { }
    }
}
