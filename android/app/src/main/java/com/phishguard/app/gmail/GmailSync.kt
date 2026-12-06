package com.phishguard.app.gmail

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.phishguard.app.core.Processor
import com.phishguard.app.data.MessageStore
import com.phishguard.app.data.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

object GmailSync {
    private const val WORK = "gmail-sync"

    data class Outcome(val scanned: Int, val error: String?)

    /** Fetches recent inbox mail, scans anything new. notify=false for user-started syncs (results are on screen). */
    suspend fun sync(ctx: Context, notify: Boolean, token: String? = null): Outcome = withContext(Dispatchers.IO) {
        val settings = Settings(ctx)
        try {
            val store = MessageStore.get(ctx)
            var n = 0
            MailBackend.open(ctx, token).use { mail ->
                if (settings.gmailAccount == null) settings.gmailAccount = mail.account()
                for (m in mail.newInboxMail(50) { store.exists("email:$it") }) {
                    Processor.processEmail(ctx, m.id, m.threadId, m.from, m.subject, m.body, m.internalDate, m.rfcMessageId, notify)
                    n++
                }
            }
            settings.lastGmailSync = System.currentTimeMillis()
            settings.lastGmailError = null
            Outcome(n, null)
        } catch (e: Exception) {
            val msg = describe(e)
            settings.lastGmailError = msg
            Outcome(0, msg)
        }
    }

    fun describe(e: Exception): String = when {
        e is MailBackend.NotConnected -> e.message!!
        e is GmailApi.HttpError && e.code == 403 ->
            "Gmail API refused access. Enable the Gmail API in your Google Cloud project, or use the App Password option."
        e is GmailApi.HttpError && e.code == 401 -> "Google sign-in expired: disconnect and sign in again."
        e is com.google.android.gms.common.api.ApiException -> GmailAuth.describe(e)
        else -> ImapGmail.describe(e)
    }

    fun schedule(ctx: Context) {
        val req = PeriodicWorkRequestBuilder<Worker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, req)
    }

    fun cancel(ctx: Context) = WorkManager.getInstance(ctx).cancelUniqueWork(WORK)

    class Worker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
        override suspend fun doWork(): Result {
            val s = Settings(applicationContext)
            if (!s.scanEmail || s.gmailAccount == null) return Result.success()
            sync(applicationContext, notify = true)
            return Result.success()
        }
    }
}
