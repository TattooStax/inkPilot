package org.fossify.messages.services

import android.app.Service
import android.content.Intent
import android.net.Uri
import org.fossify.messages.extensions.config
import org.fossify.messages.extensions.getThreadId
import org.fossify.messages.inkpilot.runtime.AgentSettings
import org.fossify.messages.inkpilot.runtime.CarrierIngressPolicy
import org.fossify.messages.inkpilot.runtime.DirectReplyPendingStore

/**
 * Android's RESPOND_VIA_MESSAGE gives no stable action id. Preserve the text
 * for a deliberate in-shell send; repeated service starts must never send radio twice.
 */
class HeadlessSmsSendService : Service() {
    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val uri = intent?.data
        val recipient = CarrierIngressPolicy.respondRecipient(
            uri?.scheme, uri?.encodedSchemeSpecificPart?.let { Uri.decode(it) },
        )
        val text = intent?.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }
        if (intent?.action != "android.intent.action.RESPOND_VIA_MESSAGE" || recipient == null || text == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        runCatching {
            HeadlessReplyAdmission.preserve(
                resolveThread = { getThreadId(recipient) },
                resolveSubscription = { config.savedSIMIdAtNumber(recipient) },
                persist = { thread, savedId ->
                    DirectReplyPendingStore(this).hold(thread, recipient, text, savedId)
                },
            )
        }.onSuccess {
            recordStatus("Quick reply held. Review in Agent, then send from SMS.")
        }.onFailure {
            recordStatus("Quick reply could not be saved. Open SMS to review.")
        }
        stopSelf(startId)
        return START_NOT_STICKY
    }

    private fun recordStatus(message: String) {
        runCatching { AgentSettings(this).recordStatus(message) }
    }
}
