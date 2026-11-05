package org.fossify.messages.receivers

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import org.fossify.commons.extensions.showErrorToast
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.messages.extensions.config
import org.fossify.messages.extensions.removeDiacriticsIfNeeded
import org.fossify.messages.extensions.subscriptionManagerCompat
import org.fossify.messages.helpers.REPLY
import org.fossify.messages.helpers.THREAD_ID
import org.fossify.messages.helpers.THREAD_NUMBER
import org.fossify.messages.helpers.SmsRole
import org.fossify.messages.inkpilot.runtime.AgentSettings
import org.fossify.messages.inkpilot.runtime.CarrierIngressPolicy
import org.fossify.messages.inkpilot.runtime.DirectReplyPendingStore
import org.fossify.messages.inkpilot.runtime.dispatchAfterDurableReplyMarker
import org.fossify.messages.messaging.DispatchOutcome
import org.fossify.messages.messaging.sendMessageCompat

/** A notification action may be consumed once; its human text stays visible until staff disposition. */
class DirectReplyReceiver : BroadcastReceiver() {
    private data class Prepared(
        val address: String,
        val threadId: Long,
        val body: String,
        val binding: CarrierIngressPolicy.ReplyBinding?,
        val held: DirectReplyPendingStore.Held,
        val store: DirectReplyPendingStore,
    )

    override fun onReceive(context: Context, intent: Intent) {
        val prepared = preserve(context, intent) ?: return
        val pending = goAsync()
        ensureBackgroundThread {
            try { dispatch(context, prepared) }
            finally { pending.finish() }
        }
    }

    /** Persist or claim the action before role, native source, and SIM checks. */
    @Suppress("ReturnCount")
    private fun preserve(context: Context, intent: Intent): Prepared? {
        val address = intent.getStringExtra(THREAD_NUMBER)?.takeIf(String::isNotBlank) ?: return null
        val threadId = intent.getLongExtra(THREAD_ID, 0L).takeIf { it > 0 } ?: return null
        val raw = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(REPLY)?.toString()
            ?: return null
        val body = context.removeDiacriticsIfNeeded(raw)
        if (body.isBlank()) return null
        val store = DirectReplyPendingStore(context)
        val explicitSim = intent.getIntExtra(SUBSCRIPTION_ID, -1).takeIf { it >= 0 }
        val savedSim = if (explicitSim == null) {
            runCatching { context.config.savedSIMIdAtNumber(address) }
        } else null
        val selected = explicitSim ?: savedSim?.getOrNull()
        val binding = CarrierIngressPolicy.replyBinding(intent.dataString)
        val held = runCatching {
            if (binding == null) store.hold(threadId, address, body, selected)
            else store.holdOnce(binding.actionId, threadId, address, body, selected)
        }.getOrElse {
            status(context, "Reply was not saved or sent. Open SMS to review.")
            return null
        }
        if (held == null) {
            status(context, "Repeated notification reply skipped. Check SMS history.")
            return null
        }
        if (savedSim?.isFailure == true) {
            status(context, "Reply held: saved SIM lookup failed.")
            return null
        }
        if (!SmsRole.isHeld(context)) {
            status(context, "Reply held: InkPilot is no longer the default SMS app.")
            return null
        }
        return Prepared(address, threadId, body, binding, held, store)
    }

    @SuppressLint("MissingPermission")
    private fun dispatch(context: Context, reply: Prepared) {
        try {
            val source = verifiedSource(context, reply)
            if (source == null) {
                status(context, "Reply held: native recipient or SIM could not be verified.")
                return
            }
            val active = context.subscriptionManagerCompat().activeSubscriptionInfoList.orEmpty()
                .map { it.subscriptionId }.toSet()
            val subId = CarrierIngressPolicy.exactSubscription(source.subscriptionId, active)
            if (subId == null) {
                status(context, "Reply held: selected SIM is unavailable.")
                return
            }
            if (!SmsRole.isHeld(context)) {
                status(context, "Reply held: InkPilot is no longer the default SMS app.")
                return
            }
            val outcome = dispatchAfterDurableReplyMarker({
                reply.store.markMayHaveSent(reply.held.id)
            }) {
                if (SmsRole.isHeld(context)) {
                    context.sendMessageCompat(reply.body, listOf(source.recipient), subId, emptyList())
                } else DispatchOutcome.Rejected("default SMS role lost")
            }
            if (outcome == null) {
                status(context, "Reply held: send marker could not be saved.")
                return
            }
            val message = if (outcome is DispatchOutcome.Accepted) {
                "Reply may have sent. Check SMS history before sending again."
            } else {
                "Reply outcome unknown. Check SMS history before sending again."
            }
            status(context, message)
        } catch (e: Exception) {
            status(context, "Reply outcome unknown. Check held replies and SMS history.")
            context.showErrorToast(e)
        }
    }

    private fun verifiedSource(
        context: Context,
        reply: Prepared,
    ): NotificationReplyIdentity.Source? {
        val source = reply.binding?.let { NotificationReplyIdentity.read(context, it) } ?: return null
        if (source.threadId != reply.threadId || source.recipient != reply.address) return null
        return source.takeIf {
            reply.held.subscriptionId == null || reply.held.subscriptionId == it.subscriptionId
        }
    }

    private fun status(context: Context, message: String) {
        runCatching { AgentSettings(context).recordStatus(message) }
    }

    companion object { const val SUBSCRIPTION_ID = "inkpilot.reply.subscription_id" }
}
