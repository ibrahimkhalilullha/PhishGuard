package com.phishguard.app.gmail

import com.sun.mail.imap.IMAPFolder
import com.sun.mail.imap.IMAPStore
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Date
import java.util.Properties
import javax.mail.AuthenticationFailedException
import javax.mail.FetchProfile
import javax.mail.Folder
import javax.mail.Message
import javax.mail.MessagingException
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.Session
import javax.mail.Transport
import javax.mail.UIDFolder
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeMessage
import javax.mail.search.ComparisonTerm
import javax.mail.search.ReceivedDateTerm

/**
 * Gmail over IMAP (read, move to Spam/Trash) and SMTP (replies), logging in with a Gmail
 * App Password. Needs no Google Cloud project, only 2-Step Verification on the account.
 * Message ids are "imap-<uidvalidity>-<uid>" of the INBOX folder.
 */
class ImapGmail(private val email: String, appPassword: String) : MailBackend {
    // Google shows app passwords as "abcd efgh ijkl mnop"; the spaces are not part of it.
    private val password = appPassword.replace(" ", "").trim()

    private val imapSession = Session.getInstance(Properties().apply {
        put("mail.imaps.host", "imap.gmail.com"); put("mail.imaps.port", "993")
        put("mail.imaps.connectiontimeout", "15000"); put("mail.imaps.timeout", "30000")
    })
    private var store: IMAPStore? = null

    private fun store(): IMAPStore {
        store?.takeIf { it.isConnected }?.let { return it }
        val s = imapSession.getStore("imaps") as IMAPStore
        s.connect("imap.gmail.com", 993, email, password)
        store = s
        return s
    }

    /** Logs in and opens the inbox; throws with a readable message if that fails. */
    fun verify() {
        try {
            val f = store().getFolder("INBOX"); f.open(Folder.READ_ONLY); f.close(false)
        } catch (e: Exception) {
            throw MessagingException(describe(e), e)
        }
    }

    override fun account() = email

    override fun newInboxMail(max: Int, isKnown: (String) -> Boolean): List<GmailApi.Mail> {
        val f = store().getFolder("INBOX") as IMAPFolder
        f.open(Folder.READ_ONLY)
        try {
            val uv = f.uidValidity
            val since = Date(System.currentTimeMillis() - 7L * 24 * 3600 * 1000)
            val msgs = f.search(ReceivedDateTerm(ComparisonTerm.GE, since))
            f.fetch(msgs, FetchProfile().apply { add(UIDFolder.FetchProfileItem.UID) })
            val out = ArrayList<GmailApi.Mail>()
            for (m in msgs.reversed().take(max)) {
                val id = "imap-$uv-${f.getUID(m)}"
                if (isKnown(id)) continue
                out.add(parse(m, id))
            }
            return out
        } finally {
            f.close(false)
        }
    }

    private fun parse(m: Message, id: String): GmailApi.Mail {
        val fromAddr = m.from?.firstOrNull() as? InternetAddress
        val plain = StringBuilder(); val html = StringBuilder()
        collect(m, plain, html)
        val body = when {
            plain.isNotBlank() -> plain.toString()
            html.isNotBlank() -> MailBackend.htmlToText(html.toString())
            else -> ""
        }
        return GmailApi.Mail(
            id = id, threadId = "", from = fromAddr?.toUnicodeString() ?: "Unknown",
            fromAddress = fromAddr?.address ?: "", subject = m.subject ?: "", body = body.trim().take(20000),
            internalDate = (m.receivedDate ?: m.sentDate)?.time ?: System.currentTimeMillis(),
            rfcMessageId = m.getHeader("Message-ID")?.firstOrNull(),
        )
    }

    private fun collect(p: Part, plain: StringBuilder, html: StringBuilder) {
        try {
            if (Part.ATTACHMENT.equals(p.disposition, ignoreCase = true)) return
            when {
                p.isMimeType("text/plain") -> plain.append(p.content as? String ?: "").append('\n')
                p.isMimeType("text/html") -> html.append(p.content as? String ?: "").append('\n')
                p.isMimeType("multipart/*") -> {
                    val mp = p.content as Multipart
                    for (i in 0 until mp.count) collect(mp.getBodyPart(i), plain, html)
                }
            }
        } catch (e: Exception) {
            // unknown charset or broken MIME part: scan what we could read
        }
    }

    private fun parseId(id: String): Pair<Long, Long> {
        val parts = id.split('-')
        require(parts.size == 3 && parts[0] == "imap") { "Not an IMAP message id: $id" }
        return parts[1].toLong() to parts[2].toLong()
    }

    /** Gmail's Spam/Trash folders, found by their IMAP special-use flag (names differ by language). */
    private fun special(flag: String, fallback: String): Folder =
        store().defaultFolder.list("*").firstOrNull { (it as? IMAPFolder)?.attributes?.contains(flag) == true }
            ?: store().getFolder(fallback)

    private fun moveTo(id: String, flag: String, fallback: String) {
        val (uv, uid) = parseId(id)
        val target = special(flag, fallback)
        val f = store().getFolder("INBOX") as IMAPFolder
        f.open(Folder.READ_WRITE)
        try {
            if (f.uidValidity != uv) throw MessagingException("The inbox changed since this email was scanned; refresh and try again")
            val m = f.getMessageByUID(uid) ?: throw MessagingException("This email is no longer in the Inbox")
            f.moveMessages(arrayOf(m), target)
        } finally {
            f.close(false)
        }
    }

    override fun moveToSpam(id: String) = moveTo(id, "\\Junk", "[Gmail]/Spam")
    override fun trash(id: String) = moveTo(id, "\\Trash", "[Gmail]/Trash")

    override fun reply(to: String, subject: String, text: String, threadId: String?, inReplyTo: String?) {
        val session = Session.getInstance(Properties().apply {
            put("mail.smtp.host", "smtp.gmail.com"); put("mail.smtp.port", "465")
            put("mail.smtp.ssl.enable", "true"); put("mail.smtp.auth", "true")
            put("mail.smtp.connectiontimeout", "15000"); put("mail.smtp.timeout", "30000")
        })
        val msg = MimeMessage(session)
        msg.setFrom(InternetAddress(email))
        msg.setRecipients(Message.RecipientType.TO, InternetAddress.parse(to))
        msg.setSubject(if (subject.startsWith("Re:", true)) subject else "Re: $subject", "UTF-8")
        msg.setText(text, "UTF-8")
        if (inReplyTo != null) { msg.setHeader("In-Reply-To", inReplyTo); msg.setHeader("References", inReplyTo) }
        Transport.send(msg, email, password)
    }

    override fun close() {
        try { store?.close() } catch (_: Exception) {}
        store = null
    }

    companion object {
        fun describe(e: Throwable): String {
            val root = generateSequence(e) { it.cause }.toList()
            val text = root.joinToString(" ") { it.message.orEmpty() }
            return when {
                root.any { it is AuthenticationFailedException } || text.contains("Invalid credentials", true) ->
                    if (text.contains("Application-specific password required", true))
                        "Google wants an App Password, not your normal Gmail password."
                    else "Wrong Gmail address or App Password. Use the 16-letter App Password from " +
                        "myaccount.google.com/apppasswords (needs 2-Step Verification), not your normal password."
                text.contains("IMAP", true) && text.contains("disabled", true) ->
                    "IMAP is turned off for this account: Gmail → Settings → See all settings → Forwarding and POP/IMAP → Enable IMAP."
                root.any { it is UnknownHostException || it is ConnectException } -> "No internet connection (can't reach Gmail)."
                root.any { it is SocketTimeoutException } -> "Gmail did not answer in time. Check the internet connection and try again."
                else -> e.message ?: e.javaClass.simpleName
            }
        }
    }
}
