package com.phishguard.app.gmail

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Minimal Gmail REST v1 client (no extra libraries). */
class GmailApi(private val token: String) : MailBackend {

    data class Mail(
        val id: String, val threadId: String, val from: String, val fromAddress: String,
        val subject: String, val body: String, val internalDate: Long, val rfcMessageId: String?,
    )

    class HttpError(val code: Int, msg: String) : IOException("HTTP $code: $msg")

    private val base = "https://gmail.googleapis.com/gmail/v1/users/me"

    private fun call(method: String, path: String, body: JSONObject? = null): JSONObject {
        val c = URL(base + path).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 15000; c.readTimeout = 30000
        c.setRequestProperty("Authorization", "Bearer $token")
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        if (code !in 200..299) throw HttpError(code, text.take(300))
        return if (text.isBlank()) JSONObject() else JSONObject(text)
    }

    fun profileEmail(): String = call("GET", "/profile").optString("emailAddress")

    private var email: String? = null
    override fun account(): String = email ?: profileEmail().also { email = it }

    override fun newInboxMail(max: Int, isKnown: (String) -> Boolean): List<Mail> =
        listIds("in:inbox newer_than:7d", max).filterNot(isKnown).map { get(it) }

    fun listIds(query: String, max: Int): List<String> {
        val q = URLEncoder.encode(query, "UTF-8")
        val arr = call("GET", "/messages?maxResults=$max&q=$q").optJSONArray("messages") ?: return emptyList()
        return (0 until arr.length()).map { arr.getJSONObject(it).getString("id") }
    }

    fun get(id: String): Mail {
        val j = call("GET", "/messages/$id?format=full")
        val payload = j.getJSONObject("payload")
        val headers = payload.optJSONArray("headers") ?: JSONArray()
        fun h(name: String): String? {
            for (i in 0 until headers.length()) {
                val o = headers.getJSONObject(i)
                if (o.optString("name").equals(name, true)) return o.optString("value")
            }
            return null
        }
        val from = h("From") ?: "Unknown"
        val addr = Regex("<([^>]+)>").find(from)?.groupValues?.get(1) ?: from.trim()
        val plain = StringBuilder(); val html = StringBuilder()
        collect(payload, plain, html)
        val body = when {
            plain.isNotBlank() -> plain.toString()
            html.isNotBlank() -> MailBackend.htmlToText(html.toString())
            else -> j.optString("snippet")
        }
        return Mail(
            id = j.getString("id"), threadId = j.optString("threadId"), from = from, fromAddress = addr,
            subject = h("Subject") ?: "", body = body.trim().take(20000),
            internalDate = j.optString("internalDate").toLongOrNull() ?: System.currentTimeMillis(),
            rfcMessageId = h("Message-ID") ?: h("Message-Id"),
        )
    }

    private fun collect(part: JSONObject, plain: StringBuilder, html: StringBuilder) {
        val mime = part.optString("mimeType")
        val data = part.optJSONObject("body")?.optString("data").orEmpty()
        if (data.isNotEmpty()) {
            val text = String(Base64.decode(data, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING), Charsets.UTF_8)
            if (mime == "text/plain") plain.append(text).append('\n')
            else if (mime == "text/html") html.append(text).append('\n')
        }
        val parts = part.optJSONArray("parts") ?: return
        for (i in 0 until parts.length()) collect(parts.getJSONObject(i), plain, html)
    }

    override fun moveToSpam(id: String) {
        call("POST", "/messages/$id/modify", JSONObject()
            .put("addLabelIds", JSONArray().put("SPAM"))
            .put("removeLabelIds", JSONArray().put("INBOX")))
    }

    override fun trash(id: String) { call("POST", "/messages/$id/trash") }

    override fun reply(to: String, subject: String, text: String, threadId: String?, inReplyTo: String?) {
        val subj = if (subject.startsWith("Re:", true)) subject else "Re: $subject"
        val encSubj = "=?UTF-8?B?" + Base64.encodeToString(subj.toByteArray(), Base64.NO_WRAP) + "?="
        val mime = buildString {
            append("To: $to\r\n")
            append("Subject: $encSubj\r\n")
            if (inReplyTo != null) { append("In-Reply-To: $inReplyTo\r\nReferences: $inReplyTo\r\n") }
            append("MIME-Version: 1.0\r\nContent-Type: text/plain; charset=UTF-8\r\nContent-Transfer-Encoding: base64\r\n\r\n")
            append(Base64.encodeToString(text.toByteArray(), Base64.DEFAULT))
        }
        val raw = Base64.encodeToString(mime.toByteArray(), Base64.URL_SAFE or Base64.NO_WRAP)
        val body = JSONObject().put("raw", raw)
        if (!threadId.isNullOrBlank()) body.put("threadId", threadId)
        call("POST", "/messages/send", body)
    }
}
