package org.fossify.messages.inkpilot.runtime

import org.fossify.messages.messaging.DispatchOutcome

/**
 * The held reply becomes MAY_HAVE_SENT durably before any carrier side effect.
 * A failed marker leaves the text held and never invokes the send.
 */
internal fun dispatchAfterDurableReplyMarker(
    mark: () -> Boolean,
    send: () -> DispatchOutcome
): DispatchOutcome? {
    if (!mark()) return null
    return send()
}
