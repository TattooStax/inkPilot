package org.fossify.messages.inkpilot.runtime

import android.content.Context
import android.net.Uri
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import inkpilot.agent.CustomerServiceDrafts
import inkpilot.agent.BookingClaimGate
import inkpilot.agent.DraftCancellation
import inkpilot.agent.DraftDisposition
import inkpilot.agent.DraftOutcome
import inkpilot.agent.DraftStopReason
import inkpilot.agent.LocalDraftModel
import inkpilot.inference.LlamaDraftModel
import org.fossify.messages.inkpilot.data.StudioRepository

object AgentRuntime {
    internal val inferenceLock = Any()

    fun importModel(context: Context, uri: Uri): String = ModelFiles.import(context.applicationContext, uri)

    fun retryPending(context: Context) {
        StudioRepository(context).use { it.clearDraftAttempts() }
        runPending(context)
    }

    fun regenerate(context: Context, eventId: String, expectedRevision: Long): org.fossify.messages.inkpilot.data.DraftRegenerationOutcome {
        val result = StudioRepository(context).use { it.regenerate(eventId, expectedRevision) }
        if (result is org.fossify.messages.inkpilot.data.DraftRegenerationOutcome.Held) runPending(context)
        return result
    }

    fun reconcileHistory(context: Context) = SmsProviderHistory.reconcile(context)

    fun runPending(context: Context) {
        runCatching { SmsIntakeRecovery.recover(context) }
            .onFailure {
                SmsIntakeRecovery.enqueueContinuation(context)
                AgentSettings(context).recordStatus("Inbox recovery will retry. Existing drafts remain available.")
            }
        if (!AgentSettings(context).enabled) return
        AgentSettings(context).recordStatus("Drafting queued locally. Nothing was sent.")
        WorkManager.getInstance(context).enqueueUniqueWork(
            "inkpilot-local-drafts", ExistingWorkPolicy.APPEND_OR_REPLACE,
            OneTimeWorkRequestBuilder<LocalDraftWorker>().build(),
        )
    }

    /** The worker and instrumentation use the same production path, without a fake inference adapter. */
    fun processPending(context: Context, cancellation: () -> Boolean = { false }): Int =
        processPendingForWorker(context, null, cancellation)

    internal fun processPendingForWorker(context: Context, workerToken: String?, cancellation: () -> Boolean): Int = synchronized(inferenceLock) {
        val settings = AgentSettings(context)
        StudioRepository(context).use { repository ->
            if (!repository.isDraftingEnabled()) return@synchronized 0
            if (!org.fossify.messages.helpers.SmsRole.isHeld(context)) {
                settings.recordStatus("Make inkPilot the default SMS app before drafting.")
                return@synchronized 0
            }
            val weights = ModelFiles.active(context)
            if (!weights.isFile) {
                settings.recordStatus("Import a local GGUF model first.")
                return@synchronized 0
            }
            var created = 0
            var needsAttention = false
            val native = LlamaDraftModel(weights)
            for (request in repository.pendingRequests(limit = 3)) {
                if (cancellation() || !repository.isDraftingEnabled()) break
                val model = LocalDraftModel { prompt, stop ->
                    native.generate(prompt.copy(instructions = prompt.instructions + "\nStudio guide:\n" + repository.soul()), stop)
                }
                settings.recordStatus("Drafting locally…")
                val store = if (workerToken == null) repository else WorkerDraftStore(repository, workerToken)
                val result = CustomerServiceDrafts(store, repository, model, safetyGate = BookingClaimGate).draft(
                    request, DraftCancellation { cancellation() || !repository.isDraftingEnabled() },
                )
                when (result) {
                    is DraftOutcome.Held -> if (result.disposition == DraftDisposition.CREATED) created++
                    is DraftOutcome.Failed -> {
                        needsAttention = true
                        repository.recordDraftAttempt(request.eventId, request.expectedRevision, "Model or source read failed")
                        settings.recordStatus("Drafting failed. Check the model and try again.")
                        continue
                    }
                    is DraftOutcome.PersistenceUnconfirmed -> {
                        settings.recordStatus("Draft storage needs reconciliation. Nothing was sent.")
                        requireConfirmedDraftPersistence(store, result.key)
                    }
                    is DraftOutcome.Stopped -> {
                        settings.recordStatus(if (result.reason == DraftStopReason.UNSAFE_CONTENT)
                            "Draft blocked: unverified booking claim. Staff should reply directly."
                        else "Draft stopped: ${result.reason.name.lowercase().replace('_', ' ')}.")
                        if (result.reason == DraftStopReason.CANCELLED) break
                        if (result.reason !in listOf(DraftStopReason.SOURCE_CHANGED, DraftStopReason.STAFF_PAUSED)) {
                            needsAttention = true
                            repository.recordDraftAttempt(request.eventId, request.expectedRevision, result.reason.name)
                        }
                    }
                }
            }
            if (created > 0) {
                settings.recordStatus(if (needsAttention) "Drafts are ready for review. Some messages could not be drafted; check the model and memory, then retry."
                    else "$created draft(s) ready for staff review.")
                DraftNotifications.show(context, created)
            }
            if (!cancellation() && repository.pendingRequests(limit = 1).isNotEmpty()) runPending(context)
            created
        }
    }

    fun approveAndSend(context: Context, draftId: String, editedBody: String, subscriptionId: Int): String =
        CheckedSmsSender(context.applicationContext).approveAndSend(draftId, editedBody, subscriptionId)
}
