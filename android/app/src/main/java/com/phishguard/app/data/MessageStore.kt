package com.phishguard.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class Source { SMS, EMAIL }

/** user_label: 0 = none, 1 = user says safe, 2 = user says threat */
data class Message(
    val key: String,
    val source: Source,
    val remoteId: String?,
    val threadId: String?,
    val sender: String,
    val subject: String,
    val body: String,
    val timestamp: Long,
    val score: Double,
    val reasons: List<String>,
    val userLabel: Int,
    val rfcMessageId: String?,
)

class MessageStore private constructor(ctx: Context) :
    SQLiteOpenHelper(ctx, "phishguard.db", null, 1) {

    private val _version = MutableStateFlow(0L)
    /** Bumps on every write so the UI can reload. */
    val version: StateFlow<Long> = _version

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE messages(
                key TEXT PRIMARY KEY, source TEXT NOT NULL, remote_id TEXT, thread_id TEXT,
                sender TEXT, subject TEXT, body TEXT, ts INTEGER, score REAL, reasons TEXT,
                user_label INTEGER DEFAULT 0, notified INTEGER DEFAULT 0, rfc_msg_id TEXT)"""
        )
        db.execSQL("CREATE INDEX idx_src_ts ON messages(source, ts DESC)")
        db.execSQL("CREATE TABLE trusted(sender TEXT PRIMARY KEY)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    fun exists(key: String): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM messages WHERE key=?", arrayOf(key)).use { it.moveToFirst() }

    /** Inserts if new. Returns true when the row was new. */
    fun insert(m: Message, notified: Boolean): Boolean {
        val cv = ContentValues().apply {
            put("key", m.key); put("source", m.source.name); put("remote_id", m.remoteId)
            put("thread_id", m.threadId); put("sender", m.sender); put("subject", m.subject)
            put("body", m.body); put("ts", m.timestamp); put("score", m.score)
            put("reasons", m.reasons.joinToString("\n")); put("user_label", m.userLabel)
            put("notified", if (notified) 1 else 0); put("rfc_msg_id", m.rfcMessageId)
        }
        val id = writableDatabase.insertWithOnConflict("messages", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
        if (id != -1L) _version.value++
        return id != -1L
    }

    fun list(source: Source, limit: Int = 500): List<Message> =
        query("SELECT * FROM messages WHERE source=? ORDER BY ts DESC LIMIT $limit", arrayOf(source.name))

    fun get(key: String): Message? =
        query("SELECT * FROM messages WHERE key=?", arrayOf(key)).firstOrNull()

    fun setUserLabel(key: String, label: Int) {
        writableDatabase.execSQL("UPDATE messages SET user_label=? WHERE key=?", arrayOf<Any>(label, key))
        _version.value++
    }

    fun delete(key: String) {
        writableDatabase.delete("messages", "key=?", arrayOf(key)); _version.value++
    }

    fun trust(sender: String, trusted: Boolean) {
        if (trusted) writableDatabase.execSQL("INSERT OR IGNORE INTO trusted VALUES(?)", arrayOf(sender.lowercase()))
        else writableDatabase.delete("trusted", "sender=?", arrayOf(sender.lowercase()))
        _version.value++
    }

    fun isTrusted(sender: String): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM trusted WHERE sender=?", arrayOf(sender.lowercase()))
            .use { it.moveToFirst() }

    fun clear(source: Source) {
        writableDatabase.delete("messages", "source=?", arrayOf(source.name)); _version.value++
    }

    private fun query(sql: String, args: Array<String>): List<Message> =
        readableDatabase.rawQuery(sql, args).use { c ->
            val out = ArrayList<Message>(c.count)
            while (c.moveToNext()) {
                out += Message(
                    key = c.getString(c.getColumnIndexOrThrow("key")),
                    source = Source.valueOf(c.getString(c.getColumnIndexOrThrow("source"))),
                    remoteId = c.getString(c.getColumnIndexOrThrow("remote_id")),
                    threadId = c.getString(c.getColumnIndexOrThrow("thread_id")),
                    sender = c.getString(c.getColumnIndexOrThrow("sender")) ?: "",
                    subject = c.getString(c.getColumnIndexOrThrow("subject")) ?: "",
                    body = c.getString(c.getColumnIndexOrThrow("body")) ?: "",
                    timestamp = c.getLong(c.getColumnIndexOrThrow("ts")),
                    score = c.getDouble(c.getColumnIndexOrThrow("score")),
                    reasons = (c.getString(c.getColumnIndexOrThrow("reasons")) ?: "")
                        .split("\n").filter { it.isNotBlank() },
                    userLabel = c.getInt(c.getColumnIndexOrThrow("user_label")),
                    rfcMessageId = c.getString(c.getColumnIndexOrThrow("rfc_msg_id")),
                )
            }
            out
        }

    companion object {
        @Volatile private var inst: MessageStore? = null
        fun get(ctx: Context): MessageStore =
            inst ?: synchronized(this) { inst ?: MessageStore(ctx.applicationContext).also { inst = it } }
    }
}
