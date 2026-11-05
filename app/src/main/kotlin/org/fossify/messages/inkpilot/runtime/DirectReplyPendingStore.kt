package org.fossify.messages.inkpilot.runtime

import android.content.Context
import org.json.JSONObject
import java.util.UUID

/** Persist remote-input text before any SIM check or possible carrier side effect. Never replay. */
internal class DirectReplyPendingStore(context: Context) {
    private val prefs = context.getSharedPreferences("inkpilot-direct-replies", Context.MODE_PRIVATE)

    enum class Phase { HELD, MAY_HAVE_SENT }
    data class Held(val id: String, val threadId: Long?, val recipient: String, val body: String,
        val subscriptionId: Int?, val createdAt: Long, val phase: Phase)
    data class Cursor(val createdAt: Long, val id: String)
    data class Page(val entries: List<Held>, val next: Cursor?)

    fun hold(threadId: Long?, recipient: String, body: String, subscriptionId: Int?): Held {
        require((threadId == null || threadId > 0) && recipient.isNotBlank() && body.isNotBlank())
        val item = Held(UUID.randomUUID().toString(), threadId, recipient, body, subscriptionId,
            System.currentTimeMillis(), Phase.HELD)
        val json = encoded(item)
        check(prefs.edit().putString(item.id, json).commit()) { "Could not preserve direct reply" }
        return item
    }

    /**
     * Claim one notification action and preserve its text in one durable edit.
     * The claim survives dismissing the review copy: an old PendingIntent must
     * never become sendable again after staff has cleared its held text.
     */
    fun holdOnce(actionId: String, threadId: Long, recipient: String, body: String,
        subscriptionId: Int?): Held? = synchronized(submissionLock) {
        require(actionId.isNotBlank() && threadId > 0 && recipient.isNotBlank() && body.isNotBlank())
        val claimKey = "claimed:$actionId"
        val item = Held("action:$actionId", threadId, recipient, body, subscriptionId,
            System.currentTimeMillis(), Phase.HELD)
        if (prefs.contains(claimKey) || prefs.contains(item.id)) return@synchronized null
        val json = encoded(item)
        val committed = prefs.edit().putBoolean(claimKey, true).putString(item.id, json).commit()
        check(committed && prefs.getBoolean(claimKey, false) && prefs.getString(item.id, null) == json) {
            "Could not claim and preserve notification reply"
        }
        item
    }

    private fun encoded(item: Held): String = JSONObject()
        .put("thread", item.threadId ?: JSONObject.NULL).put("recipient", item.recipient)
        .put("body", item.body).put("subscription", item.subscriptionId ?: -1)
        .put("created_at", item.createdAt).put("phase", item.phase.name).toString()

    /** Commit ambiguity before any carrier handoff. One held id may enter this state only once. */
    fun markMayHaveSent(id: String): Boolean = synchronized(submissionLock) {
        val original = prefs.getString(id, null) ?: return@synchronized false
        val json = runCatching { JSONObject(original) }.getOrNull() ?: return@synchronized false
        if (json.optString("phase") != Phase.HELD.name) return@synchronized false
        val marked = json.put("phase", Phase.MAY_HAVE_SENT.name).toString()
        prefs.edit().putString(id, marked).commit() && prefs.getString(id, null) == marked
    }

    /** Staff removes a review copy after comparing it with native history. */
    fun dismiss(id: String) = synchronized(submissionLock) {
        check(prefs.edit().remove(id).commit()) { "Could not dismiss held direct reply" }
    }

    fun held(): List<Held> = prefs.all.mapNotNull { (id, value) ->
        runCatching {
            val json = JSONObject(value as String)
            Held(id, json.optLong("thread", 0).takeIf { it > 0 }, json.getString("recipient"), json.getString("body"),
                json.getInt("subscription").takeIf { it >= 0 }, json.optLong("created_at", 0),
                if (json.optString("phase") == Phase.HELD.name) Phase.HELD else Phase.MAY_HAVE_SENT)
        }.getOrNull()
    }

    companion object { private val submissionLock = Any() }

    fun page(before: Cursor? = null, limit: Int = 50): Page {
        require(limit in 1..100)
        val ordered = held().sortedWith(compareByDescending<Held> { it.createdAt }.thenByDescending { it.id })
            .filter { before == null || it.createdAt < before.createdAt ||
                (it.createdAt == before.createdAt && it.id < before.id) }
        val visible = ordered.take(limit)
        val next = if (ordered.size > limit) visible.last().let { Cursor(it.createdAt, it.id) } else null
        return Page(visible, next)
    }
}
