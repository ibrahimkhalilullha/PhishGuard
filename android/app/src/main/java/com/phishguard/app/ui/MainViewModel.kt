package com.phishguard.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.phishguard.app.data.Message
import com.phishguard.app.data.MessageStore
import com.phishguard.app.data.Settings
import com.phishguard.app.data.Source
import com.phishguard.app.gmail.GmailApi
import com.phishguard.app.gmail.GmailSync
import com.phishguard.app.gmail.ImapGmail
import com.phishguard.app.gmail.MailBackend
import com.phishguard.app.ml.Scanner
import com.phishguard.app.sms.SmsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx get() = getApplication<Application>()
    private val store = MessageStore.get(app)
    val settings = Settings(app)

    val sms = MutableStateFlow<List<Message>>(emptyList())
    val email = MutableStateFlow<List<Message>>(emptyList())
    val busy = MutableStateFlow<String?>(null)
    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast
    val threshold = MutableStateFlow(settings.threshold)
    val gmailAccount = MutableStateFlow(settings.gmailAccount)

    init {
        viewModelScope.launch {
            store.version.collect { reload() }
        }
    }

    private suspend fun reload() = withContext(Dispatchers.IO) {
        sms.value = store.list(Source.SMS)
        email.value = store.list(Source.EMAIL)
    }

    fun toastShown() { _toast.value = null }
    fun say(msg: String) { _toast.value = msg }

    fun get(key: String) = store.get(key)

    fun setThreshold(v: Double) { settings.threshold = v; threshold.value = v; viewModelScope.launch { reload() } }

    fun scanSmsInbox() = work("Scanning SMS inbox…") {
        val n = SmsRepository.scanInbox(ctx)
        "Checked $n SMS"
    }

    fun rescanSms() = work("Re-scanning SMS…") {
        store.clear(Source.SMS)
        "Checked ${SmsRepository.scanInbox(ctx)} SMS"
    }

    /** Last Gmail connection problem, shown on the Connect screen until the next attempt. */
    val gmailError = MutableStateFlow<String?>(null)

    fun gmailFailed(msg: String) { gmailError.value = msg; say(msg) }

    fun onGmailToken(token: String) = work("Connecting Gmail…") {
        gmailError.value = null
        val email = try { GmailApi(token).profileEmail() } catch (e: Exception) {
            gmailError.value = GmailSync.describe(e); return@work gmailError.value!!
        }
        settings.gmailMode = "oauth"
        settings.gmailAppPassword = null
        finishConnect(email, token)
    }

    /** Connects with a Gmail App Password (IMAP/SMTP); no Google Cloud project needed. */
    fun connectWithAppPassword(email: String, appPassword: String) = work("Connecting Gmail…") {
        gmailError.value = null
        val addr = email.trim()
        val pw = appPassword.replace(" ", "").trim()
        if (!addr.contains('@')) { gmailError.value = "Enter your full Gmail address"; return@work gmailError.value!! }
        if (pw.length != 16) {
            gmailError.value = "An App Password has 16 letters (yours has ${pw.length}). It is not your normal Gmail password."
            return@work gmailError.value!!
        }
        try {
            ImapGmail(addr, pw).use { it.verify() }
        } catch (e: Exception) {
            gmailError.value = e.message ?: "Could not log in"; return@work gmailError.value!!
        }
        settings.gmailMode = "imap"
        settings.gmailAppPassword = pw
        finishConnect(addr, null)
    }

    private suspend fun finishConnect(email: String, token: String?): String {
        settings.gmailAccount = email
        gmailAccount.value = email
        GmailSync.schedule(ctx)
        val r = GmailSync.sync(ctx, notify = false, token = token)
        return r.error ?: "Connected $email. Checked ${r.scanned} new emails"
    }

    fun syncGmail() = work("Checking Gmail…") {
        val r = GmailSync.sync(ctx, notify = false)
        r.error ?: "Checked ${r.scanned} new emails"
    }

    fun disconnectGmail() {
        val wasImap = settings.gmailMode == "imap"
        settings.gmailAccount = null; gmailAccount.value = null
        settings.gmailAppPassword = null
        settings.lastGmailError = null
        GmailSync.cancel(ctx)
        viewModelScope.launch(Dispatchers.IO) { store.clear(Source.EMAIL) }
        say(if (wasImap) "Gmail disconnected and the App Password deleted from this phone. You can also revoke it at myaccount.google.com/apppasswords."
            else "Gmail disconnected. To fully revoke access: Google Account → Security → Third-party connections.")
    }

    fun markSafe(m: Message) { store.setUserLabel(m.key, if (m.userLabel == 1) 0 else 1) }
    fun markThreat(m: Message) { store.setUserLabel(m.key, if (m.userLabel == 2) 0 else 2) }
    fun trust(m: Message, t: Boolean) { store.trust(m.sender, t); say(if (t) "${m.sender} will never trigger alerts" else "Removed from trusted") }
    fun isTrusted(m: Message) = store.isTrusted(m.sender)

    fun replySms(m: Message, text: String) = work("Sending…") {
        SmsRepository.send(ctx, m.sender, text); "SMS sent"
    }

    fun gmailAction(m: Message, action: String, replyText: String = "") = work("Working…") {
        val id = m.remoteId ?: return@work "No Gmail id"
        try {
            MailBackend.open(ctx).use { api ->
                when (action) {
                    "spam" -> { api.moveToSpam(id); store.delete(m.key); "Moved to Spam" }
                    "trash" -> { api.trash(id); store.delete(m.key); "Moved to Trash" }
                    "reply" -> {
                        val to = Regex("<([^>]+)>").find(m.sender)?.groupValues?.get(1) ?: m.sender
                        api.reply(to, m.subject, replyText, m.threadId, m.rfcMessageId); "Reply sent"
                    }
                    else -> "?"
                }
            }
        } catch (e: Exception) {
            GmailSync.describe(e)
        }
    }

    fun checkText(text: String, onResult: (Scanner.Scan) -> Unit) {
        viewModelScope.launch {
            val r = withContext(Dispatchers.Default) { Scanner.scanAny(ctx, text) }
            onResult(r)
        }
    }

    private fun work(label: String, block: suspend () -> String) {
        viewModelScope.launch {
            busy.value = label
            val msg = try { withContext(Dispatchers.IO) { block() } } catch (e: Exception) { "Error: ${e.message}" }
            busy.value = null
            _toast.value = msg
        }
    }
}
