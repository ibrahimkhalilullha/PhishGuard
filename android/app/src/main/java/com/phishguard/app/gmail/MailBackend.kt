package com.phishguard.app.gmail

import android.content.Context
import android.text.Html
import com.phishguard.app.data.Settings

/** One connected Gmail account, reached either through the Gmail REST API (OAuth) or IMAP/SMTP (App Password). */
interface MailBackend : AutoCloseable {
    /** The account's e-mail address. */
    fun account(): String

    /** Inbox mail from the last 7 days (newest first, at most [max]) whose id [isKnown] says has not been scanned yet. */
    fun newInboxMail(max: Int, isKnown: (String) -> Boolean): List<GmailApi.Mail>

    fun moveToSpam(id: String)
    fun trash(id: String)
    fun reply(to: String, subject: String, text: String, threadId: String?, inReplyTo: String?)
    override fun close() {}

    class NotConnected(msg: String) : Exception(msg)

    companion object {
        /** Opens the backend for the account saved in Settings. [token] = a fresh OAuth token, if the UI just got one. */
        suspend fun open(ctx: Context, token: String? = null): MailBackend {
            val s = Settings(ctx)
            if (s.gmailMode == "imap") {
                val email = s.gmailAccount ?: throw NotConnected("Gmail is not connected")
                val pw = s.gmailAppPassword ?: throw NotConnected("App password missing: connect Gmail again in the Email tab")
                return ImapGmail(email, pw)
            }
            val t = token ?: GmailAuth.tokenSilently(ctx)
                ?: throw NotConnected("Google sign-in expired: open the Email tab and sign in again")
            return GmailApi(t)
        }

        /** HTML to plain text, keeping link targets visible to the scanner: <a href="x">y</a> -> "y x". */
        fun htmlToText(html: String): String {
            val withLinks = html.replace(Regex("(?is)<a\\s[^>]*href=[\"']([^\"']+)[\"'][^>]*>(.*?)</a>"), "$2 $1 ")
                .replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
            return Html.fromHtml(withLinks, Html.FROM_HTML_MODE_COMPACT).toString()
        }
    }
}
